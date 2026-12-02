package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Fill
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFill
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.LinearGradient
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.PatternFill
import com.eayd.arkive.doc.page.RadialGradient
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** EMU → nokta. */
const val EMU_PER_PT = 12700f

/** Çözülmüş dolgu tanımı; şekil kutusuna göre [Fill]'e çevrilir. */
sealed class FillSpec {
    object None : FillSpec()
    class Solid(val color: Int) : FillSpec()
    class Gradient(val colors: IntArray, val stops: FloatArray, val angle: Float, val scaled: Boolean, val path: String?, val focus: Box?) : FillSpec()
    class Picture(val image: ImageRef, val tile: Boolean, val crop: Box?, val stretch: Box?, val alpha: Float) : FillSpec()
    class Pattern(val fg: Int, val bg: Int, val bits: Long) : FillSpec()

    /** Dolgunun kaplayıcılığı (0..1): yarı saydam dolgunun gölgesi de o kadar saydamdır. */
    fun opacity(): Float = when (this) {
        is Solid -> Argb.alpha(color) / 255f
        is Gradient -> if (colors.isEmpty()) 1f else colors.map { Argb.alpha(it) }.average().toFloat() / 255f
        is Picture -> alpha
        is Pattern -> max(Argb.alpha(fg), Argb.alpha(bg)) / 255f
        None -> 0f
    }

    /** Ortalama renk (geçişli çizgi, açma/koyulaştırma için). */
    fun mainColor(): Int? = when (this) {
        is Solid -> color
        is Gradient -> colors.getOrNull(colors.size / 2)
        is Pattern -> fg
        else -> null
    }

    /** [box] kutusundaki şekil için dolgu. [mode] yolun açık/koyu dolgusu. */
    fun toFill(box: Box, mode: FillMode = FillMode.Norm): Fill? {
        fun adjust(c: Int): Int = when (mode) {
            FillMode.Lighten -> DrawingColor.hsl(c) { h, s, l -> Triple(h, s, l + (1 - l) * 0.4f) }
            FillMode.LightenLess -> DrawingColor.hsl(c) { h, s, l -> Triple(h, s, l + (1 - l) * 0.2f) }
            FillMode.Darken -> DrawingColor.hsl(c) { h, s, l -> Triple(h, s, l * 0.6f) }
            FillMode.DarkenLess -> DrawingColor.hsl(c) { h, s, l -> Triple(h, s, l * 0.8f) }
            else -> c
        }
        if (mode == FillMode.None) return null
        return when (this) {
            None -> null
            is Solid -> SolidFill(adjust(color))
            is Pattern -> PatternFill(adjust(fg), adjust(bg), bits)
            is Picture -> {
                val r = stretch?.let { s -> Box(box.left + box.width * s.left, box.top + box.height * s.top, box.right - box.width * s.right, box.bottom - box.height * s.bottom) } ?: box
                ImageFill(image, r, tile, alpha)
            }
            is Gradient -> {
                val cs = IntArray(colors.size) { adjust(colors[it]) }
                if (path != null) {
                    val f = focus ?: Box(0.5f, 0.5f, 0.5f, 0.5f)
                    val cx = box.left + box.width * (f.left + (1 - f.right - f.left) / 2)
                    val cy = box.top + box.height * (f.top + (1 - f.bottom - f.top) / 2)
                    val rx = max(box.width, 1f) * (if (path == "circle") 0.7071f else 0.5f) * (1f + abs(0.5f - (f.left + (1 - f.right - f.left) / 2)) * 2)
                    val ry = max(box.height, 1f) * (if (path == "circle") 0.7071f else 0.5f) * (1f + abs(0.5f - (f.top + (1 - f.bottom - f.top) / 2)) * 2)
                    RadialGradient(cx, cy, rx, ry, cs.reversedArray(), FloatArray(stops.size) { 1f - stops[stops.size - 1 - it] })
                } else {
                    val rad = Math.toRadians(angle.toDouble())
                    val cx = box.left + box.width / 2
                    val cy = box.top + box.height / 2
                    val dx = cos(rad).toFloat()
                    val dy = sin(rad).toFloat()
                    val half = (abs(box.width * dx) + abs(box.height * dy)) / 2
                    LinearGradient(cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half, cs, stops)
                }
            }
        }
    }
}

enum class ArrowKind { None, Triangle, Stealth, Diamond, Oval, Arrow }

