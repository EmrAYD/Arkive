package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.CssColor
import com.eayd.arkive.doc.page.Fill
import com.eayd.arkive.doc.page.Group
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
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.page.VectorImage
import com.eayd.arkive.doc.xml.Base64
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import java.util.zip.GZIPInputStream
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * SVG çizimini çizim listesine çevirir: şekiller, yollar, gruplar, dönüşümler, geçişli dolgular, kırpma, use/symbol,
 * işaretçiler (ok uçları), metin, gömülü resimler ve basit CSS. Filtreler ve maskeler uygulanmaz.
 */
object Svg {
    /** Çıktı nokta (pt) cinsindendir; SVG pikseli 0,75 noktadır. */
    fun decode(bytes: ByteArray): VectorImage? {
        val data = if (bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
        } else bytes
        val root = Xml.parse(data, keepWhitespace = true)
        if (root.localName != "svg") return null
        return SvgReader(root).read()
    }

    /** SVG yol verisi ("M10 10 L20 20 ..."). */
    fun path(d: String): PathData = SvgReader.parsePath(d)
}

private sealed class SvgPaint {
    object None : SvgPaint()
    class Color(val argb: Int) : SvgPaint()
    class Ref(val id: String, val fallback: SvgPaint?) : SvgPaint()
    object Current : SvgPaint()
}

private data class SvgStyle(
    val fill: SvgPaint = SvgPaint.Color(Argb.BLACK),
    val fillOpacity: Float = 1f,
    val evenOdd: Boolean = false,
    val stroke: SvgPaint = SvgPaint.None,
    val strokeOpacity: Float = 1f,
    val strokeWidth: Float = 1f,
    val dash: FloatArray? = null,
    val cap: LineCap = LineCap.Butt,
    val join: LineJoin = LineJoin.Miter,
    val miter: Float = 4f,
    val color: Int = Argb.BLACK,
    val fontFamily: String? = null,
    val fontSize: Float = 16f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val anchor: String = "start",
    val visible: Boolean = true,
    val markerStart: String? = null,
    val markerMid: String? = null,
    val markerEnd: String? = null,
)

private class CssRule(val selector: String, val specificity: Int, val order: Int, val decls: Map<String, String>)

private class SvgReader(private val root: XmlNode) {
    private val ids = HashMap<String, XmlNode>()
    private val rules = ArrayList<CssRule>()
    private var viewportW = 300f
    private var viewportH = 150f
    private var depth = 0

    init {
        index(root)
    }

    private fun index(n: XmlNode) {
        n["id"]?.let { ids.putIfAbsent(it, n) }
        if (n.localName == "style") parseCss(n.deepText())
        for (k in n.kids) index(k)
    }

    fun read(): VectorImage {
        val vb = parseNumbers(root["viewBox"])
        val wAttr = root["width"]
        val hAttr = root["height"]
        var w = length(wAttr, 16f, 0f)
        var h = length(hAttr, 16f, 0f)
        if (wAttr?.trim()?.endsWith("%") == true) w = 0f
        if (hAttr?.trim()?.endsWith("%") == true) h = 0f
        if (vb.size == 4 && vb[2] > 0 && vb[3] > 0) {
            if (w <= 0f && h <= 0f) { w = vb[2]; h = vb[3] }
            else if (w <= 0f) w = h * vb[2] / vb[3]
            else if (h <= 0f) h = w * vb[3] / vb[2]
        }
        if (w <= 0f) w = 300f
        if (h <= 0f) h = 150f
        viewportW = if (vb.size == 4) vb[2] else w
        viewportH = if (vb.size == 4) vb[3] else h
        val inner = ArrayList<Op>()
        val style = styleOf(root, SvgStyle())
        children(root, style, inner)
        var transform = Affine.IDENTITY
        if (vb.size == 4 && vb[2] > 0 && vb[3] > 0) {
            transform = viewBoxTransform(vb, Box(0f, 0f, w, h), root["preserveAspectRatio"])
        } else if (wAttr == null && hAttr == null && inner.isNotEmpty()) {
            val b = inner.map { it.bounds }.reduce { a, c -> a.union(c) }
            if (b.width > 0f && b.height > 0f) {
                w = b.width
                h = b.height
                transform = Affine.translate(-b.left, -b.top)
            }
        }
        val pt = Affine.scale(0.75f).concat(transform)
        return VectorImage(w * 0.75f, h * 0.75f, Group(listOf(Group(inner, pt, clip = null)), clip = PathData.rect(0f, 0f, w * 0.75f, h * 0.75f)))
    }

    private fun children(n: XmlNode, style: SvgStyle, out: MutableList<Op>) {
        for (k in n.kids) element(k, style, out)
    }

