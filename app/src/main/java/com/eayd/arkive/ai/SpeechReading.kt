package com.eayd.arkive.ai

import com.eayd.arkive.i18n.AppLanguage
import java.text.Normalizer

/**
 * Seslendirmeden önce metni okunuşuna çevirir. Ses motoru sayıları, birimleri ve kısaltmaları kendi bildiği gibi
 * (çoğu zaman harf harf ya da "sıfır dokuz nokta sıfır sıfır" gibi) okumasın diye, metin insanın okuyacağı biçime
 * getirilir:
 *
 * - "1.250 TL'den" -> "bin iki yüz elli liradan", "1.250,50 TL" -> "bin iki yüz elli lira elli kuruş"
 * - "14.01.2027 saat 09.00'da" -> "on dört ocak iki bin yirmi yedi saat dokuzda"
 * - "%2,5" -> "yüzde iki buçuk", "3. kat" -> "üçüncü kat", "10-15 gün" -> "on ila on beş gün"
 * - "Dr." -> "Doktor", "vb." -> "ve benzeri", "5 km" -> "beş kilometre"
 *
 * Yalnızca ses motoruna giden metin değişir; ekranda gösterilen özet aynı kalır. Android'e bağlı değil, testlerle
 * denenir.
 */
object SpeechReading {

    fun spoken(text: String, language: AppLanguage): String = when (language) {
        AppLanguage.Turkish -> turkish(text)
        AppLanguage.English -> tidy(clean(text, turkish = false))
    }

