package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import kotlin.math.cos
import kotlin.math.sin

/** Koşullu biçim simge kümeleri: oklar, trafik ışıkları, işaretler, bayraklar, yıldızlar, çubuklar, çeyrekler, kutular. */
internal object SheetIcons {
    private const val RED = 0xFFE0303A.toInt()
    private const val YELLOW = 0xFFF7C11C.toInt()
    private const val GREEN = 0xFF3DA346.toInt()
    private const val GRAY = 0xFF808080.toInt()
    private const val BLACK = 0xFF404040.toInt()
    private const val PINK = 0xFFF2A0A0.toInt()
    private const val BLUE = 0xFF3A68B9.toInt()

    /** Kümedeki simge sayısı ("3Arrows" → 3). */
    fun count(set: String): Int = set.firstOrNull()?.digitToIntOrNull()?.coerceIn(3, 5) ?: 3

    /** [set] kümesinin [index]'inci simgesi (0 en düşük değer) [box] içine. */
    fun draw(set: String, index: Int, box: Box): List<Op> {
        val n = count(set)
        val i = index.coerceIn(0, n - 1)
        val traffic3 = intArrayOf(RED, YELLOW, GREEN)
        return when {
            set == "NoIcons" -> emptyList()
            set.endsWith("ArrowsGray") -> arrow(box, arrowAngle(n, i), GRAY)
            set.endsWith("Arrows") -> arrow(box, arrowAngle(n, i), if (i == 0) RED else if (i == n - 1) GREEN else YELLOW)
            set == "3TrafficLights1" || set == "3TrafficLights2" -> circle(box, traffic3[i], rim = set.endsWith("2"))
            set == "4TrafficLights" -> circle(box, intArrayOf(BLACK, RED, YELLOW, GREEN)[i], rim = false)
            set == "4RedToBlack" -> circle(box, intArrayOf(BLACK, GRAY, PINK, RED)[i], rim = false)
            set == "3Signs" -> sign(box, i)
            set == "3Symbols" -> symbol(box, i, circled = true)
            set == "3Symbols2" -> symbol(box, i, circled = false)
            set == "3Flags" -> flag(box, traffic3[i])
            set == "3Stars" -> star(box, i)
            set == "3Triangles" -> triangle(box, i)
            set.endsWith("Rating") -> bars(box, i + 1, n)
            set == "5Quarters" -> quarters(box, i)
            set == "5Boxes" -> boxes(box, i)
            else -> circle(box, traffic3[(i * 3 / n).coerceIn(0, 2)], rim = false)
        }
    }

    /** Okun yönü (derece, 0 yukarı, saat yönünde). */
    private fun arrowAngle(n: Int, i: Int): Float = when (n) {
        3 -> floatArrayOf(180f, 90f, 0f)[i]
        4 -> floatArrayOf(180f, 135f, 45f, 0f)[i]
        else -> floatArrayOf(180f, 135f, 90f, 45f, 0f)[i]
    }

    private fun arrow(box: Box, deg: Float, color: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val pts = listOf(0f to -0.45f, 0.4f to 0f, 0.15f to 0f, 0.15f to 0.45f, -0.15f to 0.45f, -0.15f to 0f, -0.4f to 0f)
        val a = Math.toRadians(deg.toDouble())
        val pb = PathBuilder()
        for ((k, p) in pts.withIndex()) {
            val x = cx + (p.first * cos(a) - p.second * sin(a)).toFloat() * s
            val y = cy + (p.first * sin(a) + p.second * cos(a)).toFloat() * s
            if (k == 0) pb.moveTo(x, y) else pb.lineTo(x, y)
        }
        pb.close()
        return listOf(ShapeOp(pb.build(), SolidFill(color)))
    }

    private fun circle(box: Box, color: Int, rim: Boolean): List<Op> {
        val s = minOf(box.width, box.height)
        val r = s * 0.42f
        val path = PathBuilder().ellipse(box.left + s / 2 - r, box.top + s / 2 - r, box.left + s / 2 + r, box.top + s / 2 + r).build()
        return listOf(ShapeOp(path, SolidFill(color), if (rim) Stroke(s * 0.1f, BLACK) else Stroke(0.4f, darker(color))))
    }

    private fun sign(box: Box, i: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val h = s * 0.45f
        return when (i) {
            0 -> listOf(ShapeOp(PathBuilder().moveTo(cx, cy - h).lineTo(cx + h, cy).lineTo(cx, cy + h).lineTo(cx - h, cy).close().build(), SolidFill(RED)))
            1 -> listOf(ShapeOp(PathBuilder().moveTo(cx, cy - h).lineTo(cx + h, cy + h * 0.8f).lineTo(cx - h, cy + h * 0.8f).close().build(), SolidFill(YELLOW)))
            else -> circle(box, GREEN, rim = false)
        }
    }

