package com.eayd.arkive.doc.page

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Değişmez çizim yolu. [verbs] komutları, [coords] onların noktalarını sırayla tutar:
 * MOVE ve LINE 2, QUAD 4, CUBIC 6, CLOSE 0 sayı alır.
 */
class PathData(val verbs: ByteArray, val coords: FloatArray, val evenOdd: Boolean = false) {

    val isEmpty: Boolean get() = verbs.none { it == LINE || it == QUAD || it == CUBIC }

    /** Denetim noktaları dahil sınır kutusu; çizim için yeterince sıkıdır. */
    val bounds: Box by lazy {
        if (coords.isEmpty()) return@lazy Box.EMPTY
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        var i = 0
        while (i < coords.size) {
            val x = coords[i]
            val y = coords[i + 1]
            if (x < l) l = x
            if (x > r) r = x
            if (y < t) t = y
            if (y > b) b = y
            i += 2
        }
        Box(l, t, r, b)
    }

    fun transform(m: Affine): PathData {
        if (m.isIdentity) return this
        val out = FloatArray(coords.size)
        var i = 0
        while (i < coords.size) {
            out[i] = m.mapX(coords[i], coords[i + 1])
            out[i + 1] = m.mapY(coords[i], coords[i + 1])
            i += 2
        }
        return PathData(verbs, out, evenOdd)
    }

    fun withEvenOdd(value: Boolean): PathData = if (value == evenOdd) this else PathData(verbs, coords, value)

    /** Komutları sırayla gezer. */
    inline fun forEach(
        move: (Float, Float) -> Unit,
        line: (Float, Float) -> Unit,
        quad: (Float, Float, Float, Float) -> Unit,
        cubic: (Float, Float, Float, Float, Float, Float) -> Unit,
        close: () -> Unit,
    ) {
        var k = 0
        for (v in verbs) {
            when (v) {
                MOVE -> { move(coords[k], coords[k + 1]); k += 2 }
                LINE -> { line(coords[k], coords[k + 1]); k += 2 }
                QUAD -> { quad(coords[k], coords[k + 1], coords[k + 2], coords[k + 3]); k += 4 }
                CUBIC -> { cubic(coords[k], coords[k + 1], coords[k + 2], coords[k + 3], coords[k + 4], coords[k + 5]); k += 6 }
                else -> close()
            }
        }
    }

    companion object {
        const val MOVE: Byte = 0
        const val LINE: Byte = 1
        const val QUAD: Byte = 2
        const val CUBIC: Byte = 3
        const val CLOSE: Byte = 4

        fun rect(box: Box): PathData = PathBuilder().rect(box.left, box.top, box.right, box.bottom).build()

        fun rect(x: Float, y: Float, w: Float, h: Float): PathData = PathBuilder().rect(x, y, x + w, y + h).build()

        fun ellipse(box: Box): PathData = PathBuilder().ellipse(box.left, box.top, box.right, box.bottom).build()

        fun line(x0: Float, y0: Float, x1: Float, y1: Float): PathData = PathBuilder().moveTo(x0, y0).lineTo(x1, y1).build()
    }
}

/** [PathData] kurucusu. Yaylar kübik eğrilere çevrilir. */
class PathBuilder {
    private var verbs = ByteArray(16)
    private var verbCount = 0
    private var coords = FloatArray(32)
    private var coordCount = 0

    /** Kalemin bulunduğu nokta. */
    var x = 0f
        private set
    var y = 0f
        private set
    private var startX = 0f
    private var startY = 0f
    private var open = false

    val isEmpty: Boolean get() = verbCount == 0

    private fun verb(v: Byte) {
        if (verbCount == verbs.size) verbs = verbs.copyOf(verbCount * 2)
        verbs[verbCount++] = v
    }

    private fun point(px: Float, py: Float) {
        if (coordCount + 2 > coords.size) coords = coords.copyOf(max(coords.size * 2, coordCount + 2))
        coords[coordCount++] = px
        coords[coordCount++] = py
    }

    private fun ensureOpen() {
        if (!open) moveTo(x, y)
    }

    fun moveTo(px: Float, py: Float): PathBuilder {
        if (verbCount > 0 && verbs[verbCount - 1] == PathData.MOVE) {
            coords[coordCount - 2] = px
            coords[coordCount - 1] = py
        } else {
            verb(PathData.MOVE)
            point(px, py)
        }
        x = px; y = py; startX = px; startY = py
        open = true
        return this
    }

