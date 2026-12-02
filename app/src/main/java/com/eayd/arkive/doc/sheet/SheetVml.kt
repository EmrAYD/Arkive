package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.CssColor
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.min

/**
 * Eski VML çizimi (legacyDrawing): görünür notlar, form denetimleri (onay kutusu, seçenek düğmesi, düğme, etiket, grup
 * kutusu, açılır kutu, liste, döndürme ve kaydırma çubuğu, metin alanı), metin kutuları ve resimler (OLE ve ActiveX
 * önizlemeleri). Konum x:Anchor'dan (sütun, piksel, satır, piksel x 2).
 */
internal object SheetVml {
    private const val PX = 0.75f
    private const val FACE_LIGHT = 0xFFF0F0F0.toInt()
    private const val EDGE = 0xFF808080.toInt()
    private const val INK = 0xFF000000.toInt()
    const val NOTE_FILL = 0xFFFFFFE1.toInt()

    /** [notes]: hücre anahtarı → not metni (String ya da RichText). */
    fun read(pkg: OpcPackage, path: String, notes: Map<Long, Any>): List<SheetObject> {
        val raw = pkg.bytes(path) ?: return emptyList()
        val fixed = String(raw, Charsets.ISO_8859_1).replace(BR, "<br/>").toByteArray(Charsets.ISO_8859_1)
        val root = runCatching { Xml.parse(fixed, keepWhitespace = true) }.getOrNull() ?: return emptyList()
        val out = ArrayList<SheetObject>()
        fun walk(n: XmlNode, depth: Int) {
            if (depth > 12) return
            for (k in n.kids) {
                val cd = k.kids.firstOrNull { it.localName == "ClientData" }
                if (cd != null) shape(pkg, path, k, cd, notes)?.let { out.add(it) } else walk(k, depth + 1)
            }
        }
        walk(root, 0)
        return out
    }

    private val BR = Regex("<br\\s*>", RegexOption.IGNORE_CASE)

