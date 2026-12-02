package com.eayd.arkive.doc.escher

import com.eayd.arkive.doc.drawingml.ArrowKind
import com.eayd.arkive.doc.drawingml.ArrowSpec
import com.eayd.arkive.doc.drawingml.DrawingStyle
import com.eayd.arkive.doc.drawingml.EMU_PER_PT
import com.eayd.arkive.doc.drawingml.FillMode
import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.LineSpec
import com.eayd.arkive.doc.drawingml.ShapeGeometry
import com.eayd.arkive.doc.drawingml.ShapeOutline
import com.eayd.arkive.doc.drawingml.ShapePath
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.TextOp
import kotlin.math.max
import kotlin.math.min

/**
 * Çizimin dış dünyayla bağları: [blip] resim dizini (1'den başlar) → resim, [scheme] renk şeması dizini → renk,
 * [text] şeklin metnini verilen kutuya çizer (Word metin kutusu, PowerPoint metni).
 */
class EscherContext(
    val blip: (Int) -> ImageRef?,
    val scheme: (Int) -> Int? = { null },
    val text: ((sp: ERecord, props: EProps, box: Box) -> List<Op>)? = null,
    /** Ana slayttan gelen özellikler (PowerPoint); şeklin kendi özellikleri bunların üstüne yazılır. */
    val inherited: (ERecord) -> EProps? = { null },
    /** "Arka planla doldur" dolgusunun rengi (slayt arka planı). */
    val background: Int? = null,
)

/** OfficeArt şekillerini çizim listesine çevirir: hazır geometriler, serbest çizimler, dolgu, çizgi, resim, gruplar. */
object EscherShapes {

    const val FLAG_DELETED = 0x8
    const val FLAG_FLIP_H = 0x40
    const val FLAG_FLIP_V = 0x80
    const val FLAG_BACKGROUND = 0x400

    fun spid(sp: ERecord): Int = sp.child(Escher.FSP)?.i32(0) ?: 0

    fun flags(sp: ERecord): Int = sp.child(Escher.FSP)?.i32(4) ?: 0

    fun shapeType(sp: ERecord): Int = sp.child(Escher.FSP)?.inst ?: 0

    fun props(sp: ERecord, ctx: EscherContext? = null): EProps {
        val own = EProps.of(sp)
        val base = ctx?.inherited?.invoke(sp) ?: return own
        return base.overriddenBy(own)
    }