    fun lineTo(px: Float, py: Float): PathBuilder {
        ensureOpen()
        verb(PathData.LINE)
        point(px, py)
        x = px; y = py
        return this
    }

    fun quadTo(cx: Float, cy: Float, px: Float, py: Float): PathBuilder {
        ensureOpen()
        verb(PathData.QUAD)
        point(cx, cy)
        point(px, py)
        x = px; y = py
        return this
    }

    fun cubicTo(c1x: Float, c1y: Float, c2x: Float, c2y: Float, px: Float, py: Float): PathBuilder {
        ensureOpen()
        verb(PathData.CUBIC)
        point(c1x, c1y)
        point(c2x, c2y)
        point(px, py)
        x = px; y = py
        return this
    }

    fun close(): PathBuilder {
        if (open) {
            verb(PathData.CLOSE)
            x = startX; y = startY
            open = false
        }
        return this
    }

    fun rect(l: Float, t: Float, r: Float, b: Float): PathBuilder =
        moveTo(l, t).lineTo(r, t).lineTo(r, b).lineTo(l, b).close()

    fun ellipse(l: Float, t: Float, r: Float, b: Float): PathBuilder {
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        val rx = (r - l) / 2
        val ry = (b - t) / 2
        moveTo(cx + rx, cy)
        arc(cx, cy, rx, ry, 0f, 360f, connect = true)
        return close()
    }

