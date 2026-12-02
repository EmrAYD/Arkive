package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.drawingml.FillMode
import com.eayd.arkive.doc.drawingml.ShapeOutline
import com.eayd.arkive.doc.graphics.Svg
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFill
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.LinearGradient
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.RadialGradient
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.xml.Base64
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ODF çizim biçimi (graphic-properties): dolgu (düz, geçiş, tarama, döşeme resmi), saydamlık ve saydamlık geçişi,
 * çizgi (kalınlık, renk, kesikler, uç ve birleşim biçimi, ok uçları) ve gölge. [shapeDefaults] ise yazılmamış dolgu ve
 * çizgi LibreOffice varsayılanıdır (mavi dolgu, koyu mavi çizgi), değilse yoktur.
 */
internal class OdfPaint(
    private val st: OdfStyles,
    val g: Map<String, String>,
    private val image: (String?) -> ImageRef?,
    shapeDefaults: Boolean,
) {
    private val kind = g["draw:fill"] ?: if (shapeDefaults) "solid" else "none"
    val fillColor: Int = OdfUnits.color(g["draw:fill-color"]) ?: Argb.rgb(0x72, 0x9F, 0xCF)
    private val opacity: Float = (
        OdfUnits.percent(g["draw:opacity"]) ?: OdfUnits.percent(g["draw:transparency"])?.let { 1f - it } ?: 1f
        ).coerceIn(0f, 1f)
    private val opacityGradient: Gradient? = st.drawing("draw:opacity", g["draw:opacity-name"])?.let { Gradient.opacity(it) }

    val hasFill: Boolean get() = kind != "none" && opacity > 0f

    /** Dolgunun ana rengi (geçişte ortası). */
    val mainColor: Int
        get() = if (kind == "gradient") {
            st.drawing("draw:gradient", g["draw:fill-gradient-name"])?.let { Gradient.of(it) }?.let { Gradient.mix(it.colors.first(), it.colors.last(), 0.5f) } ?: fillColor
        } else fillColor

    private val strokeKind = g["draw:stroke"] ?: if (shapeDefaults) "solid" else "none"
    private val strokeWidth = OdfUnits.length(g["svg:stroke-width"]) ?: 0f
    val strokeColor: Int = Argb.withAlpha(
        OdfUnits.color(g["svg:stroke-color"]) ?: Argb.rgb(0x34, 0x65, 0xA4),
        (OdfUnits.percent(g["svg:stroke-opacity"]) ?: g["svg:stroke-opacity"]?.parseFloatOrNull() ?: 1f).coerceIn(0f, 1f),
    )

    /** Çizgi; yoksa null. Kalınlığı sıfır olan "kıl çizgi" yarım noktadır. */
    val stroke: Stroke? by lazy(LazyThreadSafetyMode.NONE) {
        if (strokeKind == "none" || Argb.alpha(strokeColor) == 0) return@lazy null
        val w = if (strokeWidth <= 0f) HAIRLINE else strokeWidth
        val cap = when (g["svg:stroke-linecap"]) { "round" -> LineCap.Round; "square" -> LineCap.Square; else -> LineCap.Butt }
        val join = when (g["draw:stroke-linejoin"]) { "miter" -> LineJoin.Miter; "bevel", "none" -> LineJoin.Bevel; else -> LineJoin.Round }
        val dashNode = if (strokeKind == "dash") st.drawing("draw:stroke-dash", g["draw:stroke-dash"]) else null
        var dashCap = cap
        val dash = dashNode?.let {
            if (it["draw:style"] == "round") dashCap = LineCap.Round
            dash(it, w)
        }
        Stroke(w, strokeColor, dash, dashCap, join, 8f)
    }

    val hasShadow: Boolean get() = g["draw:shadow"] == "visible"

    /**
     * Şekil: parıltı, gölge, her alt yolun dolgusu ve çizgisi ([w] x [h] kutusunda). [colorData] eski Office
     * şekillerinde dolgulu alt yolların sırayla açılıp koyulaşmasıdır (bkz. [EnhancedGeometry.colorData]).
     */
    fun draw(outline: ShapeOutline, w: Float, h: Float, out: MutableList<Op>, colorData: Long = 0L) {
        val box = Box(0f, 0f, w, h)
        glow(outline, out)
        if (hasShadow) shadow(outline, out)
        var filled = 0
        for (p in outline.paths) {
            if (p.fill != FillMode.None && hasFill) {
                val lum = if (colorData != 0L) EnhancedGeometry.luminance(colorData, filled) else 0
                fill(p.path, box, p.fill, out, lum)
                filled++
            }
            if (p.stroke) line(p.path, out)
        }
    }

    /** loext:glow-radius: şeklin çevresinde dışa doğru solan renkli hale. */
    private fun glow(outline: ShapeOutline, out: MutableList<Op>) {
        val r = OdfUnits.length(g["loext:glow-radius"]) ?: return
        if (r <= 0f) return
        val color = OdfUnits.color(g["loext:glow-color"]) ?: return
        val a = 1f - (OdfUnits.percent(g["loext:glow-transparency"]) ?: 0f).coerceIn(0f, 1f)
        val ops = ArrayList<Op>()
        for (i in 4 downTo 1) {
            val c = Argb.withAlpha(color, a * 0.3f)
            for (p in outline.paths) ops.add(ShapeOp(p.path, null, Stroke(2 * r * i / 4f, c, null, LineCap.Round, LineJoin.Round)))
        }
        out.add(Group(ops))
    }

    /** Gölge: dolgulu yollar gölge renginde dolu, dolgusuzlar gölge renginde çizgi; kaydırılmış. */
    fun shadow(outline: ShapeOutline, out: MutableList<Op>, solid: Boolean = false) {
        val dx = OdfUnits.length(g["draw:shadow-offset-x"]) ?: 5.67f
        val dy = OdfUnits.length(g["draw:shadow-offset-y"]) ?: 5.67f
        val a = (OdfUnits.percent(g["draw:shadow-opacity"]) ?: OdfUnits.percent(g["draw:shadow-transparency"])?.let { 1f - it } ?: 1f).coerceIn(0f, 1f)
        val blur = OdfUnits.length(g["loext:shadow-blur"]) ?: 0f
        val color = Argb.withAlpha(OdfUnits.color(g["draw:shadow-color"]) ?: Argb.rgb(128, 128, 128), a * (if (blur > 0f) 0.7f else 1f))
        val ops = ArrayList<Op>()
        for (p in outline.paths) {
            val s = stroke
            when {
                p.fill != FillMode.None && (hasFill || solid) -> ops.add(ShapeOp(p.path, SolidFill(color), if (p.stroke && s != null) Stroke(s.width, color, s.dash, s.cap, s.join) else null))
                p.stroke && s != null -> ops.add(ShapeOp(p.path, null, Stroke(s.width, color, s.dash, s.cap, s.join)))
            }
        }
        if (ops.isNotEmpty()) out.add(Group(ops, Affine.translate(dx, dy)))
    }

    /** Yolun dolgusu; [box] geçiş ve resimlerin ölçüldüğü şekil kutusu. */
    fun fill(path: PathData, box: Box, mode: FillMode, out: MutableList<Op>, lum: Int = 0) {
        if (!hasFill || mode == FillMode.None) return
        if (lum != 0) {
            val tmp = ArrayList<Op>()
            fill(path, box, mode, tmp, 0)
            for (op in tmp) out.add(if (op is ShapeOp && op.fill is SolidFill) ShapeOp(op.path, SolidFill(luminance((op.fill as SolidFill).color, lum)), op.stroke) else op)
            return
        }
        when (kind) {
            "gradient" -> {
                val grad = st.drawing("draw:gradient", g["draw:fill-gradient-name"])?.let { Gradient.of(it) }
                if (grad == null) { out.add(ShapeOp(path, SolidFill(shade(alpha(fillColor, 0.5f), mode)))); return }
                val alphas = opacityGradient
                val colors = IntArray(grad.colors.size) { k ->
                    val a = if (alphas != null) alphas.alphaAt(grad, grad.stops[k]) else opacity
                    shade(alpha(grad.colors[k], a), mode)
                }
                grad.render(path, box, colors, out)
            }
            "hatch" -> {
                if (g["draw:fill-hatch-solid"] == "true") out.add(ShapeOp(path, solid(mode)))
                st.drawing("draw:hatch", g["draw:fill-hatch-name"])?.let { hatch(it, path, box, mode, out) }
            }
            "bitmap" -> bitmap(path, box, mode, out)
            else -> {
                val og = opacityGradient
                if (og != null) {
                    val c = shade(fillColor, mode)
                    og.render(path, box, IntArray(og.colors.size) { Argb.withAlpha(c, Argb.red(og.colors[it]) / 255f) }, out)
                } else {
                    out.add(ShapeOp(path, solid(mode)))
                }
            }
        }
    }

    private fun solid(mode: FillMode) = SolidFill(shade(alpha(fillColor, opacity), mode))

    private fun alpha(c: Int, a: Float): Int = if (a >= 1f) c else Argb.withAlpha(c, a)

    private fun averageAlpha(): Float = opacityGradient?.let { og -> og.colors.map { Argb.red(it) / 255f }.average().toFloat() } ?: opacity

    /** Alt yol tonu (LibreOffice): koyulaştırma siyahla, açma beyazla karıştırır. */
    private fun shade(c: Int, mode: FillMode): Int {
        val k = when (mode) {
            FillMode.Darken -> -0.4f
            FillMode.DarkenLess -> -0.2f
            FillMode.Lighten -> 0.4f
            FillMode.LightenLess -> 0.2f
            else -> return c
        }
        fun ch(v: Int) = (if (k < 0f) v * (1f + k) else v * (1f - k) + 255f * k).toInt().coerceIn(0, 255)
        return Argb.of(Argb.alpha(c), ch(Argb.red(c)), ch(Argb.green(c)), ch(Argb.blue(c)))
    }

    /** Eski Office şekli tonu: HSV'de artı değer doygunluğu azaltıp parlaklığı artırır, eksi değer koyulaştırır. */
    private fun luminance(c: Int, lum: Int): Int {
        val r = Argb.red(c) / 255f
        val gr = Argb.green(c) / 255f
        val b = Argb.blue(c) / 255f
        val mx = max(r, max(gr, b))
        val mn = min(r, min(gr, b))
        var v = mx
        var sat = if (mx > 0f) (mx - mn) / mx else 0f
        val hue = when {
            mx == mn -> 0f
            mx == r -> (60f * (gr - b) / (mx - mn) + 360f) % 360f
            mx == gr -> 60f * (b - r) / (mx - mn) + 120f
            else -> 60f * (r - gr) / (mx - mn) + 240f
        }
        val l = lum / 100f
        if (l > 0f) { sat *= (1f - l); v = l + (1f - l) * v } else v *= (1f + l)
        v = v.coerceIn(0f, 1f)
        sat = sat.coerceIn(0f, 1f)
        val h6 = hue / 60f
        val i = h6.toInt() % 6
        val f = h6 - h6.toInt()
        val p = v * (1 - sat)
        val q = v * (1 - sat * f)
        val t = v * (1 - sat * (1 - f))
        val (rr, gg, bb) = when (i) {
            0 -> Triple(v, t, p)
            1 -> Triple(q, v, p)
            2 -> Triple(p, v, t)
            3 -> Triple(p, q, v)
            4 -> Triple(t, p, v)
            else -> Triple(v, p, q)
        }
        return Argb.of(Argb.alpha(c), (rr * 255 + 0.5f).toInt(), (gg * 255 + 0.5f).toInt(), (bb * 255 + 0.5f).toInt())
    }

    /** draw:hatch: tek, çift ya da üçlü çizgi tarama; şekle kırpılır. */
    private fun hatch(n: XmlNode, path: PathData, box: Box, mode: FillMode, out: MutableList<Op>) {
        val color = shade(alpha(OdfUnits.color(n["draw:color"]) ?: Argb.BLACK, averageAlpha()), mode)
        val dist = (OdfUnits.length(n["draw:distance"]) ?: 2.83f).coerceAtLeast(1f)
        val base = OdfAngles.degrees(n["draw:rotation"])
        val angles = when (n["draw:style"]) {
            "double" -> listOf(base, base + 90f)
            "triple" -> listOf(base, base + 90f, base + 45f)
            else -> listOf(base)
        }
        val cx = (box.left + box.right) / 2
        val cy = (box.top + box.bottom) / 2
        val reach = sqrt(box.width * box.width + box.height * box.height) / 2 + dist
        val b = PathBuilder()
        var count = 0
        for (a in angles) {
            val r = Math.toRadians(a.toDouble())
            val dx = cos(r).toFloat()
            val dy = -sin(r).toFloat()
            val nx = -dy
            val ny = dx
            var k = -reach
            while (k <= reach && count < 4000) {
                val px = cx + nx * k
                val py = cy + ny * k
                b.moveTo(px - dx * reach, py - dy * reach).lineTo(px + dx * reach, py + dy * reach)
                k += dist
                count++
            }
        }
        out.add(Group(listOf(ShapeOp(b.build(), null, Stroke(0.5f, color))), clip = path))
    }

    /** Döşeme resmi: gerilmiş, tek (başvuru noktasına göre) ya da döşenmiş. */
    private fun bitmap(path: PathData, box: Box, mode: FillMode, out: MutableList<Op>) {
        val node = st.drawing("draw:fill-image", g["draw:fill-image-name"])
        val ref = node?.let { n -> n["xlink:href"]?.let(image) ?: n.child("office:binary-data")?.text?.let { Base64.decode(it) }?.let { ImageRef(it) } }
        if (ref == null) { out.add(ShapeOp(path, SolidFill(shade(alpha(fillColor, opacity), mode)))); return }
        val a = averageAlpha()
        val repeat = g["style:repeat"] ?: "repeat"
        if (repeat == "stretch") { out.add(ShapeOp(path, ImageFill(ref, box, false, a))); return }
        val nat = OdfUnits.imageSize(ref)
        val natW = nat?.first ?: box.width
        val natH = nat?.second ?: box.height
        fun size(v: String?, whole: Float, nat: Float): Float {
            OdfUnits.percent(v)?.let { return if (it > 0f) whole * it else nat }
            val l = OdfUnits.length(v)
            return if (l != null && l > 0f) l else nat
        }
        val tw = size(g["draw:fill-image-width"], box.width, natW).coerceAtLeast(1f)
        val th = size(g["draw:fill-image-height"], box.height, natH).coerceAtLeast(1f)
        val point = g["draw:fill-image-ref-point"] ?: if (repeat == "repeat") "top-left" else "center"
        val fx = when { point.endsWith("left") -> 0f; point.endsWith("right") -> 1f; else -> 0.5f }
        val fy = when { point.startsWith("top") -> 0f; point.startsWith("bottom") -> 1f; else -> 0.5f }
        var x = box.left + (box.width - tw) * fx
        var y = box.top + (box.height - th) * fy
        if (repeat == "repeat") {
            x += tw * (OdfUnits.percent(g["draw:fill-image-ref-point-x"]) ?: 0f)
            y += th * (OdfUnits.percent(g["draw:fill-image-ref-point-y"]) ?: 0f)
            out.add(ShapeOp(path, ImageFill(ref, Box(x, y, x + tw, y + th), true, a)))
        } else {
            out.add(Group(listOf(ImageOp(ref, Box(x, y, x + tw, y + th), alpha = a)), clip = path))
        }
    }

    /** Açık yolun çizgisi ve ok uçları; ok uçlarında çizgi uca taşmasın diye kısaltılır. */
    fun line(path: PathData, out: MutableList<Op>) {
        val s = stroke ?: return
        val closed = path.verbs.any { it == PathData.CLOSE }
        val start = if (closed) null else marker("start")
        val end = if (closed) null else marker("end")
        if (start == null && end == null) { out.add(ShapeOp(path, null, s)); return }
        val c = path.coords
        if (c.size < 4) { out.add(ShapeOp(path, null, s)); return }
        val x0 = c[0]; val y0 = c[1]
        var k = 2
        while (k + 1 < c.size && c[k] == x0 && c[k + 1] == y0) k += 2
        val x1 = c.getOrElse(k) { x0 }; val y1 = c.getOrElse(k + 1) { y0 }
        val xe = c[c.size - 2]; val ye = c[c.size - 1]
        var j = c.size - 4
        while (j >= 0 && c[j] == xe && c[j + 1] == ye) j -= 2
        val xp = c.getOrElse(j) { xe }; val yp = c.getOrElse(j + 1) { ye }
        val coords = c.copyOf()
        val ops = ArrayList<Op>()
        if (start != null) {
            val cut = start.cut
            val len = hypot(x1 - x0, y1 - y0)
            if (len > 0f) {
                val t = min(cut, len * 0.9f) / len
                coords[0] = x0 + (x1 - x0) * t; coords[1] = y0 + (y1 - y0) * t
            }
            start.draw(x0, y0, x0 - x1, y0 - y1, ops)
        }
        if (end != null) {
            val cut = end.cut
            val len = hypot(xe - xp, ye - yp)
            if (len > 0f) {
                val t = min(cut, len * 0.9f) / len
                coords[coords.size - 2] = xe - (xe - xp) * t; coords[coords.size - 1] = ye - (ye - yp) * t
            }
            end.draw(xe, ye, xe - xp, ye - yp, ops)
        }
        out.add(ShapeOp(PathData(path.verbs, coords, path.evenOdd), null, s))
        out.addAll(ops)
    }

    private inner class Marker(val shape: PathData, val vb: FloatArray, val width: Float, val center: Boolean) {
        private val scale = width / max(vb[2], 1e-3f)
        val height = vb[3] * scale
        val cut: Float get() = if (center) 0f else height * 0.5f

        fun draw(x: Float, y: Float, ux: Float, uy: Float, out: MutableList<Op>) {
            if (ux == 0f && uy == 0f) return
            val phi = Math.toDegrees(atan2(ux.toDouble(), (-uy).toDouble())).toFloat()
            val ref = if (center) vb[1] + vb[3] / 2 else vb[1]
            val m = Affine.translate(x, y).concat(Affine.rotate(phi)).concat(Affine.scale(scale)).concat(Affine.translate(-(vb[0] + vb[2] / 2), -ref))
            out.add(ShapeOp(shape.transform(m), SolidFill(strokeColor)))
        }
    }

    private fun marker(side: String): Marker? {
        val node = st.drawing("draw:marker", g["draw:marker-$side"]) ?: return null
        val vb = numbers(node["svg:viewBox"]).takeIf { it.size == 4 && it[2] > 0f && it[3] > 0f } ?: return null
        val d = node["svg:d"] ?: return null
        val shape = try { Svg.path(d) } catch (e: RuntimeException) { return null }
        val w = OdfUnits.length(g["draw:marker-$side-width"]) ?: 5.67f
        val lineW = stroke?.width ?: HAIRLINE
        return Marker(shape, vb, max(w, lineW), g["draw:marker-$side-center"] == "true")
    }

    private fun hypot(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    companion object {
        const val HAIRLINE = 0.75f

        /** draw:stroke-dash → kesik dizisi; yüzdeler çizgi kalınlığına göredir. */
        fun dash(n: XmlNode, width: Float): FloatArray? {
            fun len(v: String?): Float {
                if (v == null) return width
                OdfUnits.percent(v)?.let { return max(it * width, 0.1f) }
                val l = OdfUnits.length(v) ?: return width
                return if (l <= 0f) width else l
            }
            val dots1 = n["draw:dots1"]?.toIntOrNull() ?: 0
            val dots2 = n["draw:dots2"]?.toIntOrNull() ?: 0
            val l1 = len(n["draw:dots1-length"])
            val l2 = len(n["draw:dots2-length"])
            val gap = len(n["draw:distance"])
            val out = ArrayList<Float>()
            repeat(dots1.coerceIn(0, 20)) { out.add(l1); out.add(gap) }
            repeat(dots2.coerceIn(0, 20)) { out.add(l2); out.add(gap) }
            return if (out.isEmpty()) null else out.toFloatArray()
        }

        fun numbers(v: String?): FloatArray =
            v?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.parseFloatOrNull() }?.toFloatArray() ?: FloatArray(0)
    }
}