    private fun element(n: XmlNode, parent: SvgStyle, out: MutableList<Op>) {
        if (depth > 64) return
        val tag = n.localName
        if (tag in SKIPPED) return
        val decls = declarations(n)
        if (decls["display"]?.trim() == "none") return
        val style = styleOf(n, parent, decls)
        val transform = n["transform"]?.let { parseTransform(it) }
        val opacity = decls["opacity"]?.let { parseOpacity(it) } ?: 1f
        val ops = ArrayList<Op>()
        depth++
        try {
            when (tag) {
                "g", "a" -> children(n, style, ops)
                "switch" -> n.kids.firstOrNull { it.localName !in SKIPPED }?.let { element(it, style, ops) }
                "svg" -> nestedSvg(n, style, ops)
                "use" -> use(n, style, ops)
                "path", "rect", "circle", "ellipse", "line", "polyline", "polygon" -> shape(n, tag, style, ops)
                "text" -> text(n, style, ops)
                "image" -> image(n, ops)
            }
        } finally {
            depth--
        }
        if (ops.isEmpty()) return
        val clip = decls["clip-path"]?.let { urlId(it) }?.let { ids[it] }?.let { clipPath(it, Group(ops).bounds) }
        if (transform == null && clip == null && opacity >= 1f) out.addAll(ops)
        else out.add(Group(ops, transform, clip, opacity.coerceIn(0f, 1f)))
    }

    private fun nestedSvg(n: XmlNode, style: SvgStyle, out: MutableList<Op>) {
        val x = length(n["x"], style.fontSize, viewportW)
        val y = length(n["y"], style.fontSize, viewportH)
        val w = n["width"]?.let { length(it, style.fontSize, viewportW) } ?: viewportW
        val h = n["height"]?.let { length(it, style.fontSize, viewportH) } ?: viewportH
        val vb = parseNumbers(n["viewBox"])
        val inner = ArrayList<Op>()
        children(n, style, inner)
        val t = if (vb.size == 4 && vb[2] > 0 && vb[3] > 0) viewBoxTransform(vb, Box.of(x, y, w, h), n["preserveAspectRatio"])
        else Affine.translate(x, y)
        out.add(Group(listOf(Group(inner, t)), clip = PathData.rect(x, y, w, h)))
    }

    private fun use(n: XmlNode, style: SvgStyle, out: MutableList<Op>) {
        val id = href(n) ?: return
        val target = ids[id] ?: return
        if (target === n) return
        val x = length(n["x"], style.fontSize, viewportW)
        val y = length(n["y"], style.fontSize, viewportH)
        val inner = ArrayList<Op>()
        if (target.localName == "symbol") {
            val vb = parseNumbers(target["viewBox"])
            val w = n["width"]?.let { length(it, style.fontSize, viewportW) } ?: target["width"]?.let { length(it, style.fontSize, viewportW) }
            val h = n["height"]?.let { length(it, style.fontSize, viewportH) } ?: target["height"]?.let { length(it, style.fontSize, viewportH) }
            val symStyle = styleOf(target, style)
            children(target, symStyle, inner)
            val t = if (vb.size == 4 && w != null && h != null) viewBoxTransform(vb, Box.of(0f, 0f, w, h), target["preserveAspectRatio"])
            else Affine.IDENTITY
            out.add(Group(listOf(Group(inner, t)), Affine.translate(x, y)))
            return
        }
        element(target, style, inner)
        if (inner.isNotEmpty()) out.add(Group(inner, Affine.translate(x, y)))
    }

    private fun shape(n: XmlNode, tag: String, style: SvgStyle, out: MutableList<Op>) {
        val fs = style.fontSize
        val path: PathData = when (tag) {
            "path" -> parsePath(n["d"] ?: return)
            "rect" -> {
                val x = length(n["x"], fs, viewportW)
                val y = length(n["y"], fs, viewportH)
                val w = length(n["width"], fs, viewportW)
                val h = length(n["height"], fs, viewportH)
                if (w <= 0f || h <= 0f) return
                var rx = n["rx"]?.let { length(it, fs, viewportW) }
                var ry = n["ry"]?.let { length(it, fs, viewportH) }
                if (rx == null) rx = ry
                if (ry == null) ry = rx
                if (rx != null && ry != null && rx > 0f && ry > 0f) PathBuilder().roundRect(x, y, x + w, y + h, min(rx, w / 2), min(ry, h / 2)).build()
                else PathData.rect(x, y, w, h)
            }
            "circle" -> {
                val r = length(n["r"], fs, diag())
                if (r <= 0f) return
                val cx = length(n["cx"], fs, viewportW)
                val cy = length(n["cy"], fs, viewportH)
                PathData.ellipse(Box(cx - r, cy - r, cx + r, cy + r))
            }
            "ellipse" -> {
                val rx = length(n["rx"], fs, viewportW)
                val ry = length(n["ry"], fs, viewportH)
                if (rx <= 0f || ry <= 0f) return
                val cx = length(n["cx"], fs, viewportW)
                val cy = length(n["cy"], fs, viewportH)
                PathData.ellipse(Box(cx - rx, cy - ry, cx + rx, cy + ry))
            }
            "line" -> PathData.line(
                length(n["x1"], fs, viewportW), length(n["y1"], fs, viewportH),
                length(n["x2"], fs, viewportW), length(n["y2"], fs, viewportH),
            )
            else -> {
                val pts = parseNumbers(n["points"])
                if (pts.size < 4) return
                val b = PathBuilder().moveTo(pts[0], pts[1])
                var i = 2
                while (i + 1 < pts.size) { b.lineTo(pts[i], pts[i + 1]); i += 2 }
                if (tag == "polygon") b.close()
                b.build()
            }
        }
        if (path.isEmpty) return
        val closedShape = tag != "line" && tag != "polyline"
        val p = path.withEvenOdd(style.evenOdd)
        val fill = if (closedShape || tag == "polyline") paint(style.fill, style.fillOpacity, style, p.bounds) else null
        val stroke = strokeOf(style, p.bounds)
        if (fill != null || stroke != null) out.add(ShapeOp(p, fill, stroke))
        if (style.markerStart != null || style.markerEnd != null || style.markerMid != null) markers(p, style, out)
    }