class ArrowSpec(val kind: ArrowKind, val width: Int, val length: Int)

/** Çözülmüş çizgi tanımı. */
class LineSpec(
    val width: Float,
    val color: Int,
    val dash: FloatArray?,
    val cap: LineCap,
    val join: LineJoin,
    val head: ArrowSpec?,
    val tail: ArrowSpec?,
) {
    fun toStroke(): Stroke = Stroke(width, color, dash, cap, join, 8f)
}

/** Şekil dolgusu, çizgisi ve gölgesi: spPr ile tema stil başvuruları (fillRef, lnRef) birlikte çözülür. */
object DrawingStyle {

    /**
     * [props] şeklin spPr'si; [styleFill] fillRef (tema stili ve rengi); [images] r:embed → resim; [group] a:grpFill
     * için üst grubun dolgusu.
     */
    fun fill(props: XmlNode?, theme: Theme, styleFill: XmlNode? = null, images: (String?) -> ImageRef? = { null }, group: FillSpec? = null): FillSpec? {
        props?.kids?.firstOrNull { it.name in FILL_NAMES }?.let { node ->
            val base = fillOf(node, theme, null, images, group)
            val overlay = props.child("a:effectLst")?.child("a:fillOverlay") ?: return base
            return overlaid(base, overlay, theme, images, group)
        }
        val ref = styleFill ?: return null
        val idx = ref["idx"]?.toIntOrNull() ?: return null
        if (idx == 0) return FillSpec.None
        val phClr = DrawingColor.parse(ref, theme)
        val list = if (idx >= 1000) theme.backgroundStyles else theme.fillStyles
        val node = list.getOrNull((if (idx >= 1000) idx - 1001 else idx - 1)) ?: return phClr?.let { FillSpec.Solid(it) }
        return fillOf(node, theme, phClr, images, group)
    }

    /**
     * a:fillOverlay: üstteki dolgu alttakiyle karışır. Karışım kipleri çizim listesinde olmadığından üstteki dolgu,
     * alttaki resmin saydamlığıyla çizilir; doku üzerine renk bindirmenin yakın görüntüsüdür.
     */
    private fun overlaid(base: FillSpec?, overlay: XmlNode, theme: Theme, images: (String?) -> ImageRef?, group: FillSpec?): FillSpec? {
        val top = overlay.kids.firstOrNull { it.name in FILL_NAMES }?.let { fillOf(it, theme, null, images, group) } ?: return base
        if (base == null || base is FillSpec.None) return base
        val alpha = (base as? FillSpec.Picture)?.alpha ?: 1f
        if (alpha >= 1f) return top
        return when (top) {
            is FillSpec.Solid -> FillSpec.Solid(Argb.withAlpha(top.color, alpha))
            is FillSpec.Gradient -> FillSpec.Gradient(IntArray(top.colors.size) { Argb.withAlpha(top.colors[it], alpha) }, top.stops, top.angle, top.scaled, top.path, top.focus)
            is FillSpec.Pattern -> FillSpec.Pattern(Argb.withAlpha(top.fg, alpha), Argb.withAlpha(top.bg, alpha), top.bits)
            else -> top
        }
    }

    private val FILL_NAMES = setOf("a:noFill", "a:solidFill", "a:gradFill", "a:blipFill", "a:pattFill", "a:grpFill")

    fun fillOf(node: XmlNode, theme: Theme, phClr: Int?, images: (String?) -> ImageRef?, group: FillSpec?): FillSpec? = when (node.name) {
        "a:noFill" -> FillSpec.None
        "a:solidFill" -> DrawingColor.parse(node, theme, phClr)?.let { FillSpec.Solid(it) } ?: FillSpec.None
        "a:grpFill" -> group ?: FillSpec.None
        "a:gradFill" -> gradient(node, theme, phClr)
        "a:pattFill" -> {
            val fg = DrawingColor.parse(node.child("a:fgClr"), theme, phClr) ?: Argb.BLACK
            val bg = DrawingColor.parse(node.child("a:bgClr"), theme, phClr) ?: Argb.WHITE
            FillSpec.Pattern(fg, bg, Patterns.bits(node["prst"]))
        }
        "a:blipFill" -> {
            val blip = node.child("a:blip")
            val img = images(blip?.get("r:embed") ?: blip?.get("embed"))
            if (img == null) FillSpec.Solid(Argb.rgb(200, 200, 200)) else {
                val alpha = blip?.child("a:alphaModFix")?.get("amt")?.toIntOrNull()?.let { it / 100_000f } ?: 1f
                FillSpec.Picture(img, node.child("a:tile") != null, rectOf(node.child("a:srcRect")), node.path("a:stretch", "a:fillRect")?.let { rectOf(it) }, alpha)
            }
        }
        else -> null
    }