    /** Türkçe metni okunuşuna çevirir. */
    fun turkish(text: String): String {
        var s = clean(text, turkish = true)
        s = abbreviations(s)
        s = money(s)
        s = units(s)
        s = CODE.replace(s, "$1 $2")
        s = PERCENT_BEFORE.replace(s) { " yüzde " }
        s = PERCENT_AFTER.replace(s) { " yüzde ${it.groupValues[1]}" }
        s = ORDINAL.replace(s) { ordinal(it.groupValues[1]) }
        val before = s
        s = NUMBER.replace(before) { m -> numberText(m.groupValues[1], m.groupValues[2], before, m.range.last + 1) }
        return tidy(s)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Temizlik
    // ---------------------------------------------------------------------------------------------------------

    private val SPACED_DASH = Regex("\\s+[-–—]+\\s+")
    private val MARKDOWN_LINE = Regex("(?m)^\\s*(?:#{1,6}|[-*•·])\\s+")
    private val OPEN = Regex("\\s*[(\\[]\\s*")
    private val CLOSE = Regex("\\s*[)\\]]\\s*")
    private val WORD_SLASH = Regex("(?<=\\p{L})/(?=\\p{L})")
    private val PLUS = Regex("\\+(?=\\d)")
    private val LETTER_DASH_DIGIT = Regex("(?<=\\p{L})-(?=\\d)")

    /** İşaretleri sadeleştirir: kesme ve tireler tek biçime, Markdown işaretleri ve ayraçlar duraklamaya. */
    private fun clean(text: String, turkish: Boolean): String {
        var s = Normalizer.normalize(text, Normalizer.Form.NFC)
        s = s.map { c ->
            when (c) {
                '’', '‘', '`', '´', 'ʼ', '′' -> '\''
                '‐', '‑', '‒', '–', '—', '―', '−' -> '-'
                else -> c
            }
        }.joinToString("")
        if (turkish) SPECIAL.forEach { (regex, words) -> s = regex.replace(s, words) }
        s = SPACED_DASH.replace(s, ", ")
        s = MARKDOWN_LINE.replace(s, "")
        s = s.replace("**", " ").replace("__", " ").replace("#", " ").replace("*", " ").replace("_", " ")
        s = s.replace("&", if (turkish) " ve " else " and ").replace(";", ",").replace("|", ",")
        s = OPEN.replace(s, ", ")
        s = CLOSE.replace(s, ", ")
        s = WORD_SLASH.replace(s, " ")
        if (turkish) {
            s = PLUS.replace(s, "artı ")
            s = s.replace("^", " üssü ")
            s = LETTER_DASH_DIGIT.replace(s, " ")  // "AES-256" -> "AES 256"
        }
        return s
    }

    /** Okunuşu yazılışından çok farklı olan birkaç ifade. */
    private val SPECIAL: List<Pair<Regex, String>> = listOf(
        Regex("CO[2₂]e(?![\\p{L}\\p{N}])") to "karbondioksit eşdeğeri",
        Regex("CO[2₂](?![\\p{L}\\p{N}])") to "karbondioksit",
        Regex("[µμ]g\\s*/\\s*m[³3](?![\\p{L}\\p{N}])") to "mikrogram bölü metreküp",
        Regex("mg\\s*/\\s*m[³3](?![\\p{L}\\p{N}])") to "miligram bölü metreküp",
        Regex("km\\s*/\\s*(?:sa|h)(?![\\p{L}\\p{N}])") to "kilometre bölü saat",
    )

    private val SPACES = Regex("[ \\t\\u00A0]+")
    private val COMMAS = Regex("\\s*,(?:\\s*,)+")
    private val COMMA_BEFORE_END = Regex("\\s*,\\s*(?=[.!?…:]|$)")
    private val SPACE_BEFORE_MARK = Regex("\\s+(?=[,.!?…:])")

    private fun tidy(text: String): String {
        var s = SPACES.replace(text, " ")
        s = COMMAS.replace(s, ",")
        s = COMMA_BEFORE_END.replace(s, "")
        s = SPACE_BEFORE_MARK.replace(s, "")
        return s.trim().trimStart(',', ' ')
    }

    // ---------------------------------------------------------------------------------------------------------
    // Kısaltmalar, para, birimler
    // ---------------------------------------------------------------------------------------------------------

    /** Önünde harf ya da rakam olmayan yer (Java'nın \b'si Türkçe harfleri tanımaz). */
    private const val START = "(?<![\\p{L}\\p{N}])"
    private const val END = "(?![\\p{L}\\p{N}])"
    private const val SUFFIX = "(?:'(\\p{L}+))?"

    private val ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        "Prof\\.\\s*Dr\\." to "Profesör Doktor",
        "Doç\\.\\s*Dr\\." to "Doçent Doktor",
        "Op\\.\\s*Dr\\." to "Operatör Doktor",
        "Uzm\\.\\s*Dr\\." to "Uzman Doktor",
        "Dr\\.\\s*Öğr\\.\\s*Üyesi" to "Doktor Öğretim Üyesi",
        "Öğr\\.\\s*Gör\\." to "Öğretim Görevlisi",
        "Arş\\.\\s*Gör\\." to "Araştırma Görevlisi",
        "Yrd\\.\\s*Doç\\." to "Yardımcı Doçent",
        "Prof\\." to "Profesör",
        "Doç\\." to "Doçent",
        "Dr\\." to "Doktor",
        "Av\\." to "Avukat",
        "Sn\\." to "Sayın",
        "T\\.C\\." to "Türkiye Cumhuriyeti",
        "A\\.Ş\\." to "anonim şirketi",
        "Ltd\\.\\s*Şti\\." to "limited şirketi",
        "Şti\\." to "şirketi",
        "[Vv]b\\." to "ve benzeri",
        "[Vv]s\\." to "vesaire",
        "[Vv]d\\." to "ve diğerleri",
        "[Öö]rn\\." to "örneğin",
        "[Bb]kz\\." to "bakınız",
        "yy\\." to "yüzyıl",
        "Cad\\." to "Caddesi",
        "(?:Sok|Sk)\\." to "Sokak",
        "Mah\\." to "Mahallesi",
        "Apt\\." to "Apartmanı",
        "(?:Blv|Bulv)\\." to "Bulvarı",
        "No\\s*[:.]\\s*(?=\\d)" to "numara ",
        "Tel\\s*[:.]\\s*" to "telefon ",
    ).map { (pattern, words) -> Regex(START + pattern) to words }

    private fun abbreviations(text: String): String =
        ABBREVIATIONS.fold(text) { s, (regex, words) -> regex.replace(s, Regex.escapeReplacement(words)) }

    private val CURRENCY_SYMBOL = Regex("([₺$€£])\\s?(\\d[\\d.,]*)")
    private val SYMBOL_CODE = mapOf('₺' to "TL", '$' to "USD", '€' to "EUR", '£' to "GBP")