    private fun diag(): Float = sqrt((viewportW * viewportW + viewportH * viewportH) / 2f)

    private fun strokeOf(style: SvgStyle, bounds: Box): Stroke? {
        if (style.strokeWidth <= 0f) return null
        val color = when (val s = style.stroke) {
            is SvgPaint.Color -> s.argb
            SvgPaint.Current -> style.color
            is SvgPaint.Ref -> gradientColor(s) ?: return null
            SvgPaint.None -> return null
        }
        val c = Argb.withAlpha(color, style.strokeOpacity)
        if (Argb.alpha(c) == 0) return null
        return Stroke(style.strokeWidth, c, style.dash, style.cap, style.join, style.miter)
    }

    /** Geçişli çizgi desteklenmediği için geçişin ortalama rengi. */
    private fun gradientColor(ref: SvgPaint.Ref): Int? {
        val g = ids[ref.id] ?: return (ref.fallback as? SvgPaint.Color)?.argb
        val stops = stops(g)
        if (stops.isEmpty()) return null
        return stops[stops.size / 2].second
    }

    private fun paint(p: SvgPaint, opacity: Float, style: SvgStyle, bounds: Box): Fill? = when (p) {
        SvgPaint.None -> null
        SvgPaint.Current -> SolidFill(Argb.withAlpha(style.color, opacity))
        is SvgPaint.Color -> SolidFill(Argb.withAlpha(p.argb, opacity)).takeIf { Argb.alpha(it.color) > 0 }
        is SvgPaint.Ref -> gradient(p, opacity, bounds)
    }

    private fun gradient(ref: SvgPaint.Ref, opacity: Float, bounds: Box): Fill? {
        val g = ids[ref.id] ?: return (ref.fallback as? SvgPaint.Color)?.let { SolidFill(Argb.withAlpha(it.argb, opacity)) }
        val stops = stops(g)
        if (stops.isEmpty()) return null
        if (stops.size == 1) return SolidFill(Argb.withAlpha(stops[0].second, opacity))
        val colors = IntArray(stops.size) { Argb.withAlpha(stops[it].second, opacity) }
        val offsets = FloatArray(stops.size) { stops[it].first }
        val userSpace = inheritedAttr(g, "gradientUnits") == "userSpaceOnUse"
        val gt = inheritedAttr(g, "gradientTransform")?.let { parseTransform(it) } ?: Affine.IDENTITY
        val unit = if (userSpace) gt else Affine.fit(Box(0f, 0f, 1f, 1f), bounds).concat(gt)
        fun num(key: String, default: Float, base: Float): Float {
            val v = inheritedAttr(g, key) ?: return default
            val t = v.trim()
            return if (t.endsWith("%")) (t.dropLast(1).parseFloatOrNull() ?: 0f) / 100f * (if (userSpace) base else 1f)
            else t.parseFloatOrNull() ?: length(t, 16f, base)
        }
        return when (g.localName) {
            "linearGradient" -> {
                val x1 = num("x1", 0f, viewportW)
                val y1 = num("y1", 0f, viewportH)
                val x2 = num("x2", if (userSpace) viewportW else 1f, viewportW)
                val y2 = num("y2", 0f, viewportH)
                LinearGradient(unit.mapX(x1, y1), unit.mapY(x1, y1), unit.mapX(x2, y2), unit.mapY(x2, y2), colors, offsets)
            }
            "radialGradient" -> {
                val half = if (userSpace) 0.5f * viewportW else 0.5f
                val cx = num("cx", if (userSpace) viewportW / 2 else 0.5f, viewportW)
                val cy = num("cy", if (userSpace) viewportH / 2 else 0.5f, viewportH)
                val r = num("r", half, diag())
                val sx = sqrt(unit.a * unit.a + unit.b * unit.b)
                val sy = sqrt(unit.c * unit.c + unit.d * unit.d)
                RadialGradient(unit.mapX(cx, cy), unit.mapY(cx, cy), r * sx, r * sy, colors, offsets)
            }
            "pattern" -> firstPatternColor(g)?.let { SolidFill(Argb.withAlpha(it, opacity)) }
            else -> null
        }
    }

    private fun firstPatternColor(g: XmlNode): Int? {
        for (k in g.kids) {
            val s = styleOf(k, SvgStyle())
            (s.fill as? SvgPaint.Color)?.let { return it.argb }
        }
        return null
    }

    private fun inheritedAttr(g: XmlNode, key: String, guard: Int = 0): String? {
        g[key]?.let { return it }
        if (guard > 8) return null
        val parent = href(g)?.let { ids[it] } ?: return null
        return inheritedAttr(parent, key, guard + 1)
    }