    /** srcRect/fillRect (binde yüz, l/t/r/b) → oranlar; boşsa null. */
    fun rectOf(n: XmlNode?): Box? {
        n ?: return null
        fun v(k: String) = (n[k]?.parseFloatOrNull() ?: 0f) / 100_000f
        val b = Box(v("l"), v("t"), v("r"), v("b"))
        return if (b.left == 0f && b.top == 0f && b.right == 0f && b.bottom == 0f) null else b
    }

    private fun gradient(node: XmlNode, theme: Theme, phClr: Int?): FillSpec {
        val gs = node.child("a:gsLst")?.children("a:gs").orEmpty()
            .mapNotNull { g -> DrawingColor.parse(g, theme, phClr)?.let { (g["pos"]?.parseFloatOrNull() ?: 0f) / 100_000f to it } }
            .sortedBy { it.first }
        if (gs.isEmpty()) return FillSpec.None
        if (gs.size == 1) return FillSpec.Solid(gs[0].second)
        val lin = node.child("a:lin")
        val path = node.child("a:path")
        val angle = (lin?.get("ang")?.parseFloatOrNull() ?: 0f) / 60_000f
        return FillSpec.Gradient(
            gs.map { it.second }.toIntArray(), gs.map { it.first }.toFloatArray(), angle, lin?.get("scaled") == "1",
            path?.get("path"), rectOf(path?.child("a:fillToRect")),
        )
    }

    /** spPr/a:ln ve lnRef. [defaultWidth] çizgi kalınlığı verilmemişse. */
    fun line(props: XmlNode?, theme: Theme, styleLine: XmlNode? = null): LineSpec? {
        val ln = props?.child("a:ln")
        var base: XmlNode? = null
        var phClr: Int? = null
        if (styleLine != null) {
            val idx = styleLine["idx"]?.toIntOrNull() ?: 0
            if (idx > 0) {
                base = theme.lineStyles.getOrNull(idx - 1)
                phClr = DrawingColor.parse(styleLine, theme)
            }
        }
        if (ln == null && base == null) return null
        fun pick(name: String): XmlNode? = ln?.child(name) ?: base?.child(name)
        val fillNode = ln?.kids?.firstOrNull { it.name in FILL_NAMES } ?: base?.kids?.firstOrNull { it.name in FILL_NAMES }
        val color = when (fillNode?.name) {
            "a:noFill" -> return null
            null -> phClr ?: return null
            else -> fillOf(fillNode, theme, phClr, { null }, null)?.mainColor() ?: return null
        }
        val w = ((ln?.get("w") ?: base?.get("w"))?.parseFloatOrNull() ?: 9525f) / EMU_PER_PT
        val width = max(w, 0.25f)
        val cap = when (ln?.get("cap") ?: base?.get("cap")) { "rnd" -> LineCap.Round; "sq" -> LineCap.Square; else -> LineCap.Butt }
        val join = when {
            pick("a:round") != null -> LineJoin.Round
            pick("a:bevel") != null -> LineJoin.Bevel
            else -> LineJoin.Miter
        }
        val dash = pick("a:prstDash")?.get("val")?.let { dashFor(it, width) }
            ?: pick("a:custDash")?.children("a:ds")?.flatMap { d ->
                listOf((d["d"]?.parseFloatOrNull() ?: 100_000f) / 100_000f * width, (d["sp"]?.parseFloatOrNull() ?: 100_000f) / 100_000f * width)
            }?.toFloatArray()?.takeIf { it.isNotEmpty() }
        return LineSpec(width, color, dash, cap, join, arrow(pick("a:headEnd")), arrow(pick("a:tailEnd")))
    }

    private fun arrow(n: XmlNode?): ArrowSpec? {
        n ?: return null
        val kind = when (n["type"]) {
            "triangle" -> ArrowKind.Triangle
            "stealth" -> ArrowKind.Stealth
            "diamond" -> ArrowKind.Diamond
            "oval" -> ArrowKind.Oval
            "arrow" -> ArrowKind.Arrow
            else -> return null
        }
        fun size(v: String?) = when (v) { "sm" -> 0; "lg" -> 2; else -> 1 }
        return ArrowSpec(kind, size(n["w"]), size(n["len"]))
    }

