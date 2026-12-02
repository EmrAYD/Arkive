package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Argb
import kotlin.math.abs
import kotlin.math.roundToInt

/** Excel renkleri: tema sırası, açma/koyulaştırma (tint) ve eski palet. Renkler 0xAARRGGBB. */
object SheetColors {

    /** Excel'in tema rengi sırası: 0 açık arka plan, 1 koyu yazı, 2-3 ikincil, 4-9 vurgu, 10-11 bağlantı. */
    private val THEME_ORDER = listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")

    /** Temanın renkleri Excel sırasıyla. */
    fun themeColors(theme: Theme): IntArray = IntArray(THEME_ORDER.size) { theme.colors[THEME_ORDER[it]] ?: Theme.OFFICE.colors.getValue(THEME_ORDER[it]) }

    /** "FF112233" ya da "112233"; Excel saydamlığı yok sayar. */
    fun rgb(value: String?): Int? {
        val v = value?.trim() ?: return null
        val n = when (v.length) {
            6, 8 -> v.toLongOrNull(16)?.toInt() ?: return null
            else -> return null
        }
        return n or -0x1000000
    }

    /** Excel'in açma/koyulaştırması: [tint] -1..1; HLS parlaklığı değişir, ton korunur. */
    fun tint(color: Int, tint: Double): Int {
        if (tint == 0.0) return color
        val r = Argb.red(color) / 255.0
        val g = Argb.green(color) / 255.0
        val b = Argb.blue(color) / 255.0
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        var l = (max + min) / 2
        var h = 0.0
        var s = 0.0
        if (max != min) {
            val d = max - min
            s = if (l > 0.5) d / (2 - max - min) else d / (max + min)
            h = when (max) {
                r -> (g - b) / d + (if (g < b) 6 else 0)
                g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            } / 6
        }
        l = if (tint < 0) l * (1 + tint) else l * (1 - tint) + tint
        l = l.coerceIn(0.0, 1.0)
        fun channel(t0: Double, p: Double, q: Double): Double {
            var t = t0
            if (t < 0) t += 1
            if (t > 1) t -= 1
            return when {
                t < 1.0 / 6 -> p + (q - p) * 6 * t
                t < 0.5 -> q
                t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                else -> p
            }
        }
        val (nr, ng, nb) = if (abs(s) < 1e-9) Triple(l, l, l) else {
            val q = if (l < 0.5) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            Triple(channel(h + 1.0 / 3, p, q), channel(h, p, q), channel(h - 1.0 / 3, p, q))
        }
        fun byte(v: Double) = (v * 255).roundToInt().coerceIn(0, 255)
        return Argb.of(Argb.alpha(color), byte(nr), byte(ng), byte(nb))
    }

    /** İki rengin karışımı: [t] 0'da [a], 1'de [b]. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * k).roundToInt().coerceIn(0, 255)
        return Argb.of(ch(Argb.alpha(a), Argb.alpha(b)), ch(Argb.red(a), Argb.red(b)), ch(Argb.green(a), Argb.green(b)), ch(Argb.blue(a), Argb.blue(b)))
    }
}