    private fun stops(g: XmlNode, guard: Int = 0): List<Pair<Float, Int>> {
        val own = g.kids.filter { it.localName == "stop" }
        if (own.isEmpty()) {
            if (guard > 8) return emptyList()
            return href(g)?.let { ids[it] }?.let { stops(it, guard + 1) } ?: emptyList()
        }
        var last = 0f
        return own.map { s ->
            val d = declarations(s)
            val off = s["offset"]?.trim()?.let { if (it.endsWith("%")) (it.dropLast(1).parseFloatOrNull() ?: 0f) / 100f else it.parseFloatOrNull() }
                ?: 0f
            last = max(last, off.coerceIn(0f, 1f))
            val color = CssColor.parse(d["stop-color"] ?: "black") ?: Argb.BLACK
            val op = d["stop-opacity"]?.let { parseOpacity(it) } ?: 1f
            last to Argb.withAlpha(color, op)
        }
    }

    private fun clipPath(cp: XmlNode, bounds: Box): PathData? {
        if (cp.localName != "clipPath") return null
        val b = PathBuilder()
        val bbox = cp["clipPathUnits"] == "objectBoundingBox"
        for (k in cp.kids) {
            val ops = ArrayList<Op>()
            element(k, SvgStyle(fill = SvgPaint.Color(Argb.BLACK)), ops)
            collectPaths(ops, Affine.IDENTITY, b)
        }
        if (b.isEmpty) return PathData.rect(0f, 0f, 0f, 0f)
        var path = b.build()
        cp["transform"]?.let { path = path.transform(parseTransform(it)) }
        if (bbox) path = path.transform(Affine.fit(Box(0f, 0f, 1f, 1f), bounds))
        return path
    }

    private fun collectPaths(ops: List<Op>, m: Affine, b: PathBuilder) {
        for (op in ops) when (op) {
            is ShapeOp -> b.append(op.path.transform(m))
            is Group -> collectPaths(op.children, op.transform?.let { m.concat(it) } ?: m, b)
            is TextOp -> b.append(PathData.rect(op.bounds).transform(m))
            is ImageOp -> b.append(PathData.rect(op.rect).transform(m))
        }
    }

    private fun markers(path: PathData, style: SvgStyle, out: MutableList<Op>) {
        var sx = 0f
        var sy = 0f
        var firstX = Float.NaN
        var firstY = 0f
        var firstAngle = Float.NaN
        var lastX = 0f
        var lastY = 0f
        var lastAngle = 0f
        fun angle(fx: Float, fy: Float, tx: Float, ty: Float): Float =
            Math.toDegrees(atan2((ty - fy).toDouble(), (tx - fx).toDouble())).toFloat()
        fun seg(t1x: Float, t1y: Float, t2x: Float, t2y: Float, x: Float, y: Float) {
            val (ax, ay) = when {
                t1x != sx || t1y != sy -> t1x to t1y
                t2x != sx || t2y != sy -> t2x to t2y
                else -> x to y
            }
            if (firstAngle.isNaN() && (ax != sx || ay != sy)) firstAngle = angle(sx, sy, ax, ay)
            val (bx, by) = when {
                t2x != x || t2y != y -> t2x to t2y
                t1x != x || t1y != y -> t1x to t1y
                else -> sx to sy
            }
            if (bx != x || by != y) lastAngle = angle(bx, by, x, y)
            lastX = x; lastY = y
            sx = x; sy = y
        }
        path.forEach(
            move = { x, y -> if (firstX.isNaN()) { firstX = x; firstY = y }; sx = x; sy = y },
            line = { x, y -> seg(x, y, sx, sy, x, y) },
            quad = { cx, cy, x, y -> seg(cx, cy, cx, cy, x, y) },
            cubic = { c1x, c1y, c2x, c2y, x, y -> seg(c1x, c1y, c2x, c2y, x, y) },
            close = { },
        )
        if (firstX.isNaN()) return
        if (firstAngle.isNaN()) firstAngle = 0f
        style.markerStart?.let { placeMarker(it, firstX, firstY, firstAngle, style, out, start = true) }
        style.markerEnd?.let { placeMarker(it, lastX, lastY, lastAngle, style, out, start = false) }
    }

    private fun placeMarker(id: String, x: Float, y: Float, angle: Float, style: SvgStyle, out: MutableList<Op>, start: Boolean) {
        val m = ids[id] ?: return
        if (m.localName != "marker") return
        val orient = m["orient"]?.trim() ?: "0"
        val rot = when (orient) {
            "auto" -> angle
            "auto-start-reverse" -> if (start) angle + 180f else angle
            else -> orient.removeSuffix("deg").parseFloatOrNull() ?: 0f
        }
        val units = if (m["markerUnits"] == "userSpaceOnUse") 1f else style.strokeWidth
        val mw = m["markerWidth"]?.parseFloatOrNull() ?: 3f
        val mh = m["markerHeight"]?.parseFloatOrNull() ?: 3f
        val vb = parseNumbers(m["viewBox"])
        val refX = m["refX"]?.parseFloatOrNull() ?: 0f
        val refY = m["refY"]?.parseFloatOrNull() ?: 0f
        val inner = ArrayList<Op>()
        children(m, styleOf(m, SvgStyle()), inner)
        if (inner.isEmpty()) return
        var t = Affine.translate(x, y).concat(Affine.rotate(rot)).concat(Affine.scale(units))
        t = if (vb.size == 4 && vb[2] > 0 && vb[3] > 0) {
            val fit = viewBoxTransform(vb, Box(0f, 0f, mw, mh), m["preserveAspectRatio"])
            val rx = fit.mapX(refX, refY)
            val ry = fit.mapY(refX, refY)
            t.concat(Affine.translate(-rx, -ry)).concat(fit)
        } else t.concat(Affine.translate(-refX, -refY))
        out.add(Group(inner, t))
    }

