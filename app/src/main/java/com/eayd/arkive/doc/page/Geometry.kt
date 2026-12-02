package com.eayd.arkive.doc.page

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Eksenlere paralel dikdörtgen. Sayfa çizimlerinde birim noktadır (1/72 inç). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isEmpty: Boolean get() = !(right > left && bottom > top)
    val centerX: Float get() = (left + right) / 2
    val centerY: Float get() = (top + bottom) / 2

    fun union(other: Box): Box =
        Box(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    fun intersect(other: Box): Box =
        Box(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))

    fun outset(d: Float): Box = Box(left - d, top - d, right + d, bottom + d)

    fun offset(dx: Float, dy: Float): Box = Box(left + dx, top + dy, right + dx, bottom + dy)

    companion object {
        val EMPTY = Box(0f, 0f, 0f, 0f)

        /** Sol üst köşe ve boyuttan. */
        fun of(x: Float, y: Float, width: Float, height: Float): Box = Box(x, y, x + width, y + height)
    }
}

/**
 * İki boyutlu afin dönüşüm: x' = a·x + c·y + e, y' = b·x + d·y + f (SVG'deki matrix(a,b,c,d,e,f) ile aynı).
 */
data class Affine(
    val a: Float = 1f, val b: Float = 0f, val c: Float = 0f,
    val d: Float = 1f, val e: Float = 0f, val f: Float = 0f,
) {
    val isIdentity: Boolean get() = a == 1f && b == 0f && c == 0f && d == 1f && e == 0f && f == 0f

    /** Önce [inner], sonra bu dönüşüm uygulanır. */
    fun concat(inner: Affine): Affine = Affine(
        a * inner.a + c * inner.b,
        b * inner.a + d * inner.b,
        a * inner.c + c * inner.d,
        b * inner.c + d * inner.d,
        a * inner.e + c * inner.f + e,
        b * inner.e + d * inner.f + f,
    )

    fun mapX(x: Float, y: Float): Float = a * x + c * y + e
    fun mapY(x: Float, y: Float): Float = b * x + d * y + f

    /** Kutunun dönüşmüş halini içine alan en küçük kutu. */
    fun mapBox(box: Box): Box {
        if (b == 0f && c == 0f) {
            val x0 = a * box.left + e
            val x1 = a * box.right + e
            val y0 = d * box.top + f
            val y1 = d * box.bottom + f
            return Box(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
        }
        val xs = floatArrayOf(
            mapX(box.left, box.top), mapX(box.right, box.top), mapX(box.right, box.bottom), mapX(box.left, box.bottom),
        )
        val ys = floatArrayOf(
            mapY(box.left, box.top), mapY(box.right, box.top), mapY(box.right, box.bottom), mapY(box.left, box.bottom),
        )
        return Box(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** Ters dönüşüm; tersi yoksa null. */
    fun invert(): Affine? {
        val det = a * d - b * c
        if (abs(det) < 1e-12f) return null
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Affine(ia, ib, ic, id, -(ia * e + ic * f), -(ib * e + id * f))
    }

    /** Ortalama ölçek; çizgi kalınlığı gibi yönsüz uzunluklar için. */
    val meanScale: Float get() = sqrt(abs(a * d - b * c))

    companion object {
        val IDENTITY = Affine()

        fun translate(dx: Float, dy: Float): Affine = Affine(e = dx, f = dy)

        fun scale(sx: Float, sy: Float = sx): Affine = Affine(a = sx, d = sy)

        /** [degrees] saat yönünde (y aşağı doğru) döndürme, ([cx], [cy]) etrafında. */
        fun rotate(degrees: Float, cx: Float = 0f, cy: Float = 0f): Affine {
            val r = Math.toRadians(degrees.toDouble())
            val cs = cos(r).toFloat()
            val sn = sin(r).toFloat()
            return Affine(cs, sn, -sn, cs, cx - cs * cx + sn * cy, cy - sn * cx - cs * cy)
        }

        /** [box] kutusunu [target] kutusuna oturtan dönüşüm. */
        fun fit(box: Box, target: Box): Affine {
            val sx = if (box.width != 0f) target.width / box.width else 1f
            val sy = if (box.height != 0f) target.height / box.height else 1f
            return Affine(a = sx, d = sy, e = target.left - box.left * sx, f = target.top - box.top * sy)
        }
    }
}