    private fun shape(pkg: OpcPackage, path: String, sp: XmlNode, cd: XmlNode, notes: Map<Long, Any>): SheetObject? {
        val type = cd["ObjectType"] ?: return null
        val nums = cd.kids.firstOrNull { it.localName == "Anchor" }?.text?.split(',')?.mapNotNull { it.trim().parseFloatOrNull() }
        if (nums == null || nums.size < 8) return null
        val anchor = Anchor.TwoCell(nums[0].toInt(), nums[1] * PX, nums[2].toInt(), nums[3] * PX, nums[4].toInt(), nums[5] * PX, nums[6].toInt(), nums[7] * PX)
        val style = sp["style"].orEmpty().lowercase()
        val visible = cd.kids.any { it.localName == "Visible" } || "visibility:visible" in style.replace(" ", "")
        if (type == "Note") {
            if (!visible) return null
            val r = cd.kids.firstOrNull { it.localName == "Row" }?.text?.trim()?.toIntOrNull() ?: return null
            val c = cd.kids.firstOrNull { it.localName == "Column" }?.text?.trim()?.toIntOrNull() ?: return null
            val text = notes[CellRange.key(r, c)]
            val fill = color(sp["fillcolor"]) ?: NOTE_FILL
            val shadow = sp.kids.firstOrNull { it.localName == "shadow" }?.get("on").let { it == "t" || it == "true" }
            return SheetObject(anchor, callout = CellRange.key(r, c)) { w, h -> note(text, fill, shadow, w, h) }
        }
        if ("visibility:hidden" in style.replace(" ", "")) return null
        val runs = textbox(sp)
        val align = cd.kids.firstOrNull { it.localName == "TextHAlign" }?.text?.trim()
        val vAlign = cd.kids.firstOrNull { it.localName == "TextVAlign" }?.text?.trim()
        val checked = cd.kids.firstOrNull { it.localName == "Checked" }?.text?.trim()?.toIntOrNull() ?: 0
        return when (type) {
            "Checkbox", "Radio" -> {
                val a = hAlign(align)
                val v = if (vAlign == null) PosAlign.Center else vAlignOf(vAlign)
                SheetObject(anchor) { w, h -> toggle(type == "Radio", checked, runs, w, h, a, v) }
            }
            "Button" -> SheetObject(anchor) { w, h -> button(runs, w, h) }
            "Label" -> SheetObject(anchor) { w, h -> text(runs, w, h, Align.Left, PosAlign.Top, 2f) }
            "GBox" -> SheetObject(anchor) { w, h -> groupBox(runs, w, h) }
            "Drop", "List", "Edit" -> SheetObject(anchor) { w, h -> field(type == "Drop", w, h) }
            "Spin", "Scroll" -> {
                val horizontal = cd.kids.any { it.localName == "Horiz" }
                SheetObject(anchor) { w, h -> spinner(horizontal, w, h) }
            }
            "Text", "Rect" -> {
                val fill = if (sp["filled"].let { it == "f" || it == "false" }) null else color(sp["fillcolor"]) ?: Argb.WHITE
                val line = if (sp["stroked"].let { it == "f" || it == "false" }) null else color(sp["strokecolor"]) ?: INK
                SheetObject(anchor) { w, h ->
                    val ops = ArrayList<Op>()
                    ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), fill?.let { SolidFill(it) }, line?.let { Stroke(0.75f, it) }))
                    ops.addAll(text(runs, w, h, hAlign(align), vAlignOf(vAlign), 4f))
                    ops
                }
            }
            "Pict" -> {
                val data = descendant(sp, "imagedata", 0) ?: return null
                val id = data.attrs.entries.firstOrNull { it.key.endsWith("relid") || it.key == "r:id" }?.value ?: return null
                val image = pkg.image(path, id) ?: return null
                SheetObject(anchor) { w, h -> listOf(ImageOp(image, Box(0f, 0f, w, h))) }
            }
            else -> null
        }
    }

    private fun descendant(n: XmlNode, local: String, depth: Int): XmlNode? {
        if (depth > 8) return null
        for (k in n.kids) {
            if (k.localName == local) return k
            descendant(k, local, depth + 1)?.let { return it }
        }
        return null
    }

    /** Biçimli parça: metin ya da satır sonu (null). */
    internal class Run(val text: String?, val font: CellFont)

    /** Metin kutusundaki div/font/b/i/u ağacı → parçalar; div'ler ve br satır sonu. */
    private fun textbox(sp: XmlNode): List<Run> {
        val box = sp.kids.firstOrNull { it.localName == "textbox" } ?: return emptyList()
        val out = ArrayList<Run>()
        val start = CellFont("Tahoma", 8f)
        fun walk(n: XmlNode, f: CellFont, depth: Int) {
            if (depth > 20) return
            for (item in n.items) {
                if (item is String) {
                    val t = item.replace("\r", "").replace('\n', ' ').replace(Regex(" {2,}"), " ")
                    if (t.isNotEmpty()) out.add(Run(t, f))
                    continue
                }
                val k = item as? XmlNode ?: continue
                when (k.localName.lowercase()) {
                    "br" -> out.add(Run(null, f))
                    "div", "p" -> {
                        if (out.isNotEmpty() && out.last().text != null) out.add(Run(null, f))
                        walk(k, f, depth + 1)
                    }
                    "font" -> {
                        val size = k["size"]?.parseFloatOrNull()?.let { it / 20f } ?: f.size
                        val col = k["color"]?.takeIf { it != "auto" }?.let { color(it) }
                        walk(k, CellFont(k["face"] ?: f.name, size, f.bold, f.italic, f.underline, f.strike, col ?: f.color), depth + 1)
                    }
                    "b", "strong" -> walk(k, f.with(bold = true), depth + 1)
                    "i", "em" -> walk(k, f.with(italic = true), depth + 1)
                    "u" -> walk(k, f.with(underline = if (k["class"]?.contains("double") == true) Underline.Double else Underline.Single), depth + 1)
                    "s", "strike" -> walk(k, f.with(strike = true), depth + 1)
                    else -> walk(k, f, depth + 1)
                }
            }
        }
        walk(box, start, 0)
        while (out.isNotEmpty() && out.last().text == null) out.removeAt(out.size - 1)
        while (out.isNotEmpty() && out.first().text == null) out.removeAt(0)
        return out
    }

    private fun paragraphs(runs: List<Run>, align: Align): List<Paragraph> {
        val paras = ArrayList<Paragraph>()
        var inl = ArrayList<Inline>()
        var mark: RunStyle? = null
        fun style(f: CellFont): RunStyle = RunStyle(
            FontBook.current.resolve(f.name, f.bold, f.italic), f.size, f.color ?: INK, underline = f.underline, strike = f.strike,
        )
        for (r in runs) {
            val st = style(r.font)
            if (mark == null) mark = st
            if (r.text == null) inl.add(BreakInline(BreakKind.Line, st)) else inl.add(TextInline(r.text, st))
        }
        val m = mark ?: style(CellFont("Tahoma", 8f))
        paras.add(Paragraph(inl, ParaStyle(align), m))
        return paras
    }

    internal fun text(runs: List<Run>, w: Float, h: Float, align: Align, vAlign: PosAlign, inset: Float): List<Op> {
        if (runs.isEmpty() || w <= 1f || h <= 1f) return emptyList()
        val frame = TextFrame(paragraphs(runs, align), inset, 1.5f, inset, 1.5f, vAlign)
        return listOf(Group(frame.render(w, h), null, PathData.rect(0f, 0f, w, h)))
    }

    private fun hAlign(v: String?): Align = when (v) {
        "Center" -> Align.Center
        "Right" -> Align.Right
        "Justify" -> Align.Justify
        "Distributed" -> Align.Distribute
        else -> Align.Left
    }

    private fun vAlignOf(v: String?): PosAlign = when (v) {
        "Center" -> PosAlign.Center
        "Bottom" -> PosAlign.Bottom
        else -> PosAlign.Top
    }

    /** Görünür not kutusu: sarı zemin, ince çerçeve, gölge; metin notun kendi biçimiyle. */
    internal fun note(value: Any?, fill: Int, shadow: Boolean, w: Float, h: Float): List<Op> {
        val ops = ArrayList<Op>()
        if (shadow) ops.add(ShapeOp(PathData.rect(2f, 2f, w, h), SolidFill(0xFF000000.toInt())))
        ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(fill), Stroke(0.75f, INK)))
        ops.addAll(text(runsOf(value, CellFont("Tahoma", 9f)), w, h, Align.Left, PosAlign.Top, 2.5f))
        return ops
    }

    /** Düz ya da biçimli yazı → parçalar; satır sonları ayrı parça. */
    internal fun runsOf(value: Any?, base: CellFont): List<Run> {
        val runs = ArrayList<Run>()
        fun add(text: String, f: CellFont) {
            for ((i, part) in text.replace("\r\n", "\n").replace('\r', '\n').split('\n').withIndex()) {
                if (i > 0) runs.add(Run(null, f))
                if (part.isNotEmpty()) runs.add(Run(part, f))
            }
        }
        when (value) {
            is RichText -> for ((t, f) in value.runs) add(t, f ?: base)
            is String -> add(value, base)
        }
        return runs
    }

    /** Onay kutusu ve seçenek düğmesi: solda işaret, sağında yazı. */
    internal fun toggle(radio: Boolean, checked: Int, runs: List<Run>, w: Float, h: Float, align: Align, vAlign: PosAlign): List<Op> {
        val ops = ArrayList<Op>()
        val s = min(9.75f, min(w, h) - 1f).coerceAtLeast(4f)
        val x = 3f
        val y = (h - s) / 2
        if (radio) {
            ops.add(ShapeOp(PathBuilder().ellipse(x, y, x + s, y + s).build(), SolidFill(Argb.WHITE), Stroke(0.75f, EDGE)))
            if (checked == 1) {
                val d = s * 0.3f
                ops.add(ShapeOp(PathBuilder().ellipse(x + d, y + d, x + s - d, y + s - d).build(), SolidFill(INK)))
            }
        } else {
            ops.add(ShapeOp(PathData.rect(x, y, s, s), SolidFill(if (checked == 2) 0xFFC0C0C0.toInt() else Argb.WHITE), Stroke(0.75f, EDGE)))
            if (checked == 1 || checked == 2) {
                val mark = PathBuilder().moveTo(x + s * 0.2f, y + s * 0.52f).lineTo(x + s * 0.42f, y + s * 0.74f).lineTo(x + s * 0.8f, y + s * 0.26f).build()
                ops.add(ShapeOp(mark, null, Stroke(s * 0.14f, if (checked == 2) EDGE else INK)))
            }
        }
        val left = x + s + 3f
        if (w > left) ops.add(Group(text(runs, w - left, h, align, vAlign, 0f), Affine.translate(left, 0f)))
        return ops
    }

    internal fun button(runs: List<Run>, w: Float, h: Float): List<Op> {
        val ops = ArrayList<Op>()
        ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(FACE_LIGHT), Stroke(0.75f, EDGE)))
        ops.addAll(text(runs, w, h, Align.Center, PosAlign.Center, 2f))
        return ops
    }

    internal fun groupBox(runs: List<Run>, w: Float, h: Float): List<Op> {
        val ops = ArrayList<Op>()
        val top = 5f
        ops.add(ShapeOp(PathData.rect(0.5f, top, w - 1f, h - top - 0.5f), null, Stroke(0.75f, EDGE)))
        if (runs.isNotEmpty()) {
            val label = text(runs, w - 12f, 12f, Align.Left, PosAlign.Top, 0f)
            val width = labelWidth(runs).coerceAtMost(w - 12f)
            ops.add(ShapeOp(PathData.rect(5f, 0f, width + 4f, 11f), SolidFill(Argb.WHITE)))
            ops.add(Group(label, Affine.translate(7f, -1f)))
        }
        return ops
    }

    private fun labelWidth(runs: List<Run>): Float = runs.sumOf { r ->
        val f = r.font
        (r.text?.let { FontBook.current.resolve(f.name, f.bold, f.italic).measure(it) * f.size } ?: 0f).toDouble()
    }.toFloat()

    /** Açılır kutu, liste ve metin alanı: beyaz alan; açılır kutuda sağda ok düğmesi. */
    internal fun field(drop: Boolean, w: Float, h: Float): List<Op> {
        val ops = ArrayList<Op>()
        ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.WHITE), Stroke(0.75f, EDGE)))
        if (drop && w > h) {
            val b = min(h, 13f)
            val x = w - b
            ops.add(ShapeOp(PathData.rect(x, 0f, b, h), SolidFill(FACE_LIGHT), Stroke(0.5f, EDGE)))
            val cx = x + b / 2
            val cy = h / 2
            ops.add(ShapeOp(PathBuilder().moveTo(cx - 3f, cy - 1.5f).lineTo(cx + 3f, cy - 1.5f).lineTo(cx, cy + 2f).close().build(), SolidFill(INK)))
        }
        return ops
    }

    /** Döndürme düğmesi (iki ok) ve kaydırma çubuğu. */
    internal fun spinner(horizontal: Boolean, w: Float, h: Float): List<Op> {
        val ops = ArrayList<Op>()
        ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(FACE_LIGHT), Stroke(0.75f, EDGE)))
        fun arrow(cx: Float, cy: Float, dir: Int) {
            val a = 3f
            val pb = PathBuilder()
            when (dir) {
                0 -> pb.moveTo(cx - a, cy + a / 2).lineTo(cx + a, cy + a / 2).lineTo(cx, cy - a / 2)
                1 -> pb.moveTo(cx - a, cy - a / 2).lineTo(cx + a, cy - a / 2).lineTo(cx, cy + a / 2)
                2 -> pb.moveTo(cx + a / 2, cy - a).lineTo(cx + a / 2, cy + a).lineTo(cx - a / 2, cy)
                else -> pb.moveTo(cx - a / 2, cy - a).lineTo(cx - a / 2, cy + a).lineTo(cx + a / 2, cy)
            }
            ops.add(ShapeOp(pb.close().build(), SolidFill(INK)))
        }
        if (horizontal) {
            val b = min(h, w / 2)
            ops.add(ShapeOp(PathData.line(b, 0f, b, h), null, Stroke(0.5f, EDGE)))
            ops.add(ShapeOp(PathData.line(w - b, 0f, w - b, h), null, Stroke(0.5f, EDGE)))
            arrow(b / 2, h / 2, 2)
            arrow(w - b / 2, h / 2, 3)
        } else {
            val b = if (h > 2 * w) w else h / 2
            ops.add(ShapeOp(PathData.line(0f, b, w, b), null, Stroke(0.5f, EDGE)))
            if (b < h / 2) ops.add(ShapeOp(PathData.line(0f, h - b, w, h - b), null, Stroke(0.5f, EDGE)))
            arrow(w / 2, b / 2, 0)
            arrow(w / 2, h - b / 2, 1)
        }
        return ops
    }

    /** VML rengi: #rrggbb, #rgb, ad ya da sistem rengi ("window [65]"). */
    fun color(v: String?): Int? {
        val s = v?.substringBefore('[')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (s.lowercase()) {
            "window", "buttonhighlight" -> Argb.WHITE
            "windowtext", "infotext", "buttontext", "black" -> INK
            "infobackground" -> NOTE_FILL
            "buttonface", "menu" -> FACE_LIGHT
            "buttonshadow", "graytext" -> EDGE
            else -> CssColor.parse(s)
        }
    }
}