    private fun text(n: XmlNode, style: SvgStyle, out: MutableList<Op>) {
        val chunks = ArrayList<MutableList<TextOp>>()
        var cur = ArrayList<TextOp>()
        chunks.add(cur)
        val pos = floatArrayOf(0f, 0f)
        fun walk(node: XmlNode, st: SvgStyle, first: Boolean) {
            val xs = parseNumbers(node["x"])
            val ys = parseNumbers(node["y"])
            if (xs.isNotEmpty() || ys.isNotEmpty()) {
                if (!first || cur.isNotEmpty()) { cur = ArrayList(); chunks.add(cur) }
                if (xs.isNotEmpty()) pos[0] = xs[0]
                if (ys.isNotEmpty()) pos[1] = ys[0]
            }
            parseNumbers(node["dx"]).firstOrNull()?.let { pos[0] += it }
            parseNumbers(node["dy"]).firstOrNull()?.let { pos[1] += it }
            for (item in node.content) {
                if (item is String) {
                    val s = item.replace(RX_SVG_1, " ")
                    if (s.isEmpty()) continue
                    if (!st.visible) continue
                    val face = FontBook.current.resolve(st.fontFamily ?: "sans-serif", st.bold, st.italic, genericOf(st.fontFamily))
                    val w = face.measure(s) * st.fontSize
                    val paint = if (st.fill == SvgPaint.None) st.stroke else st.fill
                    val color = when (paint) {
                        is SvgPaint.Color -> paint.argb
                        SvgPaint.Current -> st.color
                        is SvgPaint.Ref -> gradientColor(paint) ?: Argb.BLACK
                        SvgPaint.None -> null
                    }
                    if (color != null) cur.add(TextOp(pos[0], pos[1], s, face, st.fontSize, Argb.withAlpha(color, st.fillOpacity), w))
                    pos[0] += w
                } else if (item is XmlNode && (item.localName == "tspan" || item.localName == "a")) {
                    val d = declarations(item)
                    if (d["display"] == "none") continue
                    walk(item, styleOf(item, st, d), false)
                }
            }
        }
        walk(n, style, true)
        for (chunk in chunks) {
            if (chunk.isEmpty()) continue
            val anchor = style.anchor
            val width = chunk.last().x + chunk.last().width - chunk.first().x
            val shift = when (anchor) { "middle" -> -width / 2; "end" -> -width; else -> 0f }
            for (t in chunk) {
                out.add(if (shift == 0f) t else TextOp(t.x + shift, t.y, t.text, t.face, t.size, t.color, t.width))
            }
        }
    }

    private fun genericOf(family: String?): FontGeneric? {
        val f = family?.lowercase() ?: return null
        return when {
            "monospace" in f -> FontGeneric.Mono
            "sans" in f -> FontGeneric.Sans
            "serif" in f -> FontGeneric.Serif
            else -> null
        }
    }

    private fun image(n: XmlNode, out: MutableList<Op>) {
        val ref = n["xlink:href"] ?: n["href"] ?: return
        val bytes = Base64.dataUri(ref) ?: return
        val img = ImageRef(bytes)
        val x = length(n["x"], 16f, viewportW)
        val y = length(n["y"], 16f, viewportH)
        var w = n["width"]?.let { length(it, 16f, viewportW) } ?: 0f
        var h = n["height"]?.let { length(it, 16f, viewportH) } ?: 0f
        val iw = img.info.displayWidth.toFloat().takeIf { it > 0 } ?: img.vector?.width ?: return
        val ih = img.info.displayHeight.toFloat().takeIf { it > 0 } ?: img.vector?.height ?: return
        if (w <= 0f) w = iw
        if (h <= 0f) h = ih
        val target = Box.of(x, y, w, h)
        val par = n["preserveAspectRatio"]?.trim() ?: "xMidYMid meet"
        val rect = if (par.startsWith("none")) target else {
            val t = viewBoxTransform(floatArrayOf(0f, 0f, iw, ih), target, par)
            t.mapBox(Box(0f, 0f, iw, ih))
        }
        out.add(Group(listOf(ImageOp(img, rect)), clip = PathData.rect(target)))
    }

    private fun href(n: XmlNode): String? = (n["xlink:href"] ?: n["href"])?.trim()?.takeIf { it.startsWith("#") }?.substring(1)

    private fun urlId(v: String): String? {
        val t = v.trim()
        if (!t.startsWith("url(")) return null
        return t.substring(4).substringBefore(')').trim().trim('"', '\'').removePrefix("#")
    }

    private fun declarations(n: XmlNode): Map<String, String> {
        val out = HashMap<String, String>()
        for ((k, v) in n.attrs) if (k in PROPERTIES) out[k] = v
        if (rules.isNotEmpty()) {
            val classes = n["class"]?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
            val id = n["id"]
            val matched = rules.filter { matches(it.selector, n.localName, classes, id) }
                .sortedWith(compareBy({ it.specificity }, { it.order }))
            for (r in matched) out.putAll(r.decls)
        }
        n["style"]?.let { out.putAll(parseDecls(it)) }
        return out
    }

