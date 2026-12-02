package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Lang
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DateFormatSymbols
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/** Biçimlenmiş değer: görünen yazı ve biçimin istediği renk ("[Red]" gibi), yoksa null. */
class Formatted(val text: String, val color: Int?)

/**
 * Excel sayı biçimleri ("#,##0.00 ₺", "0%", "dd.mm.yyyy", "[h]:mm", "# ?/?", "0.00E+00", koşullu bölümler…).
 * Biçim kodu bir kez çözülüp saklanır. Ondalık ve binlik ayırıcılar uygulamanın diline göredir; ay ve gün adları
 * biçimdeki dil koduna ([$-409] gibi), yoksa uygulamanın diline göre.
 */
object NumberFormat {

    /** Excel'in hazır biçimleri (numFmtId). */
    fun builtin(id: Int): String? {
        val tr = Lang.app == AppLanguage.Turkish
        return when (id) {
            0 -> "General"
            1 -> "0"
            2 -> "0.00"
            3 -> "#,##0"
            4 -> "#,##0.00"
            5 -> if (tr) "#,##0 \"₺\";-#,##0 \"₺\"" else "\"$\"#,##0_);(\"$\"#,##0)"
            6 -> if (tr) "#,##0 \"₺\";[Red]-#,##0 \"₺\"" else "\"$\"#,##0_);[Red](\"$\"#,##0)"
            7 -> if (tr) "#,##0.00 \"₺\";-#,##0.00 \"₺\"" else "\"$\"#,##0.00_);(\"$\"#,##0.00)"
            8 -> if (tr) "#,##0.00 \"₺\";[Red]-#,##0.00 \"₺\"" else "\"$\"#,##0.00_);[Red](\"$\"#,##0.00)"
            9 -> "0%"
            10 -> "0.00%"
            11 -> "0.00E+00"
            12 -> "# ?/?"
            13 -> "# ??/??"
            14 -> if (tr) "dd.mm.yyyy" else "m/d/yyyy"
            15 -> "d-mmm-yy"
            16 -> "d-mmm"
            17 -> "mmm-yy"
            18 -> "h:mm AM/PM"
            19 -> "h:mm:ss AM/PM"
            20 -> "h:mm"
            21 -> "h:mm:ss"
            22 -> if (tr) "dd.mm.yyyy hh:mm" else "m/d/yyyy h:mm"
            in 27..36, in 50..58 -> if (tr) "dd.mm.yyyy" else "m/d/yyyy"
            37 -> "#,##0_);(#,##0)"
            38 -> "#,##0_);[Red](#,##0)"
            39 -> "#,##0.00_);(#,##0.00)"
            40 -> "#,##0.00_);[Red](#,##0.00)"
            41 -> "_(* #,##0_);_(* (#,##0);_(* \"-\"_);_(@_)"
            42 -> if (tr) "_-* #,##0 \"₺\"_-;-* #,##0 \"₺\"_-;_-* \"-\" \"₺\"_-;_-@_-" else "_(\"$\"* #,##0_);_(\"$\"* (#,##0);_(\"$\"* \"-\"_);_(@_)"
            43 -> "_(* #,##0.00_);_(* (#,##0.00);_(* \"-\"??_);_(@_)"
            44 -> if (tr) "_-* #,##0.00 \"₺\"_-;-* #,##0.00 \"₺\"_-;_-* \"-\"?? \"₺\"_-;_-@_-" else "_(\"$\"* #,##0.00_);_(\"$\"* (#,##0.00);_(\"$\"* \"-\"??_);_(@_)"
            45 -> "mm:ss"
            46 -> "[h]:mm:ss"
            47 -> "mm:ss.0"
            48 -> "##0.0E+0"
            49 -> "@"
            else -> null
        }
    }

    /** Sayıyı [code] biçimiyle yazar; [date1904] tarih sisteminin 1904'ten başladığını söyler. */
    fun format(value: Double, code: String?, date1904: Boolean = false): Formatted {
        if (value.isNaN()) return Formatted("#NUM!", null)
        if (value.isInfinite()) return Formatted("#DIV/0!", null)
        val compiled = compile(code)
        val (section, negativeHandled) = compiled.pick(value)
        val shown = if (negativeHandled) abs(value) else value
        val sep = Separators.current()
        val text = try {
            section.render(shown, date1904, sep)
        } catch (e: RuntimeException) {
            general(value)
        }
        return Formatted(text, section.color)
    }

