package com.eayd.arkive.doc.chart

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Değer ekseni ölçeği: alt ve üst sınır, ana aralık; [logBase] varsa logaritmik. */
class AxisScale(val min: Double, val max: Double, val unit: Double, val logBase: Double? = null) {

    /** Değerin eksen boyunca 0..1 konumu. */
    fun fraction(v: Double): Double {
        if (logBase != null) {
            if (v <= 0.0) return 0.0
            val lo = ln(min) / ln(logBase)
            val hi = ln(max) / ln(logBase)
            return if (hi == lo) 0.0 else (ln(v) / ln(logBase) - lo) / (hi - lo)
        }
        return if (max == min) 0.0 else (v - min) / (max - min)
    }

    /** Ana çentik değerleri. */
    fun ticks(): List<Double> {
        val out = ArrayList<Double>()
        if (logBase != null) {
            var v = min
            while (v <= max * 1.0000001 && out.size < 64) {
                out.add(v)
                v *= logBase
            }
            return out
        }
        if (unit <= 0.0 || !unit.isFinite()) return listOf(min, max)
        val n = ((max - min) / unit + 1e-9).toLong()
        if (n > 200) return listOf(min, max)
        for (i in 0..n) out.add(clean(min + i * unit))
        return out
    }

    companion object {

        /**
         * Excel'e yakın otomatik ölçek: sıfır, veri aralığı en büyüğün altıda birinden genişse tabana alınır; üstte
         * aralığın yüzde beşi kadar pay bırakılıp ana aralığa yuvarlanır. [maxTicks] eksen uzunluğuna göre en çok
         * aralık sayısıdır. Elle verilmiş [fixedMin], [fixedMax] ve [fixedUnit] korunur.
         */
        fun auto(
            dataMin: Double, dataMax: Double, maxTicks: Int,
            fixedMin: Double? = null, fixedMax: Double? = null, fixedUnit: Double? = null, logBase: Double? = null,
        ): AxisScale {
            if (logBase != null) return log(dataMin, dataMax, logBase, fixedMin, fixedMax)
            var lo = if (dataMin.isFinite()) dataMin else 0.0
            var hi = if (dataMax.isFinite()) dataMax else 1.0
            if (lo > hi) { val t = lo; lo = hi; hi = t }
            if (fixedMin != null) lo = fixedMin
            if (fixedMax != null) hi = fixedMax
            if (hi < lo) hi = lo
            if (fixedMin == null && lo >= 0.0 && (hi == 0.0 || lo < hi * 5.0 / 6.0)) lo = 0.0
            if (fixedMax == null && hi <= 0.0 && (lo == 0.0 || hi > lo * 5.0 / 6.0)) hi = 0.0
            val degenerate = hi == lo
            if (degenerate) {
                when {
                    fixedMax == null && hi == 0.0 -> hi = 1.0
                    fixedMax == null && hi > 0.0 && fixedMin == null -> lo = 0.0
                    fixedMax == null -> hi = lo + max(abs(lo), 1.0)
                    else -> lo = hi - max(abs(hi), 1.0)
                }
            }
            val span = hi - lo
            val pad = if (!degenerate && (fixedMax == null || fixedMin == null)) span * 0.05 else 0.0
            val unit = fixedUnit ?: nice((span + pad) / maxTicks.coerceAtLeast(1))
            val min = fixedMin ?: if (lo == 0.0) 0.0 else floor(clean((lo - pad) / unit)) * unit
            val max = fixedMax ?: run {
                val top = if (hi == 0.0) 0.0 else hi + (if (hi > 0.0) pad else 0.0)
                val steps = ceil(clean((top - min) / unit)).coerceAtLeast(1.0)
                min + steps * unit
            }
            return AxisScale(clean(min), clean(max), unit)
        }

        private fun log(dataMin: Double, dataMax: Double, base: Double, fixedMin: Double?, fixedMax: Double?): AxisScale {
            val lo = if (dataMin > 0) dataMin else 1.0
            val hi = if (dataMax > 0) dataMax else lo * base
            val min = fixedMin?.takeIf { it > 0 } ?: base.pow(floor(ln(lo) / ln(base) + 1e-9))
            val max = fixedMax?.takeIf { it > min } ?: base.pow(ceil(ln(hi) / ln(base) - 1e-9)).let { if (it <= min) min * base else it }
            return AxisScale(min, max, base, base)
        }

        /** 1, 2, 5 × 10^n dizisinden [raw]'dan küçük olmayan ilk değer. */
        fun nice(raw: Double): Double {
            if (raw <= 0.0 || !raw.isFinite()) return 1.0
            val exp = floor(log10(raw))
            val base = 10.0.pow(exp)
            val f = raw / base
            val step = when {
                f <= 1.0 + 1e-9 -> 1.0
                f <= 2.0 + 1e-9 -> 2.0
                f <= 5.0 + 1e-9 -> 5.0
                else -> 10.0
            }
            return clean(step * base)
        }

        /** Kayan nokta artıklarını temizler (0.30000000000000004 → 0.3). */
        fun clean(v: Double): Double {
            if (v == 0.0 || !v.isFinite()) return v
            val digits = 12 - ceil(log10(abs(v))).toInt()
            if (digits <= 0) return v
            val f = 10.0.pow(digits.coerceAtMost(300))
            return Math.round(v * f) / f
        }
    }
}