/** ODF açıları: birimsiz değer derecenin onda biri; "deg", "rad", "grad" birimleri. Saat yönünün tersine. */
internal object OdfAngles {
    fun degrees(v: String?): Float {
        val s = v?.trim() ?: return 0f
        return when {
            s.endsWith("deg") -> s.removeSuffix("deg").parseFloatOrNull() ?: 0f
            s.endsWith("grad") -> (s.removeSuffix("grad").parseFloatOrNull() ?: 0f) * 0.9f
            s.endsWith("rad") -> Math.toDegrees((s.removeSuffix("rad").parseDoubleOrNull() ?: 0.0)).toFloat()
            else -> (s.parseFloatOrNull() ?: 0f) / 10f
        }
    }
}

/**
 * Geçiş (draw:gradient) ya da saydamlık geçişi (draw:opacity; renkler gri düzeyinde opaklıktır): biçim, renk
 * durakları (0 başlangıç, 1 bitiş), açı (derece, saat yönünün tersine), kenar payı ve merkez.
 */
internal class Gradient(
    val style: String,
    val colors: IntArray,
    val stops: FloatArray,
    val angle: Float,
    val border: Float,
    val cx: Float,
    val cy: Float,
) {

    /** Başka bir geçişin [at] durağındaki opaklık: aynı biçim ve açıdaysa o konumdaki değer, değilse ortalama. */
    fun alphaAt(other: Gradient, at: Float): Float {
        val same = other.style == style && abs(other.angle - angle) < 0.5f
        if (!same) return colors.map { Argb.red(it) / 255f }.average().toFloat()
        val t = at.coerceIn(0f, 1f)
        var k = 0
        while (k < stops.size - 1 && stops[k + 1] < t) k++
        if (k >= stops.size - 1) return Argb.red(colors.last()) / 255f
        val span = stops[k + 1] - stops[k]
        val f = if (span <= 0f) 0f else (t - stops[k]) / span
        return (Argb.red(colors[k]) * (1 - f) + Argb.red(colors[k + 1]) * f) / 255f
    }

    /** [path] içine [box]'a göre geçiş; [cs] bu geçişin duraklarına karşılık gelen renkler. */
    fun render(path: PathData, box: Box, cs: IntArray, out: MutableList<Op>) {
        val w = max(box.width, 1e-3f)
        val h = max(box.height, 1e-3f)
        val b = border.coerceIn(0f, 0.99f)
        when (style) {
            "axial" -> {
                val r = Math.toRadians(angle.toDouble())
                val dx = sin(r).toFloat(); val dy = cos(r).toFloat()
                val half = (abs(w * dx) + abs(h * dy)) / 2
                val mx = box.left + w / 2; val my = box.top + h / 2
                val pos = ArrayList<Pair<Float, Int>>()
                for (k in cs.indices) {
                    val off = 0.5f * stops[k] * (1 - b)
                    pos.add((0.5f - off) to cs[k]); pos.add((0.5f + off) to cs[k])
                }
                pos.add(0f to cs.last()); pos.add(1f to cs.last())
                val sorted = normalized(pos)
                out.add(ShapeOp(path, LinearGradient(mx - dx * half, my - dy * half, mx + dx * half, my + dy * half, IntArray(sorted.size) { sorted[it].second }, FloatArray(sorted.size) { sorted[it].first })))
            }
            "radial", "ellipsoid" -> {
                val cxp = box.left + w * cx; val cyp = box.top + h * cy
                val diag = sqrt(w * w + h * h) / 2
                val rx = if (style == "radial") diag else w * 0.7071f
                val ry = if (style == "radial") diag else h * 0.7071f
                val pos = cs.indices.map { k -> (1 - b) * (1 - stops[k]) to cs[k] }.toMutableList()
                pos.add(1f to cs.first())
                val sorted = normalized(pos)
                out.add(ShapeOp(path, RadialGradient(cxp, cyp, rx, ry, IntArray(sorted.size) { sorted[it].second }, FloatArray(sorted.size) { sorted[it].first })))
            }
            "square", "rectangular" -> {
                val cxp = box.left + w * cx; val cyp = box.top + h * cy
                val rotated = abs(angle % 90f) > 0.01f
                val k = if (rotated) 1.4142f else 1f
                val hx = (if (style == "square") max(w, h) / 2 else w / 2) * k
                val hy = (if (style == "square") max(w, h) / 2 else h / 2) * k
                val steps = 48
                val ops = ArrayList<Op>()
                val rot = Affine.rotate(-angle, cxp, cyp)
                for (i in 0 until steps) {
                    val t = i / steps.toFloat()
                    val p = if (t < b) 0f else (t - b) / (1 - b)
                    val c = colorAt(cs, p)
                    val f = 1 - t
                    ops.add(ShapeOp(PathData.rect(cxp - hx * f, cyp - hy * f, 2 * hx * f, 2 * hy * f).transform(rot), SolidFill(c)))
                }
                out.add(Group(ops, clip = path))
            }
            else -> {
                val r = Math.toRadians(angle.toDouble())
                val dx = sin(r).toFloat(); val dy = cos(r).toFloat()
                val half = (abs(w * dx) + abs(h * dy)) / 2
                val mx = box.left + w / 2; val my = box.top + h / 2
                val pos = ArrayList<Pair<Float, Int>>()
                pos.add(0f to cs.first())
                for (k in cs.indices) pos.add((b + stops[k] * (1 - b)) to cs[k])
                pos.add(1f to cs.last())
                val sorted = normalized(pos)
                out.add(ShapeOp(path, LinearGradient(mx - dx * half, my - dy * half, mx + dx * half, my + dy * half, IntArray(sorted.size) { sorted[it].second }, FloatArray(sorted.size) { sorted[it].first })))
            }
        }
    }

    /** Durakları sıralar; aynı yerdeki aynı renkler teke iner, farklı renkler çok az aralanır. */
    private fun normalized(pos: List<Pair<Float, Int>>): List<Pair<Float, Int>> {
        val sorted = pos.map { it.first.coerceIn(0f, 1f) to it.second }.sortedBy { it.first }
        val out = ArrayList<Pair<Float, Int>>()
        for (p in sorted) {
            val last = out.lastOrNull()
            when {
                last == null -> out.add(p)
                p.first > last.first -> out.add(p)
                p.second == last.second -> Unit
                else -> out.add(minOf(1f, last.first + 1e-4f) to p.second)
            }
        }
        for (i in out.size - 2 downTo 0) if (out[i].first >= out[i + 1].first) out[i] = (out[i + 1].first - 1e-4f) to out[i].second
        return out
    }

    private fun colorAt(cs: IntArray, t: Float): Int {
        var k = 0
        while (k < stops.size - 1 && stops[k + 1] < t) k++
        if (k >= cs.size - 1) return cs.last()
        val span = stops[k + 1] - stops[k]
        val f = if (span <= 0f) 0f else ((t - stops[k]) / span).coerceIn(0f, 1f)
        return mix(cs[k], cs[k + 1], f)
    }

    companion object {
        fun of(n: XmlNode): Gradient {
            val stopNodes = n.kids.filter { it.localName == "gradient-stop" }
            val colors: IntArray
            val stops: FloatArray
            if (stopNodes.size >= 2) {
                val list = stopNodes.mapNotNull { s ->
                    val c = OdfUnits.color(s["loext:color-value"] ?: s["svg:stop-color"]) ?: return@mapNotNull null
                    val off = OdfUnits.percent(s["svg:offset"]) ?: s["svg:offset"]?.parseFloatOrNull() ?: 0f
                    off.coerceIn(0f, 1f) to c
                }.sortedBy { it.first }
                colors = IntArray(list.size) { list[it].second }
                stops = FloatArray(list.size) { list[it].first }
            } else {
                val start = intensity(OdfUnits.color(n["draw:start-color"]) ?: Argb.BLACK, n["draw:start-intensity"])
                val end = intensity(OdfUnits.color(n["draw:end-color"]) ?: Argb.WHITE, n["draw:end-intensity"])
                colors = intArrayOf(start, end)
                stops = floatArrayOf(0f, 1f)
            }
            return Gradient(
                n["draw:style"] ?: "linear", colors, stops, OdfAngles.degrees(n["draw:angle"]),
                OdfUnits.percent(n["draw:border"]) ?: 0f, OdfUnits.percent(n["draw:cx"]) ?: 0.5f, OdfUnits.percent(n["draw:cy"]) ?: 0.5f,
            )
        }

        /** draw:opacity: başlangıç ve bitiş opaklığı gri düzeyi olarak. */
        fun opacity(n: XmlNode): Gradient {
            fun gray(v: String?, def: Float): Int {
                val a = ((OdfUnits.percent(v) ?: def).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                return Argb.rgb(a, a, a)
            }
            return Gradient(
                n["draw:style"] ?: "linear", intArrayOf(gray(n["draw:start"], 0f), gray(n["draw:end"], 1f)), floatArrayOf(0f, 1f),
                OdfAngles.degrees(n["draw:angle"]), OdfUnits.percent(n["draw:border"]) ?: 0f,
                OdfUnits.percent(n["draw:cx"]) ?: 0.5f, OdfUnits.percent(n["draw:cy"]) ?: 0.5f,
            )
        }

        private fun intensity(c: Int, v: String?): Int {
            val k = OdfUnits.percent(v) ?: return c
            if (k >= 1f) return c
            return Argb.of(Argb.alpha(c), (Argb.red(c) * k).toInt(), (Argb.green(c) * k).toInt(), (Argb.blue(c) * k).toInt())
        }

        fun mix(a: Int, b: Int, f: Float): Int = Argb.of(
            (Argb.alpha(a) + (Argb.alpha(b) - Argb.alpha(a)) * f + 0.5f).toInt(),
            (Argb.red(a) + (Argb.red(b) - Argb.red(a)) * f + 0.5f).toInt(),
            (Argb.green(a) + (Argb.green(b) - Argb.green(a)) * f + 0.5f).toInt(),
            (Argb.blue(a) + (Argb.blue(b) - Argb.blue(a)) * f + 0.5f).toInt(),
        )
    }
}
