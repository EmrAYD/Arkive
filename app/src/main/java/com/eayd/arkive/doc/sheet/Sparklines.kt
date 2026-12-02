package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import kotlin.math.max
import kotlin.math.min

/** Mini grafikler (sparkline): çizgi, sütun ve kazanç/kayıp; vurgu noktaları (en yüksek, en düşük, ilk, son, eksi). */
internal object Sparklines {

    fun draw(g: SparkGroup, values: List<Double?>, box: Box): List<Op> {
        if (box.width <= 1f || box.height <= 1f) return emptyList()
        val nums = values.filterNotNull()
        if (nums.isEmpty()) return emptyList()
        val n = values.size
        val out = ArrayList<Op>()
        val hiIdx = values.indexOf(nums.max())
        val loIdx = values.indexOf(nums.min())
        val firstIdx = values.indexOfFirst { it != null }
        val lastIdx = values.indexOfLast { it != null }
        fun highlight(i: Int, v: Double): Int? = when {
            g.showHigh && i == hiIdx && g.high != null -> g.high
            g.showLow && i == loIdx && g.low != null -> g.low
            g.showFirst && i == firstIdx && g.first != null -> g.first
            g.showLast && i == lastIdx && g.last != null -> g.last
            g.showNegative && v < 0 && g.negative != null -> g.negative
            else -> null
        }
        when (g.type) {
            "column", "stacked" -> {
                val lo = if (g.type == "stacked") -1.0 else min(0.0, nums.min())
                val hi = if (g.type == "stacked") 1.0 else max(0.0, nums.max())
                val span = (hi - lo).takeIf { it > 0 } ?: 1.0
                val slot = box.width / n
                val w = slot * 0.75f
                fun y(v: Double) = box.bottom - ((v - lo) / span).toFloat() * box.height
                val zero = y(0.0)
                for ((i, v0) in values.withIndex()) {
                    val v = v0 ?: continue
                    val vv = if (g.type == "stacked") (if (v > 0) 1.0 else if (v < 0) -1.0 else 0.0) else v
                    if (vv == 0.0 && g.type == "stacked") continue
                    val x = box.left + i * slot + (slot - w) / 2
                    val y = y(vv)
                    val color = highlight(i, v) ?: if (v < 0 && g.negative != null) g.negative else g.color
                    out.add(ShapeOp(PathData.rect(x, min(y, zero), w, max(0.5f, kotlin.math.abs(zero - y))), SolidFill(color)))
                }
            }
            else -> {
                val lo = nums.min()
                val hi = nums.max()
                val span = (hi - lo).takeIf { it > 0 } ?: 1.0
                fun x(i: Int) = if (n == 1) box.centerX else box.left + box.width * i / (n - 1)
                fun y(v: Double) = box.bottom - ((v - lo) / span).toFloat() * box.height
                val pb = PathBuilder()
                var started = false
                for ((i, v) in values.withIndex()) {
                    if (v == null) {
                        if (g.displayEmptyAsGap) started = false
                        continue
                    }
                    if (!started) { pb.moveTo(x(i), y(v)); started = true } else pb.lineTo(x(i), y(v))
                }
                out.add(ShapeOp(pb.build(), null, Stroke(g.lineWeight.coerceIn(0.25f, 4f), g.color, cap = LineCap.Round, join = LineJoin.Round)))
                val r = max(1.2f, g.lineWeight * 1.2f)
                for ((i, v) in values.withIndex()) {
                    if (v == null) continue
                    val c = highlight(i, v) ?: if (g.showMarkers) g.markers ?: g.color else null
                    if (c != null) out.add(ShapeOp(PathBuilder().ellipse(x(i) - r, y(v) - r, x(i) + r, y(v) + r).build(), SolidFill(c)))
                }
            }
        }
        return out
    }
}