    private fun matches(selector: String, tag: String, classes: List<String>, id: String?): Boolean {
        val s = selector.trim()
        if (s == "*") return true
        if (' ' in s || '>' in s || '[' in s || ':' in s) {
            val last = s.split(' ', '>').last { it.isNotBlank() }
            if ('[' in last || ':' in last) return false
            return matches(last, tag, classes, id)
        }
        val parts = RX_SVG_3.findAll(s).map { it.value }.toList()
        if (parts.isEmpty()) return false
        for (p in parts) {
            val ok = when {
                p.startsWith(".") -> p.substring(1) in classes
                p.startsWith("#") -> p.substring(1) == id
                else -> p == tag
            }
            if (!ok) return false
        }
        return true
    }

    private fun parseCss(css: String) {
        val clean = css.replace(RX_SVG_2, "")
        var i = 0
        while (i < clean.length) {
            val open = clean.indexOf('{', i)
            if (open < 0) break
            val close = clean.indexOf('}', open)
            if (close < 0) break
            val selectors = clean.substring(i, open).trim()
            val body = clean.substring(open + 1, close)
            i = close + 1
            if (selectors.startsWith("@")) {
                if (selectors.startsWith("@media")) {
                    val end = clean.indexOf('}', close + 1)
                    if (end > 0) i = end + 1
                }
                continue
            }
            val decls = parseDecls(body)
            for (sel in selectors.split(',')) {
                val t = sel.trim()
                if (t.isEmpty()) continue
                val spec = t.count { it == '#' } * 100 + t.count { it == '.' } * 10 + (if (t.firstOrNull()?.isLetter() == true) 1 else 0)
                rules.add(CssRule(t, spec, rules.size, decls))
            }
        }
    }

    private fun parseDecls(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (part in text.split(';')) {
            val colon = part.indexOf(':')
            if (colon <= 0) continue
            val k = part.substring(0, colon).trim().lowercase()
            val v = part.substring(colon + 1).trim().removeSuffix("!important").trim()
            if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
        }
        return out
    }

    private fun styleOf(n: XmlNode, parent: SvgStyle, d: Map<String, String> = declarations(n)): SvgStyle {
        if (d.isEmpty()) return parent
        var s = parent
        fun v(key: String): String? = d[key]?.takeIf { it != "inherit" }
        v("color")?.let { CssColor.parse(it, parent.color)?.let { c -> s = s.copy(color = c) } }
        v("font-size")?.let { s = s.copy(fontSize = fontSize(it, parent.fontSize)) }
        v("font-family")?.let { s = s.copy(fontFamily = it.split(',').first().trim().trim('"', '\'')) }
        v("font-weight")?.let { s = s.copy(bold = it == "bold" || it == "bolder" || (it.toIntOrNull() ?: 400) >= 600) }
        v("font-style")?.let { s = s.copy(italic = it == "italic" || it == "oblique") }
        v("font")?.let { f ->
            val parts = f.split(' ').filter { it.isNotBlank() }
            if ("bold" in parts) s = s.copy(bold = true)
            if ("italic" in parts) s = s.copy(italic = true)
            parts.firstOrNull { it.firstOrNull()?.isDigit() == true }?.let { sz -> s = s.copy(fontSize = fontSize(sz.substringBefore('/'), parent.fontSize)) }
        }
        v("text-anchor")?.let { s = s.copy(anchor = it.trim()) }
        v("fill")?.let { s = s.copy(fill = parsePaint(it, s.color)) }
        v("fill-opacity")?.let { s = s.copy(fillOpacity = parseOpacity(it)) }
        v("fill-rule")?.let { s = s.copy(evenOdd = it.trim() == "evenodd") }
        v("stroke")?.let { s = s.copy(stroke = parsePaint(it, s.color)) }
        v("stroke-opacity")?.let { s = s.copy(strokeOpacity = parseOpacity(it)) }
        v("stroke-width")?.let { s = s.copy(strokeWidth = length(it, s.fontSize, diag())) }
        v("stroke-linecap")?.let { s = s.copy(cap = when (it.trim()) { "round" -> LineCap.Round; "square" -> LineCap.Square; else -> LineCap.Butt }) }
        v("stroke-linejoin")?.let { s = s.copy(join = when (it.trim()) { "round" -> LineJoin.Round; "bevel" -> LineJoin.Bevel; else -> LineJoin.Miter }) }
        v("stroke-miterlimit")?.let { it.parseFloatOrNull()?.let { m -> s = s.copy(miter = m) } }
        v("stroke-dasharray")?.let { da ->
            val nums = if (da.trim() == "none") FloatArray(0) else parseNumbers(da)
            s = s.copy(dash = if (nums.isEmpty() || nums.all { it == 0f }) null else if (nums.size % 2 == 1) nums + nums else nums)
        }
        v("visibility")?.let { s = s.copy(visible = it.trim() == "visible") }
        v("marker-start")?.let { s = s.copy(markerStart = urlId(it)) }
        v("marker-mid")?.let { s = s.copy(markerMid = urlId(it)) }
        v("marker-end")?.let { s = s.copy(markerEnd = urlId(it)) }
        v("marker")?.let { val id = urlId(it); s = s.copy(markerStart = id, markerMid = id, markerEnd = id) }
        if (!s.visible) s = s.copy(fill = SvgPaint.None, stroke = SvgPaint.None)
        return s
    }