    /** "1.250,50 TL" -> lira ve kuruş. */
    private val KURUS = Regex("${START}(\\d{1,3}(?:\\.\\d{3})+|\\d+),(\\d{2})\\s?(?:TL|TRY)$SUFFIX$END")
    private val CURRENCY = Regex("${START}(TL|TRY|USD|EUR|GBP)$SUFFIX$END")
    private val CURRENCY_WORD = mapOf(
        "TL" to "lira", "TRY" to "lira", "USD" to "dolar", "EUR" to "avro", "GBP" to "sterlin",
    )

    private fun money(text: String): String {
        var s = CURRENCY_SYMBOL.replace(text) { "${it.groupValues[2]} ${SYMBOL_CODE.getValue(it.groupValues[1][0])}" }
        SYMBOL_CODE.forEach { (symbol, code) -> s = s.replace(symbol.toString(), " $code") }  // "1.250 ₺"
        s = KURUS.replace(s) { m ->
            val (whole, cents, suffix) = m.destructured
            if (cents == "00") {
                "$whole lira${harmonize("lira", suffix)}"
            } else if (whole == "0") {
                "${cents.trimStart('0')} kuruş${harmonize("kuruş", suffix)}"
            } else {
                "$whole lira ${cents.trimStart('0')} kuruş${harmonize("kuruş", suffix)}"
            }
        }
        return CURRENCY.replace(s) { m ->
            val word = CURRENCY_WORD.getValue(m.groupValues[1])
            word + harmonize(word, m.groupValues[2])
        }
    }