    fun roundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float = rx): PathBuilder {
        val kx = min(rx, (r - l) / 2)
        val ky = min(ry, (b - t) / 2)
        if (kx <= 0f || ky <= 0f) return rect(l, t, r, b)
        moveTo(l + kx, t)
        lineTo(r - kx, t)
        arc(r - kx, t + ky, kx, ky, -90f, 90f, connect = true)
        lineTo(r, b - ky)
        arc(r - kx, b - ky, kx, ky, 0f, 90f, connect = true)
        lineTo(l + kx, b)
        arc(l + kx, b - ky, kx, ky, 90f, 90f, connect = true)
        lineTo(l, t + ky)
        arc(l + kx, t + ky, kx, ky, 180f, 90f, connect = true)
        return close()
    }

    /**
     * Merkezi ([cx], [cy]) olan elips yayı. Açılar derece, saat yönünde (y aşağı). [connect] ise yayın başına
     * düz çizgi çekilir, değilse oradan yeni alt yol başlar.
     */
    fun arc(cx: Float, cy: Float, rx: Float, ry: Float, startDeg: Float, sweepDeg: Float, connect: Boolean): PathBuilder {
        val start = Math.toRadians(startDeg.toDouble())
        val sweep = Math.toRadians(sweepDeg.toDouble())
        val sx = (cx + rx * cos(start)).toFloat()
        val sy = (cy + ry * sin(start)).toFloat()
        if (connect && open) {
            if (abs(sx - x) > 1e-4f || abs(sy - y) > 1e-4f) lineTo(sx, sy)
        } else {
            moveTo(sx, sy)
        }
        if (sweep == 0.0) return this
        val segments = ceil(abs(sweep) / (PI / 2) - 1e-7).toInt().coerceAtLeast(1)
        val step = sweep / segments
        val k = 4.0 / 3.0 * tan(step / 4)
        var a0 = start
        repeat(segments) {
            val a1 = a0 + step
            val c0 = cos(a0); val s0 = sin(a0)
            val c1 = cos(a1); val s1 = sin(a1)
            cubicTo(
                (cx + rx * (c0 - k * s0)).toFloat(), (cy + ry * (s0 + k * c0)).toFloat(),
                (cx + rx * (c1 + k * s1)).toFloat(), (cy + ry * (s1 - k * c1)).toFloat(),
                (cx + rx * c1).toFloat(), (cy + ry * s1).toFloat(),
            )
            a0 = a1
        }
        return this
    }

    /**
     * DrawingML arcTo: kalem elipsin [startDeg] açısındaki noktasında kabul edilir ve yay [sweepDeg] kadar sürer.
     * Açılar DrawingML'deki gibi elipsin parametrik açısı değil, görünen açıdır.
     */
    fun arcToOoxml(wr: Float, hr: Float, startDeg: Float, sweepDeg: Float): PathBuilder {
        ensureOpen()
        if (wr <= 0f || hr <= 0f) return this
        val st = visualToParametric(startDeg, wr, hr)
        val en = visualToParametric(startDeg + sweepDeg, wr, hr)
        var sweep = en - st
        if (sweepDeg > 0 && sweep < 0) sweep += 360.0
        if (sweepDeg < 0 && sweep > 0) sweep -= 360.0
        if (abs(sweepDeg) >= 360f) sweep = if (sweepDeg > 0) 360.0 else -360.0
        val r = Math.toRadians(st)
        val cx = (x - wr * cos(r)).toFloat()
        val cy = (y - hr * sin(r)).toFloat()
        return arc(cx, cy, wr, hr, st.toFloat(), sweep.toFloat(), connect = true)
    }

    private fun visualToParametric(deg: Float, wr: Float, hr: Float): Double {
        val r = Math.toRadians(deg.toDouble())
        val p = Math.toDegrees(kotlin.math.atan2(sin(r) * wr, cos(r) * hr))
        val turns = Math.floor(deg / 360.0) * 360.0
        var out = p + turns
        if (out - deg > 180) out -= 360.0
        if (deg - out > 180) out += 360.0
        return out
    }

    /** SVG yay komutu (uç nokta biçimi). */
    fun svgArcTo(rxIn: Float, ryIn: Float, rotationDeg: Float, largeArc: Boolean, sweep: Boolean, px: Float, py: Float): PathBuilder {
        ensureOpen()
        val x0 = x.toDouble()
        val y0 = y.toDouble()
        if (x0 == px.toDouble() && y0 == py.toDouble()) return this
        var rx = abs(rxIn.toDouble())
        var ry = abs(ryIn.toDouble())
        if (rx == 0.0 || ry == 0.0) return lineTo(px, py)
        val phi = Math.toRadians(rotationDeg.toDouble())
        val cp = cos(phi); val sp = sin(phi)
        val dx2 = (x0 - px) / 2; val dy2 = (y0 - py) / 2
        val x1p = cp * dx2 + sp * dy2
        val y1p = -sp * dx2 + cp * dy2
        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1) { val s = sqrt(lambda); rx *= s; ry *= s }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var coef = sqrt(max(0.0, num / den))
        if (largeArc == sweep) coef = -coef
        val cxp = coef * rx * y1p / ry
        val cyp = -coef * ry * x1p / rx
        val cx = cp * cxp - sp * cyp + (x0 + px) / 2
        val cy = sp * cxp + cp * cyp + (y0 + py) / 2
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
            var a = acos((dot / len).coerceIn(-1.0, 1.0))
            if (ux * vy - uy * vx < 0) a = -a
            return a
        }
        val theta1 = angle(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
        var dTheta = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if (!sweep && dTheta > 0) dTheta -= 2 * PI
        if (sweep && dTheta < 0) dTheta += 2 * PI
        val segments = ceil(abs(dTheta) / (PI / 2) - 1e-7).toInt().coerceAtLeast(1)
        val step = dTheta / segments
        val k = 4.0 / 3.0 * tan(step / 4)
        var a0 = theta1
        repeat(segments) { i ->
            val a1 = a0 + step
            val c0 = cos(a0); val s0 = sin(a0)
            val c1 = cos(a1); val s1 = sin(a1)
            fun mx(ex: Double, ey: Double) = (cp * rx * ex - sp * ry * ey + cx).toFloat()
            fun my(ex: Double, ey: Double) = (sp * rx * ex + cp * ry * ey + cy).toFloat()
            val q1x = c0 - k * s0; val q1y = s0 + k * c0
            val q2x = c1 + k * s1; val q2y = s1 - k * c1
            val ex = if (i == segments - 1) px else mx(c1, s1)
            val ey = if (i == segments - 1) py else my(c1, s1)
            cubicTo(mx(q1x, q1y), my(q1x, q1y), mx(q2x, q2y), my(q2x, q2y), ex, ey)
            a0 = a1
        }
        return this
    }

    fun append(path: PathData): PathBuilder {
        path.forEach(
            move = { px, py -> moveTo(px, py) },
            line = { px, py -> lineTo(px, py) },
            quad = { a, b, c, d -> quadTo(a, b, c, d) },
            cubic = { a, b, c, d, e, f -> cubicTo(a, b, c, d, e, f) },
            close = { close() },
        )
        return this
    }

    fun build(evenOdd: Boolean = false): PathData {
        var n = verbCount
        var m = coordCount
        if (n > 0 && verbs[n - 1] == PathData.MOVE) { n--; m -= 2 }
        return PathData(verbs.copyOf(n), coords.copyOf(m), evenOdd)
    }
}