    fun dashFor(name: String, w: Float): FloatArray? = when (name) {
        "dot", "sysDot" -> floatArrayOf(w, w)
        "dash", "sysDash" -> floatArrayOf(3 * w, (if (name == "dash") 4 else 1) * w)
        "lgDash" -> floatArrayOf(8 * w, 3 * w)
        "dashDot", "sysDashDot" -> floatArrayOf(4 * w, 3 * w, w, 3 * w)
        "lgDashDot" -> floatArrayOf(8 * w, 3 * w, w, 3 * w)
        "lgDashDotDot", "sysDashDotDot" -> floatArrayOf(8 * w, 3 * w, w, 3 * w, w, 3 * w)
        else -> null
    }

    /**
     * Şekli çizer: [outline] yolları, dolgu ve çizgi; açık yollarda ok uçları. Çıktı şeklin kendi
     * koordinatlarındadır (0,0)-(w,h).
     */
    fun render(outline: ShapeOutline, fill: FillSpec?, line: LineSpec?, w: Float, h: Float, shadow: Shadow? = null): List<Op> {
        val ops = ArrayList<Op>()
        val box = Box(0f, 0f, w, h)
        if (shadow != null) {
            val sh = ArrayList<Op>()
            val filled = fill?.let { Argb.withAlpha(shadow.color, it.opacity()) } ?: shadow.color
            for (p in outline.paths) {
                if (p.fill != FillMode.None && fill != null && fill !is FillSpec.None) sh.add(ShapeOp(p.path, SolidFill(filled)))
                else if (p.stroke && line != null) sh.add(ShapeOp(p.path, null, Stroke(line.width, shadow.color)))
            }
            if (sh.isNotEmpty()) ops.add(Group(sh, Affine.translate(shadow.dx, shadow.dy)))
        }
        for (p in outline.paths) {
            val f = if (fill != null && p.fill != FillMode.None) fill.toFill(box, p.fill) else null
            val s = if (p.stroke && line != null) line.toStroke() else null
            if (f == null && s == null) continue
            ops.add(ShapeOp(p.path, f, s))
            if (line != null && p.stroke && (line.head != null || line.tail != null)) arrows(p.path, line, ops)
        }
        return ops
    }

    class Shadow(val dx: Float, val dy: Float, val color: Int)