    private fun symbol(box: Box, i: Int, circled: Boolean): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val out = ArrayList<Op>()
        val color = intArrayOf(RED, YELLOW, GREEN)[i]
        val ink = if (circled) Argb.WHITE else color
        if (circled) out.addAll(circle(box, color, rim = false))
        val k = s * 0.2f
        val w = s * 0.12f
        val path = when (i) {
            0 -> PathBuilder().moveTo(cx - k, cy - k).lineTo(cx + k, cy + k).moveTo(cx + k, cy - k).lineTo(cx - k, cy + k).build()
            1 -> PathBuilder().moveTo(cx, cy - k * 1.3f).lineTo(cx, cy + k * 0.4f).moveTo(cx, cy + k).lineTo(cx, cy + k * 1.2f).build()
            else -> PathBuilder().moveTo(cx - k * 1.1f, cy).lineTo(cx - k * 0.2f, cy + k).lineTo(cx + k * 1.2f, cy - k).build()
        }
        out.add(ShapeOp(path, null, Stroke(w, ink)))
        return out
    }

    private fun flag(box: Box, color: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val x = box.left + s * 0.25f
        val pole = PathData.line(x, box.top + s * 0.1f, x, box.top + s * 0.95f)
        val cloth = PathBuilder().moveTo(x, box.top + s * 0.1f).lineTo(x + s * 0.6f, box.top + s * 0.3f).lineTo(x, box.top + s * 0.55f).close().build()
        return listOf(ShapeOp(pole, null, Stroke(s * 0.08f, BLACK)), ShapeOp(cloth, SolidFill(color)))
    }

    private fun star(box: Box, i: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val pb = PathBuilder()
        for (k in 0 until 10) {
            val r = if (k % 2 == 0) s * 0.48f else s * 0.2f
            val a = Math.toRadians(-90.0 + k * 36)
            val x = cx + (r * cos(a)).toFloat()
            val y = cy + (r * sin(a)).toFloat()
            if (k == 0) pb.moveTo(x, y) else pb.lineTo(x, y)
        }
        pb.close()
        val path = pb.build()
        val gold = 0xFFF2B01E.toInt()
        val out = ArrayList<Op>()
        out.add(ShapeOp(path, if (i == 2) SolidFill(gold) else SolidFill(Argb.WHITE), Stroke(0.6f, gold)))
        if (i == 1) out.add(Group(listOf(ShapeOp(path, SolidFill(gold))), null, PathData.rect(Box(box.left, box.top, cx, box.top + s))))
        return out
    }

    private fun triangle(box: Box, i: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val h = s * 0.38f
        return when (i) {
            0 -> listOf(ShapeOp(PathBuilder().moveTo(cx - h, cy - h * 0.6f).lineTo(cx + h, cy - h * 0.6f).lineTo(cx, cy + h * 0.8f).close().build(), SolidFill(RED)))
            1 -> listOf(ShapeOp(PathData.rect(cx - h, cy - s * 0.08f, 2 * h, s * 0.16f), SolidFill(YELLOW)))
            else -> listOf(ShapeOp(PathBuilder().moveTo(cx - h, cy + h * 0.6f).lineTo(cx + h, cy + h * 0.6f).lineTo(cx, cy - h * 0.8f).close().build(), SolidFill(GREEN)))
        }
    }

    /** Sinyal çubukları: [filled] tanesi dolu. */
    private fun bars(box: Box, filled: Int, n: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val count = n - 1
        val w = s / (count * 1.5f)
        val out = ArrayList<Op>()
        for (k in 0 until count) {
            val h = s * (k + 1) / count
            val x = box.left + k * w * 1.5f
            out.add(ShapeOp(PathData.rect(x, box.top + s - h, w, h), SolidFill(if (k < filled - 1) BLUE else 0xFFD0D7E5.toInt())))
        }
        return out
    }

    private fun quarters(box: Box, i: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val cx = box.left + s / 2
        val cy = box.top + s / 2
        val r = s * 0.42f
        val out = ArrayList<Op>()
        out.add(ShapeOp(PathBuilder().ellipse(cx - r, cy - r, cx + r, cy + r).build(), SolidFill(Argb.WHITE), Stroke(0.8f, BLACK)))
        if (i == 4) out.add(ShapeOp(PathBuilder().ellipse(cx - r, cy - r, cx + r, cy + r).build(), SolidFill(BLACK)))
        else if (i > 0) {
            val pb = PathBuilder().moveTo(cx, cy).lineTo(cx, cy - r)
            pb.arc(cx, cy, r, r, -90f, 90f * i, true)
            pb.close()
            out.add(ShapeOp(pb.build(), SolidFill(BLACK)))
        }
        return out
    }

    private fun boxes(box: Box, i: Int): List<Op> {
        val s = minOf(box.width, box.height)
        val h = s * 0.46f
        val out = ArrayList<Op>()
        for (k in 0 until 4) {
            val x = box.left + (k % 2) * s * 0.52f
            val y = box.top + (k / 2) * s * 0.52f
            out.add(ShapeOp(PathData.rect(x, y, h, h), SolidFill(if (k < i) BLUE else 0xFFD0D7E5.toInt())))
        }
        return out
    }

    private fun darker(c: Int): Int = SheetColors.mix(c, Argb.BLACK, 0.3f)
}