    private fun fontSize(v: String, parent: Float): Float {
        val t = v.trim()
        return when (t) {
            "xx-small" -> 9f; "x-small" -> 10f; "small" -> 13f; "medium" -> 16f; "large" -> 18f
            "x-large" -> 24f; "xx-large" -> 32f; "smaller" -> parent / 1.2f; "larger" -> parent * 1.2f
            else -> if (t.endsWith("%")) parent * (t.dropLast(1).parseFloatOrNull() ?: 100f) / 100f else length(t, parent, parent)
        }
    }

    private fun parsePaint(v: String, current: Int): SvgPaint {
        val t = v.trim()
        if (t == "none") return SvgPaint.None
        if (t.equals("currentColor", ignoreCase = true)) return SvgPaint.Current
        if (t.startsWith("url(")) {
            val id = urlId(t) ?: return SvgPaint.None
            val rest = t.substringAfter(')').trim()
            val fb = if (rest.isEmpty()) null else parsePaint(rest, current)
            return SvgPaint.Ref(id, fb)
        }
        return CssColor.parse(t, current)?.let { SvgPaint.Color(it) } ?: SvgPaint.Color(Argb.BLACK)
    }

    private fun parseOpacity(v: String): Float {
        val t = v.trim()
        return (if (t.endsWith("%")) (t.dropLast(1).parseFloatOrNull() ?: 100f) / 100f else t.parseFloatOrNull() ?: 1f).coerceIn(0f, 1f)
    }

    private fun length(v: String?, fontSize: Float, percentBase: Float): Float {
        val t = v?.trim() ?: return 0f
        if (t.isEmpty()) return 0f
        val m = RX_SVG_4.find(t) ?: return 0f
        val num = m.groupValues[1].parseFloatOrNull() ?: return 0f
        return when (m.groupValues[2].lowercase()) {
            "", "px" -> num
            "pt" -> num * 4f / 3f
            "pc" -> num * 16f
            "mm" -> num * 96f / 25.4f
            "cm" -> num * 96f / 2.54f
            "in" -> num * 96f
            "em" -> num * fontSize
            "ex" -> num * fontSize / 2f
            "%" -> num / 100f * percentBase
            else -> num
        }
    }