    /** [root] altında kimliği [id] olan şekil; grubun ilk şekli eşleşirse grubun kendisi. */
    fun find(root: ERecord, id: Int, depth: Int = 0): ERecord? {
        if (depth > 16) return null
        for (c in root.children) {
            when (c.type) {
                Escher.SP_CONTAINER -> if (spid(c) == id) return c
                Escher.SPGR_CONTAINER -> {
                    val head = c.child(Escher.SP_CONTAINER)
                    if (head != null && spid(head) == id) return c
                    find(c, id, depth + 1)?.let { return it }
                }
                Escher.DG_CONTAINER -> find(c, id, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** Şekli ya da grubu [box] kutusuna çizer; döndürme ve çevirme uygulanır. */
    fun draw(shape: ERecord, box: Box, ctx: EscherContext, depth: Int = 0): List<Op> {
        if (depth > 12 || box.width < 0f || box.height < 0f) return emptyList()
        val head = if (shape.type == Escher.SPGR_CONTAINER) shape.child(Escher.SP_CONTAINER) else shape
        head ?: return emptyList()
        val fl = flags(head)
        if (fl and FLAG_DELETED != 0) return emptyList()
        val p = props(head, ctx)
        val hidden = p.flag(0x3BF, 1) == true
        if (hidden) return emptyList()
        val rot = normalize(p.fixed(0x0004) ?: 0f)
        var b = box
        if ((rot >= 45f && rot < 135f) || (rot >= 225f && rot < 315f)) {
            val cx = box.centerX
            val cy = box.centerY
            b = Box(cx - box.height / 2, cy - box.width / 2, cx + box.height / 2, cy + box.width / 2)
        }
        val text = ArrayList<Op>()
        val inner = if (shape.type == Escher.SPGR_CONTAINER) group(shape, b.width, b.height, ctx, depth)
        else shape(shapeType(head), p, b.width, b.height, ctx, head, text)
        if (inner.isEmpty() && text.isEmpty()) return emptyList()
        val flipH = fl and FLAG_FLIP_H != 0
        val flipV = fl and FLAG_FLIP_V != 0
        val out = ArrayList<Op>(2)
        if (inner.isNotEmpty()) out.add(Group(inner, placement(b, rot, flipH, flipV)))
        if (text.isNotEmpty()) out.add(Group(text, placement(b, rot, false, false)))
        return out
    }

    /** Kutuya yerleştirme: merkez etrafında döndürme ve çevirme. Metin çevrilmez, yalnızca döner. */
    private fun placement(b: Box, rot: Float, flipH: Boolean, flipV: Boolean): Affine {
        val t = Affine.translate(b.left, b.top)
        if (rot == 0f && !flipH && !flipV) return t
        val w = b.width
        val h = b.height
        var local = Affine.translate(w / 2, h / 2)
        if (rot != 0f) local = local.concat(Affine.rotate(rot))
        if (flipH || flipV) local = local.concat(Affine.scale(if (flipH) -1f else 1f, if (flipV) -1f else 1f))
        local = local.concat(Affine.translate(-w / 2, -h / 2))
        return t.concat(local)
    }

    private fun normalize(deg: Float): Float {
        var d = deg % 360f
        if (d < 0f) d += 360f
        return d
    }

    /** Grup: ilk şeklin FSPGR koordinatlarında çocuklar ChildAnchor ile yerleşir. */
    private fun group(spgr: ERecord, w: Float, h: Float, ctx: EscherContext, depth: Int): List<Op> {
        val head = spgr.child(Escher.SP_CONTAINER) ?: return emptyList()
        val g = head.child(Escher.FSPGR)
        val l = g?.i32(0)?.toFloat() ?: 0f
        val t = g?.i32(4)?.toFloat() ?: 0f
        val r = g?.i32(8)?.toFloat() ?: w
        val bt = g?.i32(12)?.toFloat() ?: h
        val sx = if (r - l != 0f) w / (r - l) else 1f
        val sy = if (bt - t != 0f) h / (bt - t) else 1f
        val out = ArrayList<Op>()
        for (c in spgr.children) {
            if (c === head) continue
            val anchorOwner = when (c.type) {
                Escher.SP_CONTAINER -> c
                Escher.SPGR_CONTAINER -> c.child(Escher.SP_CONTAINER)
                else -> null
            } ?: continue
            val a = anchorOwner.child(Escher.CHILD_ANCHOR) ?: continue
            val cl = a.i32(0).toFloat()
            val ct = a.i32(4).toFloat()
            val cr = a.i32(8).toFloat()
            val cb = a.i32(12).toFloat()
            val box = Box((min(cl, cr) - l) * sx, (min(ct, cb) - t) * sy, (max(cl, cr) - l) * sx, (max(ct, cb) - t) * sy)
            out.addAll(draw(c, box, ctx, depth + 1))
        }
        return out
    }

    /**
     * Türü ve özellikleri verilen tek şekil (0,0)-(w,h) kutusunda; [sp] metin çiziciye iletilir (RTF şekillerinde
     * yok). [textOut] verilirse metin oraya yazılır (çevirmeden etkilenmesin diye).
     */
    fun shape(type: Int, p: EProps, w: Float, h: Float, ctx: EscherContext, sp: ERecord? = null, textOut: MutableList<Op>? = null): List<Op> {
        val out = ArrayList<Op>()
        val pib = p[0x0104]
        val isPicture = pib != null && pib > 0 && (type == 75 || type == 0 && p[0x0145] == null || p.has(0x0105))
        val gtext = p.string(0x00C0)
        val outline = outline(type, p, w, h)
        val fill = fill(p, type, isPicture, ctx, w, h)
        val line = line(p, type, isPicture, ctx)
        val shadow = if (p.flag(0x023F, 1) == true) {
            val c = Argb.withAlpha(color(p[0x0201], ctx) ?: Argb.rgb(128, 128, 128), (p[0x0204] ?: 0x10000) / 65536f)
            DrawingStyle.Shadow((p[0x0205] ?: 25400) / EMU_PER_PT, (p[0x0206] ?: 25400) / EMU_PER_PT, c)
        } else null
        if (isPicture) {
            val img = ctx.blip(pib!!)
            if (fill != null) out.addAll(DrawingStyle.render(outline, fill, null, w, h, shadow))
            if (img != null) out.add(ImageOp(img, Box(0f, 0f, w, h), crop(p), alpha = 1f, grayscale = pictureGray(p), chromaKey = color(p[0x0107], ctx)))
            else out.addAll(DrawingStyle.render(ShapeGeometry.rect(w, h), FillSpec.Solid(Argb.rgb(230, 230, 230)), null, w, h))
            if (line != null) out.addAll(DrawingStyle.render(outline, null, line, w, h))
        } else if (gtext != null && type in 136..175) {
            out.addAll(wordArt(gtext, p, w, h, ctx))
        } else {
            out.addAll(DrawingStyle.render(outline, fill, line, w, h, shadow))
        }
        if (sp != null) ctx.text?.let { draw ->
            val box = Box(
                (p[0x0081] ?: 91440) / EMU_PER_PT, (p[0x0082] ?: 45720) / EMU_PER_PT,
                w - (p[0x0083] ?: 91440) / EMU_PER_PT, h - (p[0x0084] ?: 45720) / EMU_PER_PT,
            )
            (textOut ?: out).addAll(draw(sp, p, box))
        }
        return out
    }

    private fun pictureGray(p: EProps): Boolean = p.flag(0x013F, 2) == true

    private fun crop(p: EProps): Box? {
        val t = p.fixed(0x0100) ?: 0f
        val b = p.fixed(0x0101) ?: 0f
        val l = p.fixed(0x0102) ?: 0f
        val r = p.fixed(0x0103) ?: 0f
        if (t == 0f && b == 0f && l == 0f && r == 0f) return null
        return Box(l, t, r, b)
    }

    /** Hazır geometri ya da serbest çizim yolu. */
    fun outline(type: Int, p: EProps, w: Float, h: Float): ShapeOutline {
        val name = EscherPresets.name(type)
        if (p.has(0x0145) && (type == 0 || type == 100 || name == null || !ShapeGeometry.hasPreset(name))) custom(p, w, h)?.let { return it }
        name ?: return ShapeGeometry.rect(w, h)
        if (!ShapeGeometry.hasPreset(name)) return ShapeGeometry.rect(w, h)
        return ShapeGeometry.preset(name, w, h, EscherPresets.adjust(type, p, w, h))
    }

    /**
     * pVertices ve pSegmentInfo dizilerinden yol. Köşeleri formül sonucuna bağlanmış geometri (pGuides) çizilmez;
     * LibreOffice de bunları çizemiyor.
     */
    private fun custom(p: EProps, w: Float, h: Float): ShapeOutline? {
        val verts = array(p.complex(0x0145)) ?: return null
        val pts = ArrayList<FloatArray>()
        val (data, cb) = verts
        var o = 6
        var guided = false
        while (o + (if (cb == 0xFFF0 || cb == 4) 4 else 8) <= data.size) {
            if (cb == 0xFFF0 || cb == 4) {
                val x = u16(data, o)
                val y = u16(data, o + 2)
                if (x in 0x8000..0x80FF || y in 0x8000..0x80FF) guided = true
                pts.add(floatArrayOf(s16(data, o).toFloat(), s16(data, o + 2).toFloat()))
                o += 4
            } else {
                val x = s32(data, o)
                val y = s32(data, o + 4)
                if (x ushr 16 == 0x8000 || y ushr 16 == 0x8000) guided = true
                pts.add(floatArrayOf(x.toFloat(), y.toFloat()))
                o += 8
            }
        }
        if (guided) return ShapeOutline(emptyList(), 0f, 0f, w, h)
        if (pts.isEmpty()) return null
        val gl = (p[0x0140] ?: 0).toFloat()
        val gt = (p[0x0141] ?: 0).toFloat()
        val gr = (p[0x0142] ?: 21600).toFloat()
        val gb = (p[0x0143] ?: 21600).toFloat()
        val sx = if (gr != gl) w / (gr - gl) else 1f
        val sy = if (gb != gt) h / (gb - gt) else 1f
        fun x(i: Int) = (pts[i.coerceIn(0, pts.size - 1)][0] - gl) * sx
        fun y(i: Int) = (pts[i.coerceIn(0, pts.size - 1)][1] - gt) * sy
        val pb = PathBuilder()
        var vi = 0
        val segs = array(p.complex(0x0146))
        var closed = false
        if (segs == null) {
            pb.moveTo(x(0), y(0))
            for (i in 1 until pts.size) pb.lineTo(x(i), y(i))
        } else {
            val (sd, _) = segs
            var so = 6
            var started = false
            while (so + 2 <= sd.size && vi <= pts.size) {
                val seg = u16(sd, so)
                so += 2
                val kind = seg ushr 13
                val count = max(seg and 0x1FFF, if (kind == 0 || kind == 1) 1 else 0)
                when (kind) {
                    0 -> repeat(count) { if (vi < pts.size) { if (!started) { pb.moveTo(x(vi), y(vi)); started = true } else pb.lineTo(x(vi), y(vi)); vi++ } }
                    1 -> repeat(count) {
                        if (vi + 2 < pts.size) {
                            if (!started) { pb.moveTo(x(vi - 1), y(vi - 1)); started = true }
                            pb.cubicTo(x(vi), y(vi), x(vi + 1), y(vi + 1), x(vi + 2), y(vi + 2))
                        }
                        vi += 3
                    }
                    2 -> if (vi < pts.size) { pb.moveTo(x(vi), y(vi)); vi++; started = true }
                    3 -> { pb.close(); closed = true }
                    4 -> started = false
                    else -> Unit
                }
            }
        }
        val path = pb.build()
        val noFill = p.flag(0x017F, 0) == false
        return ShapeOutline(listOf(ShapePath(path, if (!noFill || closed) FillMode.Norm else FillMode.None, true)), 0f, 0f, w, h)
    }

    private fun array(b: ByteArray?): Pair<ByteArray, Int>? {
        if (b == null || b.size < 6) return null
        return b to u16(b, 4)
    }

    /** Dolgu: düz, geçişli, resimli, desenli. */
    private fun fill(p: EProps, type: Int, picture: Boolean, ctx: EscherContext, w: Float, h: Float): FillSpec? {
        val explicit = p.flag(0x01BF, 4)
        val noFillByDefault = picture || type == 20 || type in 32..40 || p.has(0x0145) && p.flag(0x017F, 0) == false
        val filled = explicit ?: !noFillByDefault
        if (!filled) return null
        val alpha = (p.fixed(0x0182) ?: 1f).coerceIn(0f, 1f)
        val main = (color(p[0x0181], ctx) ?: Argb.WHITE).let { if (alpha < 1f) Argb.withAlpha(it, alpha) else it }
        val back = color(p[0x0183], ctx) ?: Argb.WHITE
        return when (p[0x0180] ?: 0) {
            1 -> FillSpec.Solid(Argb.mix(main, back, 0.5f))
            2, 3 -> {
                val img = p[0x0186]?.let { ctx.blip(it) }
                if (img != null) FillSpec.Picture(img, (p[0x0180] ?: 0) == 2, null, null, alpha) else FillSpec.Solid(main)
            }
            4, 5, 6, 7, 8 -> gradient(p, main, back, ctx)
            9 -> ctx.background?.let { FillSpec.Solid(it) }
            else -> FillSpec.Solid(main)
        }
    }

    private fun gradient(p: EProps, main: Int, back: Int, ctx: EscherContext): FillSpec {
        val kind = p[0x0180] ?: 4
        var angle = p.fixed(0x018B) ?: 0f
        val focus = p[0x018C] ?: 0
        val stops = ArrayList<Pair<Float, Int>>()
        p.complex(0x0197)?.let { b ->
            if (b.size >= 6) {
                var o = 6
                while (o + 8 <= b.size) {
                    val c = color(s32(b, o), ctx)
                    val pos = s32(b, o + 4) / 65536f
                    if (c != null) stops.add(pos.coerceIn(0f, 1f) to c)
                    o += 8
                }
            }
        }
        if (stops.size < 2) {
            stops.clear()
            when {
                focus == 100 || focus == -100 -> { stops.add(0f to back); stops.add(1f to main) }
                focus == 50 || focus == -50 -> { stops.add(0f to main); stops.add(0.5f to back); stops.add(1f to main) }
                else -> { stops.add(0f to main); stops.add(1f to back) }
            }
        }
        stops.sortBy { it.first }
        if (angle < 0f) angle += 360f
        val colors = IntArray(stops.size) { stops[it].second }
        val positions = FloatArray(stops.size) { stops[it].first }
        return if (kind == 4 || kind == 7) {
            FillSpec.Gradient(colors, positions, (90f - angle + 360f) % 360f, false, null, null)
        } else {
            FillSpec.Gradient(colors.reversedArray(), FloatArray(positions.size) { 1f - positions[positions.size - 1 - it] }, 0f, false, "circle", null)
        }
    }

    /** Çizgi: renk, kalınlık, kesik çizgi, uçlar, ok başları. */
    private fun line(p: EProps, type: Int, picture: Boolean, ctx: EscherContext): LineSpec? {
        val explicit = p.flag(0x01FF, 3)
        val on = explicit ?: (if (picture) p.has(0x01C0) || p.has(0x01CB) else true)
        if (!on) return null
        val alpha = (p.fixed(0x01C1) ?: 1f).coerceIn(0f, 1f)
        val color = (color(p[0x01C0], ctx) ?: Argb.BLACK).let { if (alpha < 1f) Argb.withAlpha(it, alpha) else it }
        val w = max((p[0x01CB] ?: 9525) / EMU_PER_PT, 0.25f)
        val dash = when (p[0x01CE] ?: 0) {
            1, 6 -> floatArrayOf(3 * w, w)
            2, 5 -> floatArrayOf(w, w)
            3, 8 -> floatArrayOf(3 * w, w, w, w)
            4 -> floatArrayOf(3 * w, w, w, w, w, w)
            7 -> floatArrayOf(8 * w, 3 * w)
            9 -> floatArrayOf(8 * w, 3 * w, w, 3 * w)
            10 -> floatArrayOf(8 * w, 3 * w, w, 3 * w, w, 3 * w)
            else -> null
        }
        val join = when (p[0x01D6] ?: 2) { 0 -> LineJoin.Bevel; 1 -> LineJoin.Miter; else -> LineJoin.Round }
        val cap = when (p[0x01D7] ?: 2) { 0 -> LineCap.Round; 1 -> LineCap.Square; else -> LineCap.Butt }
        fun arrow(kind: Int?, width: Int?, length: Int?): ArrowSpec? {
            val k = when (kind ?: 0) {
                1 -> ArrowKind.Triangle
                2 -> ArrowKind.Stealth
                3 -> ArrowKind.Diamond
                4 -> ArrowKind.Oval
                5 -> ArrowKind.Arrow
                else -> return null
            }
            return ArrowSpec(k, width ?: 1, length ?: 1)
        }
        return LineSpec(
            w, color, dash, cap, join,
            arrow(p[0x01D0], p[0x01D2], p[0x01D3]),
            arrow(p[0x01D1], p[0x01D4], p[0x01D5]),
        )
    }

    /** WordArt: metin kutuya sığdırılır. */
    private fun wordArt(text: String, p: EProps, w: Float, h: Float, ctx: EscherContext): List<Op> {
        val fontName = p.string(0x00C5)
        val bold = p.flag(0x00FF, 5) == true
        val italic = p.flag(0x00FF, 4) == true
        val face = FontBook.current.resolve(fontName, bold, italic)
        val color = color(p[0x0181], ctx) ?: Argb.BLACK
        val lines = text.split('\n', '\r').filter { it.isNotEmpty() }.ifEmpty { return emptyList() }
        val widest = lines.maxOf { face.measure(it) }
        if (widest <= 0f) return emptyList()
        val size = minOf(h / lines.size / face.lineHeight, w / widest)
        val lineH = size * face.lineHeight
        val top = (h - lineH * lines.size) / 2
        val alpha = (p.fixed(0x0182) ?: 1f).coerceIn(0f, 1f)
        val fill = if (alpha < 1f) Argb.withAlpha(color, alpha) else color
        val out = ArrayList<Op>()
        for ((i, s) in lines.withIndex()) {
            val natural = face.measure(s) * size
            out.add(TextOp((w - natural) / 2, top + lineH * i + size * face.ascent, s, face, size, fill, natural, 0f))
        }
        return out
    }

    /** OfficeArtCOLORREF → ARGB. Şema dizini [EscherContext.scheme] ile çözülür; sistem renkleri desteklenmez. */
    fun color(v: Int?, ctx: EscherContext): Int? {
        v ?: return null
        val flags = v ushr 24
        val r = v and 0xFF
        val g = (v shr 8) and 0xFF
        val b = (v shr 16) and 0xFF
        return when {
            flags and 0x08 != 0 -> ctx.scheme(r)
            flags and 0x10 != 0 -> null
            else -> Argb.rgb(r, g, b)
        }
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun s16(b: ByteArray, o: Int) = u16(b, o).toShort().toInt()
    private fun s32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)
}