    /** Yazı değeri: biçimin dördüncü bölümü ya da "@" içeren tek bölüm uygulanır. */
    fun formatText(text: String, code: String?): Formatted {
        val compiled = compile(code)
        val section = compiled.textSection ?: return Formatted(text, null)
        return Formatted(section.renderText(text), section.color)
    }

    /** Biçim tarih/saat gösteriyor mu (gün sayısı tarih olarak yorumlanmalı mı). */
    fun isDate(code: String?): Boolean = compile(code).sections.firstOrNull()?.kind == Kind.Date

    /** Biçimsiz ("Genel") sayı: en çok 10 anlamlı basamak; çok büyük ve çok küçük sayılar üslü. */
    fun general(value: Double): String = general(value, Separators.current())

    /**
     * Dar sütundaki "Genel" sayı: en çok [digits] anlamlı basamak; tam sayı kısmı sığmayacak kadar büyük ya da çok
     * küçük sayılar üslü.
     */
    fun generalDigits(value: Double, digits: Int): String {
        val sep = Separators.current()
        if (value == 0.0 || value.isNaN()) return "0"
        val a = abs(value)
        val intDigits = if (a >= 1) floor(log10(a)).toInt() + 1 else 1
        val text = if (intDigits > digits || a < 1e-4) {
            val exp = floor(log10(a)).toInt()
            val keep = (digits - 5).coerceAtLeast(0)
            var mantissa = BigDecimal(value / 10.0.pow(exp)).setScale(keep, RoundingMode.HALF_UP)
            var e = exp
            if (mantissa.abs() >= BigDecimal.TEN) {
                mantissa = mantissa.divide(BigDecimal.TEN).setScale(keep, RoundingMode.HALF_UP)
                e++
            }
            mantissa.stripTrailingZeros().toPlainString() + "E" + (if (e < 0) "-" else "+") + abs(e).toString().padStart(2, '0')
        } else {
            BigDecimal(value).setScale((digits - intDigits).coerceAtLeast(0), RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        return if (sep.decimal != '.') text.replace('.', sep.decimal) else text
    }

    private fun general(value: Double, sep: Separators): String {
        if (value == 0.0 || value.isNaN()) return "0"
        val a = abs(value)
        val text = if (a >= 1e11 || a < 1e-9) {
            var exp = floor(log10(a)).toInt()
            var mantissa = BigDecimal(value / 10.0.pow(exp)).setScale(5, RoundingMode.HALF_UP)
            if (mantissa.abs() >= BigDecimal.TEN) {
                mantissa = mantissa.divide(BigDecimal.TEN).setScale(5, RoundingMode.HALF_UP)
                exp++
            }
            mantissa.stripTrailingZeros().toPlainString() + "E" + (if (exp < 0) "-" else "+") + abs(exp).toString().padStart(2, '0')
        } else if (value == floor(value) && a < 1e15) {
            value.toLong().toString()
        } else {
            BigDecimal(value).round(MathContext(10)).stripTrailingZeros().toPlainString()
        }
        return if (sep.decimal != '.') text.replace('.', sep.decimal) else text
    }

    private val cache = ConcurrentHashMap<String, Compiled>()

    private fun compile(code: String?): Compiled {
        val key = code?.trim().orEmpty()
        cache[key]?.let { return it }
        val built = try {
            Compiled.parse(key)
        } catch (e: RuntimeException) {
            Compiled.GENERAL
        }
        if (cache.size > 4096) cache.clear()
        cache[key] = built
        return built
    }

    /** Uygulamanın diline göre ayırıcılar. */
    private class Separators(val decimal: Char, val group: Char, val locale: Locale) {
        companion object {
            private val TR = Separators(',', '.', Locale.forLanguageTag("tr"))
            private val EN = Separators('.', ',', Locale.US)
            fun current(): Separators = if (Lang.app == AppLanguage.Turkish) TR else EN
        }
    }

    private enum class Kind { General, Number, Date, Text }

    private sealed class Tok {
        class Lit(val text: String) : Tok()
        class Digit(val ch: Char) : Tok()
        object Point : Tok()
        object Comma : Tok()
        object Percent : Tok()
        class Exp(val plus: Boolean) : Tok()
        object Slash : Tok()
        object At : Tok()
        object General : Tok()
        class Date(val token: String) : Tok()
    }

    private class Condition(val op: String, val value: Double) {
        fun test(v: Double): Boolean = when (op) {
            "<" -> v < value
            "<=" -> v <= value
            ">" -> v > value
            ">=" -> v >= value
            "=" -> v == value
            "<>" -> v != value
            else -> false
        }
    }

    private class Section(val toks: List<Tok>, val color: Int?, val condition: Condition?, val locale: Locale?) {
        val kind: Kind = when {
            toks.any { it is Tok.Date } -> Kind.Date
            toks.any { it is Tok.General } -> Kind.General
            toks.any { it is Tok.Digit } -> Kind.Number
            toks.any { it is Tok.At } -> Kind.Text
            else -> Kind.Number
        }

        fun render(v: Double, date1904: Boolean, sep: Separators): String = when (kind) {
            Kind.General, Kind.Text -> around { general(v, sep) }
            Kind.Date -> date(v, date1904, sep)
            Kind.Number -> if (toks.none { it is Tok.Digit }) literals() else number(v, sep)
        }

        fun renderText(text: String): String {
            val sb = StringBuilder()
            for (t in toks) when (t) {
                is Tok.At -> sb.append(text)
                is Tok.Lit -> sb.append(t.text)
                else -> Unit
            }
            return sb.toString()
        }

        private fun literals(): String {
            val sb = StringBuilder()
            for (t in toks) when (t) {
                is Tok.Lit -> sb.append(t.text)
                Tok.Percent -> sb.append('%')
                else -> Unit
            }
            return sb.toString()
        }

        private fun around(body: () -> String): String {
            if (toks.size == 1) return body()
            val sb = StringBuilder()
            var done = false
            for (t in toks) when (t) {
                is Tok.General, is Tok.At -> if (!done) { sb.append(body()); done = true }
                is Tok.Lit -> sb.append(t.text)
                else -> Unit
            }
            return sb.toString()
        }

        private fun number(value: Double, sep: Separators): String {
            var v = value
            repeat(toks.count { it === Tok.Percent }) { v *= 100 }
            if (toks.any { it is Tok.Exp }) return scientific(v, sep)
            if (toks.any { it === Tok.Slash } && toks.none { it === Tok.Point }) return fraction(v)
            val point = toks.indexOfFirst { it === Tok.Point }
            val intToks = if (point >= 0) toks.subList(0, point) else toks
            val fracToks = if (point >= 0) toks.subList(point + 1, toks.size) else emptyList()
            val digitIdx = intToks.indices.filter { intToks[it] is Tok.Digit }
            var grouping = false
            var scale = 0
            for ((k, t) in intToks.withIndex()) {
                if (t !== Tok.Comma) continue
                val before = digitIdx.any { it < k }
                val after = digitIdx.any { it > k }
                if (before && after) grouping = true else if (before) scale++
            }
            val fracDigitIdx = fracToks.indices.filter { fracToks[it] is Tok.Digit }
            if (fracDigitIdx.isNotEmpty()) scale += fracToks.indices.count { fracToks[it] === Tok.Comma && it > fracDigitIdx.last() }
            repeat(scale) { v /= 1000 }
            val decimals = fracDigitIdx.size
            val rounded = BigDecimal(v).round(MathContext(15)).setScale(decimals, RoundingMode.HALF_UP).abs()
            val plain = rounded.toPlainString()
            var intDigits = plain.substringBefore('.')
            val fracDigits = if (decimals > 0) plain.substringAfter('.', "").padEnd(decimals, '0') else ""
            val zeroPlaceholders = digitIdx.count { (intToks[it] as Tok.Digit).ch == '0' }
            if (intDigits == "0" && zeroPlaceholders == 0) intDigits = ""
            val sb = StringBuilder()
            if (digitIdx.isEmpty()) {
                for (t in intToks) if (t is Tok.Lit) sb.append(t.text) else if (t === Tok.Percent) sb.append('%')
            } else if (grouping) {
                val padded = intDigits.padStart(zeroPlaceholders, '0')
                val grouped = StringBuilder()
                for ((k, ch) in padded.withIndex()) {
                    if (k > 0 && (padded.length - k) % 3 == 0) grouped.append(sep.group)
                    grouped.append(ch)
                }
                for ((k, t) in intToks.withIndex()) {
                    when {
                        k == digitIdx.first() -> sb.append(grouped)
                        t is Tok.Lit -> sb.append(t.text)
                        t === Tok.Percent -> sb.append('%')
                    }
                }
            } else {
                val parts = arrayOfNulls<String>(intToks.size)
                var remaining = intDigits
                for ((n, k) in digitIdx.withIndex().reversed()) {
                    val ch = (intToks[k] as Tok.Digit).ch
                    parts[k] = when {
                        n == 0 -> remaining.ifEmpty { empty(ch) }.also { remaining = "" }
                        remaining.isNotEmpty() -> remaining.last().toString().also { remaining = remaining.dropLast(1) }
                        else -> empty(ch)
                    }
                }
                for ((k, t) in intToks.withIndex()) {
                    when (t) {
                        is Tok.Digit -> sb.append(parts[k])
                        is Tok.Lit -> sb.append(t.text)
                        Tok.Percent -> sb.append('%')
                        else -> Unit
                    }
                }
            }
            if (point >= 0) {
                val fracOut = arrayOfNulls<String>(fracToks.size)
                var trailing = true
                for ((n, k) in fracDigitIdx.withIndex().reversed()) {
                    val ch = (fracToks[k] as Tok.Digit).ch
                    val d = fracDigits[n]
                    fracOut[k] = if (trailing && d == '0') {
                        when (ch) {
                            '0' -> "0".also { trailing = false }
                            '?' -> " "
                            else -> ""
                        }
                    } else {
                        trailing = false
                        d.toString()
                    }
                }
                sb.append(sep.decimal)
                for ((k, t) in fracToks.withIndex()) {
                    when (t) {
                        is Tok.Digit -> sb.append(fracOut[k])
                        is Tok.Lit -> sb.append(t.text)
                        Tok.Percent -> sb.append('%')
                        else -> Unit
                    }
                }
            }
            return sb.toString()
        }

        private fun empty(ch: Char): String = when (ch) {
            '0' -> "0"
            '?' -> " "
            else -> ""
        }

        private fun scientific(v: Double, sep: Separators): String {
            val e = toks.indexOfFirst { it is Tok.Exp }
            val mantissaToks = toks.subList(0, e)
            val expToks = toks.subList(e + 1, toks.size)
            val point = mantissaToks.indexOfFirst { it === Tok.Point }
            val intCount = (if (point >= 0) mantissaToks.subList(0, point) else mantissaToks).count { it is Tok.Digit }.coerceAtLeast(1)
            val decimals = if (point >= 0) mantissaToks.subList(point + 1, mantissaToks.size).count { it is Tok.Digit } else 0
            val a = abs(v)
            var exp = if (a == 0.0) 0 else floor(log10(a)).toInt()
            if (intCount > 1 && a != 0.0) exp = Math.floorDiv(exp, intCount) * intCount
            var mantissa = BigDecimal(a / 10.0.pow(exp)).round(MathContext(15)).setScale(decimals, RoundingMode.HALF_UP)
            val limit = if (intCount > 1) BigDecimal.TEN.pow(intCount) else BigDecimal.TEN
            if (mantissa >= limit) {
                exp += if (intCount > 1) intCount else 1
                mantissa = BigDecimal(a / 10.0.pow(exp)).setScale(decimals, RoundingMode.HALF_UP)
            }
            val plus = (toks[e] as Tok.Exp).plus
            val expDigits = expToks.count { it is Tok.Digit }.coerceAtLeast(1)
            val sign = if (exp < 0) "-" else if (plus) "+" else ""
            val prefix = StringBuilder()
            for (t in mantissaToks.takeWhile { it !is Tok.Digit }) if (t is Tok.Lit) prefix.append(t.text)
            val suffix = StringBuilder()
            for (t in expToks) if (t is Tok.Lit) suffix.append(t.text)
            val m = mantissa.toPlainString().replace('.', sep.decimal)
            return prefix.toString() + m + "E" + sign + abs(exp).toString().padStart(expDigits, '0') + suffix
        }

        private fun fraction(v: Double): String {
            val slash = toks.indexOfFirst { it === Tok.Slash }
            val denomDigits = toks.subList(slash + 1, toks.size).takeWhile { it is Tok.Digit }.joinToString("") { (it as Tok.Digit).ch.toString() }
            val fixed = if (denomDigits.firstOrNull() in '1'..'9') denomDigits.toIntOrNull() else null
            val maxDen = fixed ?: (10.0.pow(denomDigits.length.coerceIn(1, 4)).toInt() - 1)
            val before = toks.subList(0, slash)
            val numEnd = before.indexOfLast { it is Tok.Digit }
            var numStart = numEnd
            while (numStart > 0 && before[numStart - 1] is Tok.Digit) numStart--
            val hasWhole = numStart > 0 && before.subList(0, numStart).any { it is Tok.Digit }
            val a = abs(v)
            val whole = if (hasWhole) floor(a).toLong() else 0L
            val rest = a - whole
            var bestNum = 0L
            var bestDen = 1L
            if (fixed != null && fixed > 0) {
                bestDen = fixed.toLong()
                bestNum = (rest * fixed).roundToLong()
            } else {
                var bestErr = Double.MAX_VALUE
                for (d in 1..maxDen.coerceAtLeast(1)) {
                    val n = (rest * d).roundToLong()
                    val err = abs(rest - n.toDouble() / d)
                    if (err < bestErr - 1e-12) {
                        bestErr = err
                        bestNum = n
                        bestDen = d.toLong()
                    }
                }
            }
            var w = whole
            if (bestNum == bestDen && hasWhole) {
                w++
                bestNum = 0
            }
            val body = when {
                hasWhole && bestNum == 0L -> w.toString()
                hasWhole && w == 0L -> "$bestNum/$bestDen"
                hasWhole -> "$w $bestNum/$bestDen"
                else -> "$bestNum/$bestDen"
            }
            val prefix = toks.takeWhile { it !is Tok.Digit }.filterIsInstance<Tok.Lit>().joinToString("") { it.text }
            val denomEnd = (slash + 1 until toks.size).firstOrNull { toks[it] !is Tok.Digit } ?: toks.size
            val suffix = toks.subList(denomEnd, toks.size).filterIsInstance<Tok.Lit>().joinToString("") { it.text }
            return prefix + body + suffix
        }

        private class Parts(
            val year: Int, val month: Int, val day: Int, val weekday: Int,
            val hour: Int, val minute: Int, val second: Int, val fraction: Long,
            val totalHours: Long, val totalMinutes: Long, val totalSeconds: Long,
        )

        private fun date(serial: Double, date1904: Boolean, sep: Separators): String {
            if (serial < 0 || serial > 2_958_465.99999) return "#".repeat(8)
            var fracDigits = 0
            for ((k, t) in toks.withIndex()) {
                if (t !== Tok.Point || k == 0) continue
                val prev = toks.subList(0, k).lastOrNull { it is Tok.Date } as? Tok.Date ?: continue
                if (prev.token.startsWith("s") || prev.token == "[s]") fracDigits = toks.subList(k + 1, toks.size).takeWhile { it is Tok.Digit }.size
            }
            val unit = 10.0.pow(fracDigits).toLong()
            val totalUnits = (serial * 86_400 * unit).roundToLong()
            val totalSeconds = totalUnits / unit
            val days = totalSeconds / 86_400
            val secOfDay = totalSeconds % 86_400
            val ymd = civil(days, date1904)
            val p = Parts(
                year = ymd[0], month = ymd[1], day = ymd[2], weekday = ymd[3],
                hour = (secOfDay / 3600).toInt(), minute = (secOfDay % 3600 / 60).toInt(), second = (secOfDay % 60).toInt(),
                fraction = totalUnits % unit,
                totalHours = totalSeconds / 3600, totalMinutes = totalSeconds / 60, totalSeconds = totalSeconds,
            )
            val twelve = toks.any { it is Tok.Date && (it.token == "AM/PM" || it.token == "A/P") }
            val dateIdx = toks.indices.filter { toks[it] is Tok.Date }
            val symbols = DateFormatSymbols.getInstance(locale ?: sep.locale)
            val sb = StringBuilder()
            var k = 0
            while (k < toks.size) {
                when (val t = toks[k]) {
                    is Tok.Lit -> sb.append(t.text)
                    is Tok.Date -> sb.append(part(t.token, k, dateIdx, p, twelve, symbols))
                    is Tok.Point -> {
                        val zeros = toks.subList(k + 1, toks.size).takeWhile { it is Tok.Digit }.size
                        if (zeros > 0 && fracDigits > 0) {
                            sb.append(sep.decimal)
                            sb.append(p.fraction.toString().padStart(fracDigits, '0').take(zeros))
                            k += zeros
                        } else {
                            sb.append('.')
                        }
                    }
                    is Tok.Digit -> sb.append(t.ch)
                    is Tok.Comma -> sb.append(',')
                    is Tok.Slash -> sb.append('/')
                    is Tok.Percent -> sb.append('%')
                    else -> Unit
                }
                k++
            }
            return sb.toString()
        }

        private fun part(token: String, k: Int, dateIdx: List<Int>, p: Parts, twelve: Boolean, symbols: DateFormatSymbols): String {
            fun two(n: Int) = n.toString().padStart(2, '0')
            return when {
                token.startsWith("[h") -> p.totalHours.toString().padStart(token.length - 2, '0')
                token.startsWith("[m") -> p.totalMinutes.toString().padStart(token.length - 2, '0')
                token.startsWith("[s") -> p.totalSeconds.toString().padStart(token.length - 2, '0')
                token == "AM/PM" -> if (p.hour < 12) symbols.amPmStrings[0] else symbols.amPmStrings[1]
                token == "A/P" -> if (p.hour < 12) "A" else "P"
                token.startsWith("y") || token.startsWith("e") -> if (token.length <= 2 && token[0] == 'y') two(p.year % 100) else p.year.toString()
                token.startsWith("d") -> when (token.length) {
                    1 -> p.day.toString()
                    2 -> two(p.day)
                    3 -> symbols.shortWeekdays[p.weekday + 1]
                    else -> symbols.weekdays[p.weekday + 1]
                }
                token.startsWith("h") -> {
                    val h = if (twelve) (if (p.hour % 12 == 0) 12 else p.hour % 12) else p.hour
                    if (token.length >= 2) two(h) else h.toString()
                }
                token.startsWith("s") -> if (token.length >= 2) two(p.second) else p.second.toString()
                token.startsWith("m") -> {
                    val pos = dateIdx.indexOf(k)
                    val prev = dateIdx.getOrNull(pos - 1)?.let { (toks[it] as Tok.Date).token }
                    val next = dateIdx.getOrNull(pos + 1)?.let { (toks[it] as Tok.Date).token }
                    val minute = token.length <= 2 &&
                        (prev != null && (prev.startsWith("h") || prev.startsWith("[h")) || next != null && (next.startsWith("s") || next.startsWith("[s")))
                    when {
                        minute -> if (token.length == 2) two(p.minute) else p.minute.toString()
                        token.length == 1 -> p.month.toString()
                        token.length == 2 -> two(p.month)
                        token.length == 3 -> symbols.shortMonths[p.month - 1].trimEnd('.')
                        token.length == 5 -> symbols.months[p.month - 1].take(1)
                        else -> symbols.months[p.month - 1]
                    }
                }
                else -> token
            }
        }
    }

    private class Compiled(val sections: List<Section>) {
        val textSection: Section? = when {
            sections.size >= 4 -> sections[3]
            sections.any { it.kind == Kind.Text } -> sections.first { it.kind == Kind.Text }
            else -> null
        }

        /** Sayı için bölüm ve eksi işaretinin bölümce karşılanıp karşılanmadığı. */
        fun pick(v: Double): Pair<Section, Boolean> {
            val numeric = sections.filter { it.kind != Kind.Text }.ifEmpty { listOf(GENERAL_SECTION) }
            if (numeric.any { it.condition != null }) {
                for ((i, s) in numeric.withIndex()) {
                    val c = s.condition
                    if (c != null && c.test(v)) return s to (i > 0 || c.value <= 0 && c.op.startsWith("<"))
                    if (c == null) return s to (v < 0 && i > 0)
                }
                return numeric.last() to (v < 0)
            }
            return when {
                v < 0 && numeric.size >= 2 -> numeric[1] to true
                v == 0.0 && numeric.size >= 3 -> numeric[2] to true
                else -> numeric[0] to false
            }.let { (s, handled) ->
                if (!handled && v < 0 && s.kind != Kind.Date) Section(listOf(Tok.Lit("-")) + s.toks, s.color, s.condition, s.locale) to true else s to handled
            }
        }

        companion object {
            val GENERAL_SECTION = Section(listOf(Tok.General), null, null, null)
            val GENERAL = Compiled(listOf(GENERAL_SECTION))

            fun parse(code: String): Compiled {
                if (code.isEmpty() || code.equals("General", ignoreCase = true)) return GENERAL
                return Compiled(split(code).map { parseSection(it) })
            }

            private fun split(code: String): List<String> {
                val out = ArrayList<String>()
                val sb = StringBuilder()
                var i = 0
                while (i < code.length) {
                    val c = code[i]
                    when {
                        c == '"' -> {
                            val end = code.indexOf('"', i + 1).let { if (it < 0) code.length - 1 else it }
                            sb.append(code, i, end + 1)
                            i = end
                        }
                        c == '[' -> {
                            val end = code.indexOf(']', i + 1).let { if (it < 0) code.length - 1 else it }
                            sb.append(code, i, end + 1)
                            i = end
                        }
                        (c == '\\' || c == '_' || c == '*') && i + 1 < code.length -> {
                            sb.append(c).append(code[i + 1])
                            i++
                        }
                        c == ';' -> {
                            out += sb.toString()
                            sb.clear()
                        }
                        else -> sb.append(c)
                    }
                    i++
                }
                out += sb.toString()
                return out
            }

            private fun parseSection(code: String): Section {
                val toks = ArrayList<Tok>()
                var color: Int? = null
                var condition: Condition? = null
                var locale: Locale? = null
                var i = 0
                fun lit(text: String) {
                    val last = toks.lastOrNull()
                    if (last is Tok.Lit) toks[toks.size - 1] = Tok.Lit(last.text + text) else toks += Tok.Lit(text)
                }
                while (i < code.length) {
                    val c = code[i]
                    when {
                        c == '"' -> {
                            val end = code.indexOf('"', i + 1).let { if (it < 0) code.length else it }
                            lit(code.substring(i + 1, end))
                            i = end
                        }
                        c == '\\' && i + 1 < code.length -> {
                            lit(code[i + 1].toString())
                            i++
                        }
                        c == '_' && i + 1 < code.length -> {
                            lit(" ")
                            i++
                        }
                        c == '*' && i + 1 < code.length -> i++
                        c == '[' -> {
                            val end = code.indexOf(']', i + 1).let { if (it < 0) code.length else it }
                            val inner = code.substring(i + 1, end)
                            val lower = inner.lowercase()
                            when {
                                lower.isNotEmpty() && lower.all { it == 'h' } -> toks += Tok.Date("[" + lower)
                                lower.isNotEmpty() && lower.all { it == 'm' } -> toks += Tok.Date("[" + lower)
                                lower.isNotEmpty() && lower.all { it == 's' } -> toks += Tok.Date("[" + lower)
                                inner.startsWith("$") -> {
                                    val symbol = inner.substring(1).substringBefore('-')
                                    val lcid = inner.substringAfter('-', "").toIntOrNull(16)
                                    if (symbol.isNotEmpty()) lit(symbol)
                                    if (lcid != null) {
                                        when (lcid and 0xFFFF) {
                                            0xF800 -> toks += longDate()
                                            0xF400 -> toks += longTime()
                                            else -> locale = localeOf(lcid and 0xFFFF)
                                        }
                                    }
                                }
                                lower in COLORS -> color = COLORS[lower]
                                lower.startsWith("color") -> color = lower.removePrefix("color").trim().toIntOrNull()?.let { IndexedColors.get(it + 7) }
                                inner.isNotEmpty() && inner[0] in "<>=" -> {
                                    val op = inner.takeWhile { it in "<>=" }
                                    inner.substring(op.length).trim().parseDoubleOrNull()?.let { condition = Condition(op, it) }
                                }
                                else -> Unit
                            }
                            i = end
                        }
                        code.regionMatches(i, "General", 0, 7, ignoreCase = true) -> {
                            toks += Tok.General
                            i += 6
                        }
                        code.regionMatches(i, "AM/PM", 0, 5, ignoreCase = true) -> {
                            toks += Tok.Date("AM/PM")
                            i += 4
                        }
                        code.regionMatches(i, "A/P", 0, 3, ignoreCase = true) -> {
                            toks += Tok.Date("A/P")
                            i += 2
                        }
                        (c == 'E' || c == 'e') && i + 1 < code.length && (code[i + 1] == '+' || code[i + 1] == '-') && toks.any { it is Tok.Digit } -> {
                            toks += Tok.Exp(code[i + 1] == '+')
                            i++
                        }
                        c == '0' || c == '#' || c == '?' -> toks += Tok.Digit(c)
                        c in '1'..'9' && toks.lastOrNull() === Tok.Slash || c in '1'..'9' && toks.lastOrNull() is Tok.Digit && toks.contains(Tok.Slash) -> toks += Tok.Digit(c)
                        c == '.' -> toks += Tok.Point
                        c == ',' -> toks += Tok.Comma
                        c == '%' -> toks += Tok.Percent
                        c == '/' -> if (toks.any { it is Tok.Digit } && toks.none { it is Tok.Date }) toks += Tok.Slash else lit("/")
                        c == '@' -> toks += Tok.At
                        c.lowercaseChar() in "ymdhse" && !(c.lowercaseChar() == 'e' && toks.none { it is Tok.Date }) -> {
                            var j = i
                            while (j < code.length && code[j].lowercaseChar() == c.lowercaseChar()) j++
                            toks += Tok.Date(code.substring(i, j).lowercase())
                            i = j - 1
                        }
                        c == 'g' || c == 'G' || c == 'b' || c == 'B' -> Unit
                        else -> lit(c.toString())
                    }
                    i++
                }
                return Section(toks, color, condition, locale)
            }

            private fun longDate(): List<Tok> =
                if (Lang.app == AppLanguage.Turkish) listOf(Tok.Date("d"), Tok.Lit(" "), Tok.Date("mmmm"), Tok.Lit(" "), Tok.Date("yyyy"), Tok.Lit(" "), Tok.Date("dddd"))
                else listOf(Tok.Date("dddd"), Tok.Lit(", "), Tok.Date("mmmm"), Tok.Lit(" "), Tok.Date("d"), Tok.Lit(", "), Tok.Date("yyyy"))

            private fun longTime(): List<Tok> =
                if (Lang.app == AppLanguage.Turkish) listOf(Tok.Date("hh"), Tok.Lit(":"), Tok.Date("mm"), Tok.Lit(":"), Tok.Date("ss"))
                else listOf(Tok.Date("h"), Tok.Lit(":"), Tok.Date("mm"), Tok.Lit(":"), Tok.Date("ss"), Tok.Lit(" "), Tok.Date("AM/PM"))

            private val COLORS = mapOf(
                "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt(), "red" to 0xFFFF0000.toInt(),
                "green" to 0xFF00FF00.toInt(), "blue" to 0xFF0000FF.toInt(), "yellow" to 0xFFFFFF00.toInt(),
                "magenta" to 0xFFFF00FF.toInt(), "cyan" to 0xFF00FFFF.toInt(),
            )

            /** Windows dil kodu (LCID) → yerel ayar; ay ve gün adları için. */
            private fun localeOf(lcid: Int): Locale? = when (lcid and 0x3FF) {
                0 -> null
                0x1F -> Locale.forLanguageTag("tr")
                0x09 -> if (lcid == 0x0809) Locale.UK else Locale.US
                0x07 -> Locale.GERMAN
                0x0C -> Locale.FRENCH
                0x10 -> Locale.ITALIAN
                0x0A -> Locale.forLanguageTag("es")
                0x19 -> Locale.forLanguageTag("ru")
                0x11 -> Locale.JAPANESE
                0x04 -> Locale.CHINESE
                0x12 -> Locale.KOREAN
                0x13 -> Locale.forLanguageTag("nl")
                0x16 -> Locale.forLanguageTag("pt")
                0x15 -> Locale.forLanguageTag("pl")
                0x01 -> Locale.forLanguageTag("ar")
                0x08 -> Locale.forLanguageTag("el")
                0x0E -> Locale.forLanguageTag("hu")
                0x05 -> Locale.forLanguageTag("cs")
                0x1D -> Locale.forLanguageTag("sv")
                0x14 -> Locale.forLanguageTag("nb")
                0x06 -> Locale.forLanguageTag("da")
                0x0B -> Locale.forLanguageTag("fi")
                0x22 -> Locale.forLanguageTag("uk")
                0x29 -> Locale.forLanguageTag("fa")
                0x0D -> Locale.forLanguageTag("he")
                0x2C -> Locale.forLanguageTag("az")
                else -> null
            }
        }
    }

    /**
     * Excel gün sayısından yıl, ay, gün ve haftanın günü (0 pazar). 1900 sisteminde 60. gün olmayan 29 Şubat 1900'dür
     * (Lotus uyumluluğu); 0. gün 0 Ocak 1900 gösterilir.
     */
    internal fun civil(days: Long, date1904: Boolean): IntArray {
        if (!date1904) {
            if (days == 0L) return intArrayOf(1900, 1, 0, 6)
            if (days == 60L) return intArrayOf(1900, 2, 29, 3)
        }
        val epochDay = if (date1904) days - 24107L else if (days < 60) days - 25568L else days - 25569L
        val z = epochDay + 719468L
        val era = Math.floorDiv(z, 146097L)
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        val weekday = Math.floorMod(epochDay + 4, 7L).toInt()
        return intArrayOf(y, m, d, weekday)
    }
}

/** Excel'in 64 renklik eski paleti (0-7 temel renklerin tekrarı, 8-63 varsayılan palet). */
object IndexedColors {
    private val PALETTE: IntArray = intArrayOf(
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
        0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
        0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
        0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
        0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
        0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
    ).let { arr -> IntArray(arr.size) { arr[it] or -0x1000000 } }

    /** [index] renk; [custom] dosyanın kendi paleti (varsa). 64 yazı, 65 arka plan rengidir. */
    fun get(index: Int, custom: IntArray? = null): Int? {
        if (custom != null && index in custom.indices) return custom[index]
        return when (index) {
            64 -> -0x1000000
            65 -> -1
            else -> PALETTE.getOrNull(index)
        }
    }
}