    companion object {
        private val SKIPPED = setOf(
            "defs", "style", "title", "desc", "metadata", "symbol", "clipPath", "mask", "marker", "linearGradient",
            "radialGradient", "pattern", "filter", "script", "foreignObject", "font", "font-face", "cursor", "view",
        )

        private val PROPERTIES = setOf(
            "fill", "fill-opacity", "fill-rule", "stroke", "stroke-opacity", "stroke-width", "stroke-dasharray",
            "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "color", "font-family", "font-size", "font-weight",
            "font-style", "font", "text-anchor", "visibility", "display", "opacity", "clip-path", "marker-start",
            "marker-mid", "marker-end", "marker", "stop-color", "stop-opacity",
        )

        fun parseNumbers(v: String?): FloatArray {
            if (v.isNullOrBlank()) return FloatArray(0)
            val out = ArrayList<Float>()
            val m = RX_SVG_5.findAll(v)
            for (x in m) x.value.parseFloatOrNull()?.let { out.add(it) }
            return out.toFloatArray()
        }

        fun viewBoxTransform(vb: FloatArray, target: Box, par: String?): Affine {
            val sx = target.width / vb[2]
            val sy = target.height / vb[3]
            val p = par?.trim() ?: "xMidYMid meet"
            if (p.startsWith("none")) return Affine(a = sx, d = sy, e = target.left - vb[0] * sx, f = target.top - vb[1] * sy)
            val slice = p.endsWith("slice")
            val s = if (slice) max(sx, sy) else min(sx, sy)
            val align = p.split(' ').first()
            val w = vb[2] * s
            val h = vb[3] * s
            val dx = when { "xMid" in align -> (target.width - w) / 2; "xMax" in align -> target.width - w; else -> 0f }
            val dy = when { "YMid" in align -> (target.height - h) / 2; "YMax" in align -> target.height - h; else -> 0f }
            return Affine(a = s, d = s, e = target.left + dx - vb[0] * s, f = target.top + dy - vb[1] * s)
        }

        fun parseTransform(v: String): Affine {
            var m = Affine.IDENTITY
            val fn = RX_SVG_6.findAll(v)
            for (f in fn) {
                val a = parseNumbers(f.groupValues[2])
                val t = when (f.groupValues[1]) {
                    "matrix" -> if (a.size >= 6) Affine(a[0], a[1], a[2], a[3], a[4], a[5]) else Affine.IDENTITY
                    "translate" -> Affine.translate(a.getOrElse(0) { 0f }, a.getOrElse(1) { 0f })
                    "scale" -> Affine.scale(a.getOrElse(0) { 1f }, a.getOrElse(1) { a.getOrElse(0) { 1f } })
                    "rotate" -> Affine.rotate(a.getOrElse(0) { 0f }, a.getOrElse(1) { 0f }, a.getOrElse(2) { 0f })
                    "skewX" -> Affine(c = tan(Math.toRadians(a.getOrElse(0) { 0f }.toDouble())).toFloat())
                    "skewY" -> Affine(b = tan(Math.toRadians(a.getOrElse(0) { 0f }.toDouble())).toFloat())
                    else -> Affine.IDENTITY
                }
                m = m.concat(t)
            }
            return m
        }

        /** SVG yol verisi ("M10 10 L20 20 ..."). */
        fun parsePath(d: String): PathData {
            val b = PathBuilder()
            val p = PathTokens(d)
            var cmd = ' '
            var lastCtrlX = 0f
            var lastCtrlY = 0f
            var lastCmd = ' '
            while (true) {
                val c = p.command()
                if (c != null) cmd = c else if (!p.hasNumber()) break
                if (cmd == ' ') break
                val rel = cmd.isLowerCase()
                val ox = if (rel) b.x else 0f
                val oy = if (rel) b.y else 0f
                when (cmd.uppercaseChar()) {
                    'M' -> {
                        val x = p.num() + ox
                        val y = p.num() + oy
                        b.moveTo(x, y)
                        cmd = if (rel) 'l' else 'L'
                    }
                    'L' -> b.lineTo(p.num() + ox, p.num() + oy)
                    'H' -> b.lineTo(p.num() + ox, b.y)
                    'V' -> b.lineTo(b.x, p.num() + oy)
                    'C' -> {
                        val x1 = p.num() + ox; val y1 = p.num() + oy
                        val x2 = p.num() + ox; val y2 = p.num() + oy
                        val x = p.num() + ox; val y = p.num() + oy
                        b.cubicTo(x1, y1, x2, y2, x, y)
                        lastCtrlX = x2; lastCtrlY = y2
                    }
                    'S' -> {
                        val cx = if (lastCmd.uppercaseChar() == 'C' || lastCmd.uppercaseChar() == 'S') 2 * b.x - lastCtrlX else b.x
                        val cy = if (lastCmd.uppercaseChar() == 'C' || lastCmd.uppercaseChar() == 'S') 2 * b.y - lastCtrlY else b.y
                        val x2 = p.num() + ox; val y2 = p.num() + oy
                        val x = p.num() + ox; val y = p.num() + oy
                        b.cubicTo(cx, cy, x2, y2, x, y)
                        lastCtrlX = x2; lastCtrlY = y2
                    }
                    'Q' -> {
                        val x1 = p.num() + ox; val y1 = p.num() + oy
                        val x = p.num() + ox; val y = p.num() + oy
                        b.quadTo(x1, y1, x, y)
                        lastCtrlX = x1; lastCtrlY = y1
                    }
                    'T' -> {
                        val cx = if (lastCmd.uppercaseChar() == 'Q' || lastCmd.uppercaseChar() == 'T') 2 * b.x - lastCtrlX else b.x
                        val cy = if (lastCmd.uppercaseChar() == 'Q' || lastCmd.uppercaseChar() == 'T') 2 * b.y - lastCtrlY else b.y
                        val x = p.num() + ox; val y = p.num() + oy
                        b.quadTo(cx, cy, x, y)
                        lastCtrlX = cx; lastCtrlY = cy
                    }
                    'A' -> {
                        val rx = p.num(); val ry = p.num(); val rot = p.num()
                        val large = p.flag(); val sweep = p.flag()
                        val x = p.num() + ox; val y = p.num() + oy
                        b.svgArcTo(rx, ry, rot, large, sweep, x, y)
                    }
                    'Z' -> b.close()
                    else -> break
                }
                if (p.failed) break
                lastCmd = cmd
                if (cmd.uppercaseChar() == 'Z') { cmd = ' '; lastCmd = 'Z' }
            }
            return b.build()
        }
    }
}

/** Yol verisi okuyucusu: komut harfleri, sayılar ve yay bayrakları. */
private class PathTokens(private val s: String) {
    private var i = 0
    var failed = false

    private fun skip() {
        while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
    }

    fun command(): Char? {
        skip()
        if (i < s.length && s[i].isLetter() && s[i] != 'e' && s[i] != 'E') return s[i++]
        return null
    }

    fun hasNumber(): Boolean {
        skip()
        return i < s.length && (s[i].isDigit() || s[i] == '-' || s[i] == '+' || s[i] == '.')
    }

    fun num(): Float {
        skip()
        val start = i
        if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
        var dot = false
        while (i < s.length && (s[i].isDigit() || (s[i] == '.' && !dot))) { if (s[i] == '.') dot = true; i++ }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-' || s[i + 1] == '+')) {
            i++
            if (s[i] == '-' || s[i] == '+') i++
            while (i < s.length && s[i].isDigit()) i++
        }
        val v = s.substring(start, i).parseFloatOrNull()
        if (v == null) { failed = true; return 0f }
        return v
    }

    fun flag(): Boolean {
        skip()
        if (i < s.length && (s[i] == '0' || s[i] == '1')) return s[i++] == '1'
        failed = true
        return false
    }
}

private val RX_SVG_1 = Regex("\\s+")
private val RX_SVG_2 = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
private val RX_SVG_3 = Regex("([.#]?[^.#]+)")
private val RX_SVG_4 = Regex("^([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)\\s*([a-zA-Z%]*)")
private val RX_SVG_5 = Regex("[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?")
private val RX_SVG_6 = Regex("([a-zA-Z]+)\\s*\\(([^)]*)\\)")