    /** a:effectLst/a:outerShdw → basit kaydırılmış gölge. */
    fun shadow(props: XmlNode?, theme: Theme, styleEffect: XmlNode? = null): Shadow? {
        val own = props?.child("a:effectLst")
        val phClr = styleEffect?.let { DrawingColor.parse(it, theme) }
        val sh = if (own != null) own.child("a:outerShdw") else {
            val idx = styleEffect?.get("idx")?.toIntOrNull() ?: 0
            theme.effectStyles.getOrNull(idx - 1)?.path("a:effectLst", "a:outerShdw")
        } ?: return null
        val dist = (sh["dist"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val dir = (sh["dir"]?.parseFloatOrNull() ?: 0f) / 60_000f
        val color = DrawingColor.parse(sh, theme, phClr) ?: Argb.of(90, 0, 0, 0)
        if (dist <= 0f) return null
        val rad = Math.toRadians(dir.toDouble())
        return Shadow((dist * cos(rad)).toFloat(), (dist * sin(rad)).toFloat(), color)
    }

    private fun arrows(path: PathData, line: LineSpec, out: MutableList<Op>) {
        val c = path.coords
        if (c.size < 4) return
        val verbs = path.verbs
        if (verbs.any { it == PathData.CLOSE }) return
        val x0 = c[0]; val y0 = c[1]
        var nx = c[2]; var ny = c[3]
        var k = 2
        while ((nx == x0 && ny == y0) && k + 2 < c.size) { k += 2; nx = c[k]; ny = c[k + 1] }
        val xe = c[c.size - 2]; val ye = c[c.size - 1]
        var px = c[c.size - 4]; var py = c[c.size - 3]
        var j = c.size - 4
        while ((px == xe && py == ye) && j >= 2) { j -= 2; px = c[j]; py = c[j + 1] }
        line.head?.let { arrowHead(out, x0, y0, atan2((y0 - ny).toDouble(), (x0 - nx).toDouble()), it, line) }
        line.tail?.let { arrowHead(out, xe, ye, atan2((ye - py).toDouble(), (xe - px).toDouble()), it, line) }
    }

    private fun arrowHead(out: MutableList<Op>, x: Float, y: Float, angle: Double, a: ArrowSpec, line: LineSpec) {
        val w = max(line.width, 1f)
        val len = w * (2f + a.length * 1.5f)
        val half = w * (1f + a.width * 0.75f)
        val t = Affine.translate(x, y).concat(Affine.rotate(Math.toDegrees(angle).toFloat()))
        val b = PathBuilder()
        when (a.kind) {
            ArrowKind.Triangle -> b.moveTo(0f, 0f).lineTo(-len, -half).lineTo(-len, half).close()
            ArrowKind.Stealth -> b.moveTo(0f, 0f).lineTo(-len, -half).lineTo(-len * 0.6f, 0f).lineTo(-len, half).close()
            ArrowKind.Diamond -> b.moveTo(0f, 0f).lineTo(-len / 2, -half).lineTo(-len, 0f).lineTo(-len / 2, half).close()
            ArrowKind.Oval -> b.ellipse(-len / 2 - len / 2, -half, len / 2 - len / 2, half)
            ArrowKind.Arrow -> {
                b.moveTo(-len, -half).lineTo(0f, 0f).lineTo(-len, half)
                out.add(ShapeOp(b.build().transform(t), null, Stroke(line.width, line.color, null, LineCap.Round, LineJoin.Round)))
                return
            }
            ArrowKind.None -> return
        }
        out.add(ShapeOp(b.build().transform(t), SolidFill(line.color)))
    }

    /** Şekil tam kutusu için uzunluk: çapraz. */
    fun diagonal(w: Float, h: Float): Float = sqrt(w * w + h * h)
}

/** DrawingML desen dolguları (8x8). */
object Patterns {
    private fun rows(vararg r: Int): Long = r.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

    private val MAP: Map<String, Long> = mapOf(
        "pct5" to rows(0x80, 0, 0, 0, 0x08, 0, 0, 0),
        "pct10" to rows(0x80, 0, 0x08, 0, 0x80, 0, 0x08, 0),
        "pct20" to rows(0x88, 0, 0x22, 0, 0x88, 0, 0x22, 0),
        "pct25" to rows(0x88, 0x22, 0x88, 0x22, 0x88, 0x22, 0x88, 0x22),
        "pct30" to rows(0xAA, 0x44, 0xAA, 0x11, 0xAA, 0x44, 0xAA, 0x11),
        "pct40" to rows(0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x11),
        "pct50" to rows(0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x55),
        "pct60" to rows(0xEE, 0x55, 0xBB, 0x55, 0xEE, 0x55, 0xBB, 0x55),
        "pct70" to rows(0x77, 0xFF, 0xDD, 0xFF, 0x77, 0xFF, 0xDD, 0xFF),
        "pct75" to rows(0xEE, 0xFF, 0xBB, 0xFF, 0xEE, 0xFF, 0xBB, 0xFF),
        "pct80" to rows(0xF7, 0xFF, 0x7F, 0xFF, 0xF7, 0xFF, 0x7F, 0xFF),
        "pct90" to rows(0xFF, 0xF7, 0xFF, 0xFF, 0xFF, 0x7F, 0xFF, 0xFF),
        "horz" to rows(0xFF, 0, 0, 0, 0xFF, 0, 0, 0),
        "vert" to rows(0x88, 0x88, 0x88, 0x88, 0x88, 0x88, 0x88, 0x88),
        "ltHorz" to rows(0xFF, 0, 0, 0, 0, 0, 0, 0),
        "ltVert" to rows(0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80),
        "dkHorz" to rows(0xFF, 0xFF, 0, 0, 0xFF, 0xFF, 0, 0),
        "dkVert" to rows(0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC),
        "narHorz" to rows(0xFF, 0, 0xFF, 0, 0xFF, 0, 0xFF, 0),
        "narVert" to rows(0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA),
        "dnDiag" to rows(0x88, 0x44, 0x22, 0x11, 0x88, 0x44, 0x22, 0x11),
        "upDiag" to rows(0x11, 0x22, 0x44, 0x88, 0x11, 0x22, 0x44, 0x88),
        "ltDnDiag" to rows(0x80, 0x40, 0x20, 0x10, 0x08, 0x04, 0x02, 0x01),
        "ltUpDiag" to rows(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80),
        "dkDnDiag" to rows(0xCC, 0x66, 0x33, 0x99, 0xCC, 0x66, 0x33, 0x99),
        "dkUpDiag" to rows(0x33, 0x66, 0xCC, 0x99, 0x33, 0x66, 0xCC, 0x99),
        "wdDnDiag" to rows(0xC1, 0xE0, 0x70, 0x38, 0x1C, 0x0E, 0x07, 0x83),
        "wdUpDiag" to rows(0x83, 0x07, 0x0E, 0x1C, 0x38, 0x70, 0xE0, 0xC1),
        "cross" to rows(0xFF, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80),
        "smGrid" to rows(0xFF, 0x88, 0x88, 0x88, 0xFF, 0x88, 0x88, 0x88),
        "lgGrid" to rows(0xFF, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80),
        "diagCross" to rows(0x81, 0x42, 0x24, 0x18, 0x18, 0x24, 0x42, 0x81),
        "smCheck" to rows(0x99, 0x66, 0x66, 0x99, 0x99, 0x66, 0x66, 0x99),
        "lgCheck" to rows(0xF0, 0xF0, 0xF0, 0xF0, 0x0F, 0x0F, 0x0F, 0x0F),
        "dotGrid" to rows(0xAA, 0, 0x80, 0, 0x80, 0, 0x80, 0),
        "dotDmnd" to rows(0x80, 0, 0x22, 0, 0x08, 0, 0x22, 0),
        "openDmnd" to rows(0x80, 0x41, 0x22, 0x14, 0x08, 0x14, 0x22, 0x41),
        "solidDmnd" to rows(0x08, 0x1C, 0x3E, 0x7F, 0x3E, 0x1C, 0x08, 0),
        "smConfetti" to rows(0x80, 0x04, 0x40, 0x02, 0x20, 0x01, 0x10, 0x08),
        "lgConfetti" to rows(0xC1, 0x18, 0x18, 0x83, 0x30, 0x06, 0x06, 0x60),
        "horzBrick" to rows(0xFF, 0x80, 0x80, 0x80, 0xFF, 0x08, 0x08, 0x08),
        "diagBrick" to rows(0x80, 0x40, 0x20, 0x10, 0x18, 0x24, 0x42, 0x81),
        "weave" to rows(0x88, 0x54, 0x22, 0x45, 0x88, 0x14, 0x22, 0x51),
        "plaid" to rows(0xAA, 0x55, 0xAA, 0x55, 0xF0, 0xF0, 0xF0, 0xF0),
        "divot" to rows(0, 0x08, 0x10, 0x08, 0, 0x80, 0x01, 0x80),
        "shingle" to rows(0x81, 0x42, 0x24, 0x18, 0x06, 0x01, 0x80, 0x80),
        "wave" to rows(0, 0x18, 0xA4, 0x03, 0, 0x18, 0xA4, 0x03),
        "trellis" to rows(0xFF, 0x66, 0xFF, 0x99, 0xFF, 0x66, 0xFF, 0x99),
        "zigZag" to rows(0x81, 0x42, 0x24, 0x18, 0x81, 0x42, 0x24, 0x18),
        "sphere" to rows(0x77, 0x89, 0x8F, 0x8F, 0x77, 0x98, 0xF8, 0xF8),
        "dashHorz" to rows(0xF0, 0, 0, 0, 0x0F, 0, 0, 0),
        "dashVert" to rows(0x80, 0x80, 0x80, 0x80, 0x08, 0x08, 0x08, 0x08),
        "dashDnDiag" to rows(0x88, 0x44, 0x22, 0x11, 0, 0, 0, 0),
        "dashUpDiag" to rows(0x11, 0x22, 0x44, 0x88, 0, 0, 0, 0),
    )

    fun bits(name: String?): Long = MAP[name] ?: MAP.getValue("pct50")

    /** Word gölgelendirme yüzdesi (pct10, pct12 …) → ön plan oranı; desen değilse null. */
    fun percent(name: String?): Float? {
        val n = name?.removePrefix("pct")?.toIntOrNull() ?: return null
        return when (n) {
            12 -> 0.125f
            37 -> 0.375f
            62 -> 0.625f
            87 -> 0.875f
            else -> n / 100f
        }
    }
}