    private val UNIT_WORD = mapOf(
        "km" to "kilometre", "m" to "metre", "cm" to "santimetre", "mm" to "milimetre",
        "kg" to "kilogram", "g" to "gram", "gr" to "gram", "mg" to "miligram", "ton" to "ton",
        "lt" to "litre", "l" to "litre", "ml" to "mililitre",
        "m²" to "metrekare", "m2" to "metrekare", "m³" to "metreküp", "m3" to "metreküp",
        "KB" to "kilobayt", "MB" to "megabayt", "GB" to "gigabayt", "TB" to "terabayt",
        "kW" to "kilovat", "MW" to "megavat", "GW" to "gigavat",
        "kWh" to "kilovatsaat", "MWh" to "megavatsaat", "GWh" to "gigavatsaat",
        "µg" to "mikrogram", "μg" to "mikrogram", "µm" to "mikrometre",
        "°C" to "derece", "°" to "derece", "sa" to "saat", "dk" to "dakika", "sn" to "saniye", "ha" to "hektar",
        "Mbps" to "megabit", "GHz" to "gigahertz", "MHz" to "megahertz",
    )
    private val UNIT = Regex(
        "(\\d)(\\s?)(" + UNIT_WORD.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } +
            ")$SUFFIX$END",
    )

    /** Sayıdan sonra gelen birimler: "5 km" -> "5 kilometre", "16 GB'lık" -> "16 gigabaytlık". */
    private fun units(text: String): String = UNIT.replace(text) { m ->
        val word = UNIT_WORD.getValue(m.groupValues[3])
        "${m.groupValues[1]} $word${harmonize(word, m.groupValues[4])}"
    }

    /** Harf ve rakamdan oluşan kodlar ayrılır: "BİL304" -> "BİL 304", "PM2.5" -> "PM 2.5". */
    private val CODE = Regex("${START}(\\p{Lu}{1,5})(\\d)")

    private val PERCENT_BEFORE = Regex("\\s?%\\s?(?=\\d)")
    private val PERCENT_AFTER = Regex("${START}(\\d+(?:,\\d+)?)\\s?%")

    // ---------------------------------------------------------------------------------------------------------
    // Sayılar
    // ---------------------------------------------------------------------------------------------------------

    private val ONES = listOf("", "bir", "iki", "üç", "dört", "beş", "altı", "yedi", "sekiz", "dokuz")
    private val TENS = listOf("", "on", "yirmi", "otuz", "kırk", "elli", "altmış", "yetmiş", "seksen", "doksan")
    private val SCALES = listOf(
        1_000_000_000_000L to "trilyon", 1_000_000_000L to "milyar", 1_000_000L to "milyon", 1_000L to "bin",
    )
    private val MONTHS = listOf(
        "ocak", "şubat", "mart", "nisan", "mayıs", "haziran", "temmuz", "ağustos", "eylül", "ekim", "kasım", "aralık",
    )
    private val ORDINAL_WORD = mapOf(
        "sıfır" to "sıfırıncı", "bir" to "birinci", "iki" to "ikinci", "üç" to "üçüncü", "dört" to "dördüncü",
        "beş" to "beşinci", "altı" to "altıncı", "yedi" to "yedinci", "sekiz" to "sekizinci", "dokuz" to "dokuzuncu",
        "on" to "onuncu", "yirmi" to "yirminci", "otuz" to "otuzuncu", "kırk" to "kırkıncı", "elli" to "ellinci",
        "altmış" to "altmışıncı", "yetmiş" to "yetmişinci", "seksen" to "sekseninci", "doksan" to "doksanıncı",
        "yüz" to "yüzüncü", "bin" to "bininci", "milyon" to "milyonuncu", "milyar" to "milyarıncı",
        "trilyon" to "trilyonuncu",
    )

    /** Tam sayıyı sözcüklere çevirir: 1250 -> "bin iki yüz elli". "Bir yüz" ve "bir bin" denmez. */
    fun words(n: Long): String {
        if (n == 0L) return "sıfır"
        val parts = mutableListOf<String>()
        var rest = n
        for ((value, name) in SCALES) {
            if (rest >= value) {
                val count = rest / value
                rest %= value
                if (!(value == 1_000L && count == 1L)) parts += words(count)
                parts += name
            }
        }
        val hundreds = (rest / 100).toInt()
        val tens = ((rest % 100) / 10).toInt()
        val ones = (rest % 10).toInt()
        if (hundreds > 0) {
            if (hundreds > 1) parts += ONES[hundreds]
            parts += "yüz"
        }
        if (tens > 0) parts += TENS[tens]
        if (ones > 0) parts += ONES[ones]
        return parts.joinToString(" ")
    }

    /** Rakam dizisi; baştaki sıfırlar tek tek okunur ("0047" -> "sıfır sıfır kırk yedi"). */
    private fun digits(text: String): String {
        val zeros = text.length - text.trimStart('0').length
        val rest = text.substring(zeros)
        return (List(zeros) { "sıfır" } + listOfNotNull(rest.takeIf { it.isNotEmpty() }?.let { words(it.toLong()) }))
            .joinToString(" ")
    }

    /** Telefon ve kimlik numarası gibi uzun rakam dizileri gruplar halinde okunur. */
    private fun longDigits(text: String): String {
        val lead = text.takeWhile { it == '0' }
        val rest = text.substring(lead.length)
        val groups = when {
            // 532 123 45 67
            rest.length == 10 -> listOf(rest.take(3), rest.substring(3, 6), rest.substring(6, 8), rest.substring(8))
            else -> {
                val chunks = rest.chunked(3).toMutableList()
                if (chunks.size > 1 && chunks.last().length == 1) {
                    val tail = chunks.removeAt(chunks.size - 2) + chunks.removeAt(chunks.size - 1)
                    chunks += tail.substring(0, 2)
                    chunks += tail.substring(2)
                }
                chunks
            }
        }
        return (List(lead.length) { "sıfır" } + groups.filter { it.isNotEmpty() }.map(::digits)).joinToString(", ")
    }

    private fun integer(text: String): String = when {
        text.length >= 10 || (text.length >= 7 && text.startsWith("0")) -> longDigits(text)
        else -> digits(text)
    }

    private val NUMBER = Regex("${START}(\\d+(?:[.,:/-]\\d+)*)$SUFFIX")
    private val ORDINAL = Regex("(?<![\\p{L}\\p{N}.,])(\\d{1,4})\\.(?=\\s+\\p{Ll})")
    private val DATE = Regex("(\\d{1,2})[./](\\d{1,2})[./](\\d{4})")
    private val TIME = Regex("(\\d{1,2})[.:](\\d{2})(?:[.:](\\d{2}))?")
    private val THOUSANDS = Regex("(\\d{1,3}(?:\\.\\d{3})+)(?:,(\\d+))?")
    private val DECIMAL_COMMA = Regex("(\\d+),(\\d+)")
    private val DECIMAL_DOT = Regex("(\\d+)\\.(\\d+)")
    private val HOUR_WORD = Regex("(?i)saat\\s*$")
    private val VERSION_WORD = Regex("(?i)(?:sürüm|sürümü|versiyon|version|python|android|ios|v)\\s*$")

    private fun ordinal(number: String): String {
        val spoken = digits(number).split(" ").toMutableList()
        spoken[spoken.lastIndex] = ORDINAL_WORD[spoken.last()] ?: spoken.last()
        return spoken.joinToString(" ")
    }

    /**
     * Rakamla yazılmış bir sayıyı okunuşuna çevirir; kesmeden sonraki ek son sözcüğe eklenir ("2027'de" ->
     * "iki bin yirmi yedide"). [text] ve [end] sayının ardından harf gelip gelmediğini ve önünde "saat" olup
     * olmadığını görmek içindir.
     */
    private fun numberText(core: String, suffix: String, text: String, end: Int): String {
        val start = end - core.length - (if (suffix.isEmpty()) 0 else suffix.length + 1)
        val before = text.substring(maxOf(0, start - 12), maxOf(0, start))
        val spoken = read(
            core,
            canSayHalf = suffix.isEmpty(),
            afterHour = HOUR_WORD.containsMatchIn(before),
            afterVersion = VERSION_WORD.containsMatchIn(before),
        )
        var result = if (suffix.isEmpty()) spoken else attach(spoken, suffix)
        // "3B" gibi rakama bitişik harfler ayrı okunsun.
        if (end < text.length && text[end].isLetter()) result += " "
        return " $result"
    }

    private fun read(core: String, canSayHalf: Boolean, afterHour: Boolean, afterVersion: Boolean = false): String {
        // "02:40-02:45", "7.01.2027-9.01.2027" -> iki ucu ayrı okunur, arasına "ila" gelir.
        val sides = core.split('-')
        if (sides.size == 2 && sides.all { TIME.matches(it) || DATE.matches(it) }) {
            return "${read(sides[0], false, afterHour)} ila ${read(sides[1], canSayHalf, afterHour)}"
        }
        DATE.matchEntire(core)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            if (day in 1..31 && month in 1..12) {
                return "${words(day.toLong())} ${MONTHS[month - 1]} ${digits(m.groupValues[3])}"
            }
        }
        TIME.matchEntire(core)?.let { m ->
            val hour = m.groupValues[1]
            val minute = m.groupValues[2]
            val second = m.groupValues[3]
            val looksLikeTime = hour.length == 2 || afterHour || minute in setOf("00", "15", "30", "45")
            if (hour.toInt() <= 24 && minute.toInt() <= 59 && (second.isEmpty() || second.toInt() <= 59) &&
                (looksLikeTime || core.contains(':'))
            ) {
                val parts = mutableListOf(words(hour.toLong()))
                if (minute != "00" || (second.isNotEmpty() && second != "00")) parts += digits(minute)
                if (second.isNotEmpty() && second != "00") parts += digits(second)
                return parts.joinToString(" ")
            }
        }
        THOUSANDS.matchEntire(core)?.let { m ->
            val plain = m.groupValues[1].replace(".", "")
            val whole = if (plain.length > 15) longDigits(plain) else words(plain.toLong())
            val fraction = m.groupValues[2]
            return if (fraction.isEmpty()) whole else decimal(whole, fraction, canSayHalf)
        }
        DECIMAL_COMMA.matchEntire(core)?.let { m ->
            return decimal(integer(m.groupValues[1]), m.groupValues[2], canSayHalf)
        }
        DECIMAL_DOT.matchEntire(core)?.let { m ->
            // Noktalı kesir çoğunlukla İngilizce yazılmış ondalık sayıdır ("51.8");
            // "sürüm 3.11" gibi yerlerde nokta olarak okunur.
            val fraction = m.groupValues[2]
            return if (afterVersion) {
                "${integer(m.groupValues[1])} nokta ${integer(fraction)}"
            } else {
                decimal(integer(m.groupValues[1]), fraction, canSayHalf)
            }
        }
        if (core.all { it.isDigit() }) return integer(core)

        // Ayraçlı diziler: aralık ("10-15"), bölü ("3/12"), kimlik ("2026-0047"), bölüm ("1.2.3").
        val pieces = core.split(Regex("[.,:/-]"))
        val separators = Regex("[.,:/-]").findAll(core).map { it.value }.toList()
        // "2026-27" -> iki bin yirmi altı ila iki bin yirmi yedi
        if (pieces.size == 2 && separators[0] == "-" && pieces[0].length == 4 && pieces[1].length == 2 &&
            pieces[1].toInt() > pieces[0].takeLast(2).toInt()
        ) {
            return "${words(pieces[0].toLong())} ila ${words((pieces[0].take(2) + pieces[1]).toLong())}"
        }
        if (pieces.size == 2 && separators[0] == "-" && pieces.all { it.length <= 4 && !it.startsWith("0") } &&
            pieces[0].toLong() < pieces[1].toLong()
        ) {
            return "${words(pieces[0].toLong())} ila ${words(pieces[1].toLong())}"
        }
        val joiner = mapOf("-" to "tire", "/" to "bölü", "." to "nokta", "," to "virgül", ":" to "")
        return buildString {
            pieces.forEachIndexed { i, piece ->
                if (i > 0) {
                    val word = joiner[separators[i - 1]].orEmpty()
                    append(if (word.isEmpty()) " " else " $word ")
                }
                append(integer(piece))
            }
        }
    }

    private fun decimal(whole: String, fraction: String, canSayHalf: Boolean): String =
        if (canSayHalf && fraction == "5") "$whole buçuk" else "$whole virgül ${integer(fraction)}"

    /** Eki son sözcüğe ekler; yazılı ek zaten okunuşa uyar, yalnızca "dört" ünlüden önce "dörd" olur. */
    private fun attach(spoken: String, suffix: String): String {
        val words = spoken.split(" ").toMutableList()
        var last = words.last()
        if (last.endsWith("dört") && suffix.first().lowercaseChar() in VOWELS) last = last.dropLast(1) + "d"
        words[words.lastIndex] = last + suffix
        return words.joinToString(" ")
    }

    // ---------------------------------------------------------------------------------------------------------
    // Ünlü uyumu
    // ---------------------------------------------------------------------------------------------------------

    private const val VOWELS = "aeıioöuü"
    private const val BACK = "aıou"
    private const val ROUNDED = "oöuü"
    private const val VOICELESS = "çfhkpsşt"

    /**
     * Kısaltmadan sonra yazılmış eki, kısaltmanın okunuşuna uydurur: "TL'den" -> "lira" + "dan",
     * "USD'ye" -> "dolar" + "a", "GB'lık" -> "gigabayt" + "lık", "kg'dan" -> "kilogram" + "dan".
     */
    fun harmonize(stem: String, suffix: String): String {
        if (suffix.isEmpty()) return ""
        val lowerStem = stem.lowercase(TURKISH)
        var s = suffix.lowercase(TURKISH)
        val stemEndsVowel = lowerStem.last() in VOWELS
        if (!stemEndsVowel && s.length >= 2 && s[0] in "yns" && s[1] in VOWELS) s = s.substring(1)
        if (stemEndsVowel && s[0] in VOWELS) s = "y$s"
        // "saat" gibi alıntı sözcükler ince ek alır: saatte, kilovatsaatlik.
        var previous = if (lowerStem.endsWith("saat")) 'e' else lowerStem.lastOrNull { it in VOWELS } ?: 'e'
        val out = StringBuilder()
        s.forEachIndexed { i, c ->
            val next = when {
                i == 0 && c in "dt" -> if (lowerStem.last() in VOICELESS) 't' else 'd'
                i == 0 && c in "cç" -> if (lowerStem.last() in VOICELESS) 'ç' else 'c'
                c in "ae" -> if (previous in BACK) 'a' else 'e'
                c in "ıiuü" -> when {
                    previous in BACK && previous in ROUNDED -> 'u'
                    previous in BACK -> 'ı'
                    previous in ROUNDED -> 'ü'
                    else -> 'i'
                }
                else -> c
            }
            if (next in VOWELS) previous = next
            out.append(next)
        }
        return out.toString()
    }

    private val TURKISH = java.util.Locale.forLanguageTag("tr")
}
