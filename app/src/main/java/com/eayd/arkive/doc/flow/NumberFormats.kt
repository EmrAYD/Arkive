package com.eayd.arkive.doc.flow

/**
 * Liste numarası biçimleri tek yerde: Word adları (ST_NumberFormat), RTF/DOC kodları (nfc), OpenDocument örnek dizileri
 * ("1", "a", "①, ②, ③, ...") ve CSS list-style-type adları. Tanınmayan biçim ondalık yazılır.
 */
object NumberFormats {

    /** Word biçim adıyla. */
    fun word(n: Int, fmt: String): String = when (fmt) {
        "decimal", "decimalHalfWidth" -> n.toString()
        "decimalZero" -> if (n in 0..9) "0$n" else n.toString()
        "decimalFullWidth", "decimalFullWidth2" -> digits(n, 0xFF10)
        "upperRoman" -> roman(n)
        "lowerRoman" -> roman(n).lowercase()
        "upperLetter" -> repeatedLetters(n, LATIN_UPPER)
        "lowerLetter" -> repeatedLetters(n, LATIN_UPPER).lowercase()
        "ordinal" -> ordinal(n)
        "cardinalText" -> words(n).replaceFirstChar { it.uppercase() }
        "ordinalText" -> ordinalWords(n).replaceFirstChar { it.uppercase() }
        "hex" -> Integer.toHexString(n).uppercase()
        "chicago" -> if (n <= 0) n.toString() else CHICAGO[(n - 1) % 4].repeat((n - 1) / 4 + 1)
        "numberInDash" -> "- $n -"
        "decimalEnclosedCircle", "decimalEnclosedCircleChinese" -> circled(n)
        "decimalEnclosedFullstop" -> if (n in 1..20) cp(0x2488 + n - 1) else "$n."
        "decimalEnclosedParen" -> if (n in 1..20) cp(0x2474 + n - 1) else "($n)"
        "ideographEnclosedCircle" -> if (n in 1..10) cp(0x3280 + n - 1) else n.toString()
        "ideographDigital", "japaneseDigitalTenThousand" -> digitsWith(n, IDEOGRAPH_DIGITS)
        "japaneseCounting", "japaneseLegal" -> counting(n, IDEOGRAPH_DIGITS, "十", "百", "千", omitOne = true)
        "chineseCounting", "chineseCountingThousand", "taiwaneseCounting", "taiwaneseCountingThousand" ->
            counting(n, IDEOGRAPH_DIGITS, "十", "百", "千", omitOne = true)
        "chineseLegalSimplified" -> counting(n, LEGAL_SIMPLIFIED, "拾", "佰", "仟", omitOne = false)
        "ideographLegalTraditional" -> counting(n, LEGAL_TRADITIONAL, "拾", "佰", "仟", omitOne = false)
        "taiwaneseDigital" -> digitsWith(n, IDEOGRAPH_DIGITS)
        "ideographTraditional" -> cycle(n, "甲乙丙丁戊己庚辛壬癸")
        "ideographZodiac", "ideographZodiacTraditional" -> cycle(n, "子丑寅卯辰巳午未申酉戌亥")
        "aiueo", "aiueoFullWidth" -> cycle(n, AIUEO)
        "iroha", "irohaFullWidth" -> cycle(n, IROHA)
        "ganada" -> cycle(n, "가나다라마바사아자차카타파하")
        "chosung" -> cycle(n, "ㄱㄴㄷㄹㅁㅂㅅㅇㅈㅊㅋㅌㅍㅎ")
        "koreanDigital", "koreanDigital2" -> digitsWith(n, "영일이삼사오육칠팔구")
        "koreanCounting", "koreanLegal" -> counting(n, "영일이삼사오육칠팔구", "십", "백", "천", omitOne = true)
        "hebrew1" -> hebrew(n)
        "hebrew2" -> repeatedLetters(n, HEBREW_ALPHABET)
        "arabicAlpha" -> cycle(n, ARABIC_ALPHA)
        "arabicAbjad" -> cycle(n, ARABIC_ABJAD)
        "hindiNumbers", "hindiCounting" -> digits(n, 0x0966)
        "hindiVowels" -> cycle(n, HINDI_VOWELS)
        "hindiConsonants" -> cycle(n, HINDI_CONSONANTS)
        "thaiNumbers", "thaiCounting" -> digits(n, 0x0E50)
        "thaiLetters" -> cycle(n, THAI_LETTERS)
        "russianLower" -> repeatedLetters(n, RUSSIAN_UPPER).lowercase()
        "russianUpper" -> repeatedLetters(n, RUSSIAN_UPPER)
        "none" -> ""
        else -> n.toString()
    }

    /** RTF \levelnfc ve DOC nfc kodunun Word adı. */
    fun nfcName(nfc: Int): String = NFC.getOrNull(nfc) ?: when (nfc) {
        0xFF -> "none"
        else -> "decimal"
    }

    /**
     * OpenDocument style:num-format değeri. "1", "a", "A", "i", "I" yanında LibreOffice'in örnek dizileri
     * ("①, ②, ③, ...", "А, Б, .., Аа, Аб, ... (ru)", "𐳺, 𐳺𐳺, 𐳺𐳺𐳺, ..."). [letterSync] true ise AA, BB, değilse AA, AB.
     */
    fun odf(n: Int, fmt: String, letterSync: Boolean = false): String {
        when (fmt) {
            "" -> return ""
            "1" -> return n.toString()
            "a" -> return (if (letterSync) repeatedLetters(n, LATIN_UPPER) else bijective(n, LATIN_UPPER)).lowercase()
            "A" -> return if (letterSync) repeatedLetters(n, LATIN_UPPER) else bijective(n, LATIN_UPPER)
            "i" -> return roman(n).lowercase()
            "I" -> return roman(n)
        }
        val first = fmt.substringBefore(',').trim()
        val cp = first.codePointAtOrNull(0) ?: return n.toString()
        return when {
            first.startsWith("1st") -> ordinal(n)
            first.equals("One", true) -> words(n).replaceFirstChar { it.uppercase() }
            first.equals("First", true) -> ordinalWords(n).replaceFirstChar { it.uppercase() }
            first.startsWith("0") && first.all { it.isDigit() } -> n.toString().padStart(first.length, '0')
            cp == 0x10CFA -> oldHungarian(n)
            cp == 0x2460 -> circled(n)
            cp == 0x2474 -> word(n, "decimalEnclosedParen")
            cp == 0x2488 -> word(n, "decimalEnclosedFullstop")
            cp == 0x4E00 || cp == 0x3007 -> word(n, "chineseCounting")
            cp == 0x58F9 -> word(n, "ideographLegalTraditional")
            cp == 0x7532 -> word(n, "ideographTraditional")
            cp == 0x5B50 -> word(n, "ideographZodiac")
            cp == 0x30A2 -> word(n, "aiueo")
            cp == 0x30A4 && first == "イ" && fmt.contains("ロ") -> word(n, "iroha")
            cp == 0xAC00 -> word(n, "ganada")
            cp == 0x3131 -> word(n, "chosung")
            cp == 0xC77C -> word(n, "koreanDigital")
            cp == 0x05D0 -> word(n, "hebrew1")
            cp == 0x0623 || cp == 0x0627 -> word(n, if (fmt.contains("ج")) "arabicAbjad" else "arabicAlpha")
            cp == 0x0E01 -> word(n, "thaiLetters")
            cp == 0x0905 -> word(n, "hindiVowels")
            cp == 0x0915 -> word(n, "hindiConsonants")
            cp == 0x0410 -> cyrillic(n, fmt, upper = true)
            cp == 0x0430 -> cyrillic(n, fmt, upper = false)
            cp == 0x0391 -> bijective(n, GREEK_UPPER)
            cp == 0x03B1 -> bijective(n, GREEK_UPPER).lowercase()
            Character.isDigit(cp) && Character.getNumericValue(cp) == 1 -> digits(n, cp - 1)
            else -> n.toString()
        }
    }

    /** CSS list-style-type adı; madde imleri için null. */
    fun css(n: Int, type: String): String? = when (type.lowercase()) {
        "decimal" -> n.toString()
        "decimal-leading-zero" -> word(n, "decimalZero")
        "lower-alpha", "lower-latin" -> bijective(n, LATIN_UPPER).lowercase()
        "upper-alpha", "upper-latin" -> bijective(n, LATIN_UPPER)
        "lower-roman" -> roman(n).lowercase()
        "upper-roman" -> roman(n)
        "lower-greek" -> bijective(n, GREEK_UPPER).lowercase()
        "hebrew" -> hebrew(n)
        "cjk-ideographic", "cjk-decimal", "trad-chinese-informal", "simp-chinese-informal", "japanese-informal" -> word(n, "chineseCounting")
        "hiragana" -> cycle(n, HIRAGANA)
        "katakana" -> cycle(n, AIUEO)
        "hiragana-iroha" -> cycle(n, IROHA_HIRAGANA)
        "katakana-iroha" -> cycle(n, IROHA)
        "arabic-indic" -> digits(n, 0x0660)
        "persian" -> digits(n, 0x06F0)
        "devanagari" -> digits(n, 0x0966)
        "thai" -> digits(n, 0x0E50)
        "lower-russian", "lower-cyrillic" -> repeatedLetters(n, RUSSIAN_UPPER).lowercase()
        "upper-russian", "upper-cyrillic" -> repeatedLetters(n, RUSSIAN_UPPER)
        "korean-hangul-formal", "korean-hanja-informal" -> word(n, "koreanCounting")
        else -> null
    }

    fun roman(value: Int): String {
        if (value <= 0 || value >= 4000) return value.toString()
        var n = value
        val sb = StringBuilder()
        for (k in ROMAN_VALUES.indices) {
            while (n >= ROMAN_VALUES[k]) {
                sb.append(ROMAN_SYMBOLS[k])
                n -= ROMAN_VALUES[k]
            }
        }
        return sb.toString()
    }

    /** Word tarzı harfler: A … Z, AA, BB … (aynı harf tekrarlanır). */
    private fun repeatedLetters(n: Int, alphabet: String): String {
        if (n <= 0) return n.toString()
        val size = alphabet.codePointCount(0, alphabet.length)
        return cpAt(alphabet, (n - 1) % size).repeat((n - 1) / size + 1)
    }

    /** Elektronik tablo sütunları gibi: A … Z, AA, AB … */
    private fun bijective(n: Int, alphabet: String): String {
        if (n <= 0) return n.toString()
        val size = alphabet.codePointCount(0, alphabet.length)
        val sb = StringBuilder()
        var v = n
        while (v > 0) {
            v--
            sb.insert(0, cpAt(alphabet, v % size))
            v /= size
        }
        return sb.toString()
    }

    private fun cycle(n: Int, alphabet: String): String {
        if (n <= 0) return n.toString()
        val size = alphabet.codePointCount(0, alphabet.length)
        return cpAt(alphabet, (n - 1) % size)
    }

    private fun cpAt(s: String, index: Int): String {
        val start = s.offsetByCodePoints(0, index)
        return s.substring(start, s.offsetByCodePoints(start, 1))
    }

    private fun cp(code: Int): String = String(Character.toChars(code))

    private fun String.codePointAtOrNull(i: Int): Int? = if (i < length) codePointAt(i) else null

    private fun digits(n: Int, zero: Int): String {
        val sb = StringBuilder()
        for (c in n.toString()) sb.appendCodePoint(if (c in '0'..'9') zero + (c - '0') else c.code)
        return sb.toString()
    }

    private fun digitsWith(n: Int, table: String): String {
        val sb = StringBuilder()
        for (c in n.toString()) sb.append(if (c in '0'..'9') cpAt(table, c - '0') else c.toString())
        return sb.toString()
    }

    private fun circled(n: Int): String = when (n) {
        in 1..20 -> cp(0x2460 + n - 1)
        in 21..35 -> cp(0x3251 + n - 21)
        in 36..50 -> cp(0x32B1 + n - 36)
        else -> n.toString()
    }

    /** Doğu Asya sayma: 十, 百, 千 basamak işaretleriyle (10000'e kadar; ötesi rakam rakam). */
    private fun counting(n: Int, digits: String, ten: String, hundred: String, thousand: String, omitOne: Boolean): String {
        if (n <= 0 || n >= 10000) return digitsWith(n, digits)
        val sb = StringBuilder()
        val parts = intArrayOf(n / 1000, n / 100 % 10, n / 10 % 10, n % 10)
        val marks = arrayOf(thousand, hundred, ten, "")
        for (k in 0..3) {
            val d = parts[k]
            if (d == 0) continue
            if (k == 3 || !(omitOne && d == 1)) sb.append(cpAt(digits, d))
            sb.append(marks[k])
        }
        return sb.toString()
    }

    private fun hebrew(n: Int): String {
        if (n <= 0 || n >= 1000) return n.toString()
        val sb = StringBuilder()
        var v = n
        val hundreds = intArrayOf(400, 300, 200, 100)
        val hundredChars = "תשרק"
        for (k in hundreds.indices) while (v >= hundreds[k]) { sb.append(hundredChars[k]); v -= hundreds[k] }
        when (v) {
            15 -> { sb.append("טו"); v = 0 }
            16 -> { sb.append("טז"); v = 0 }
        }
        if (v >= 10) { sb.append("יכלמנסעפצ"[v / 10 - 1]); v %= 10 }
        if (v > 0) sb.append("אבגדהוזחט"[v - 1])
        return sb.toString()
    }

    /** Eski Macar (Rovás) rakamları: toplamalı, büyükten küçüğe. */
    private fun oldHungarian(n: Int): String {
        if (n <= 0 || n >= 10000) return n.toString()
        val values = intArrayOf(1000, 100, 50, 10, 5, 1)
        val codes = intArrayOf(0x10CFF, 0x10CFE, 0x10CFD, 0x10CFC, 0x10CFB, 0x10CFA)
        val sb = StringBuilder()
        var v = n
        for (k in values.indices) while (v >= values[k]) { sb.appendCodePoint(codes[k]); v -= values[k] }
        return sb.toString()
    }

    /** LibreOffice'in Kiril biçimleri: "А, Б, .., Аа, Аб" (ikinci harf küçük, sütun gibi) ya da "Аа, Бб" (tekrar). */
    private fun cyrillic(n: Int, fmt: String, upper: Boolean): String {
        val alphabet = when {
            fmt.contains("(bg)") -> BULGARIAN_UPPER
            fmt.contains("(sr)") -> SERBIAN_UPPER
            fmt.contains("(uk)") -> UKRAINIAN_UPPER
            else -> RUSSIAN_FULL_UPPER
        }
        val text = if (fmt.contains("Бб") || fmt.contains("бб")) repeatedLetters(n, alphabet) else bijective(n, alphabet)
        return if (upper) text.take(1) + text.drop(1).lowercase() else text.lowercase()
    }

    private fun ordinal(n: Int): String {
        val mod100 = n % 100
        val suffix = if (mod100 in 11..13) "th" else when (n % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
        return "$n$suffix"
    }

    private fun words(n: Int): String {
        if (n < 0 || n >= 1_000_000) return n.toString()
        if (n < 20) return ONES[n]
        if (n < 100) return TENS[n / 10] + if (n % 10 != 0) "-" + ONES[n % 10] else ""
        if (n < 1000) return ONES[n / 100] + " hundred" + if (n % 100 != 0) " " + words(n % 100) else ""
        return words(n / 1000) + " thousand" + if (n % 1000 != 0) " " + words(n % 1000) else ""
    }

    private fun ordinalWords(n: Int): String {
        val w = words(n)
        val lastSpace = maxOf(w.lastIndexOf(' '), w.lastIndexOf('-'))
        val head = w.substring(0, lastSpace + 1)
        val last = w.substring(lastSpace + 1)
        val ord = ORDINAL_IRREGULAR[last] ?: when {
            last.endsWith("y") -> last.dropLast(1) + "ieth"
            else -> last + "th"
        }
        return head + ord
    }

    private val ROMAN_VALUES = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
    private val ROMAN_SYMBOLS = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
    private val CHICAGO = arrayOf("*", "†", "‡", "§")
    private const val LATIN_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val GREEK_UPPER = "ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ"
    private const val RUSSIAN_UPPER = "АБВГДЕЖЗИКЛМНОПРСТУФХЦЧШЩЭЮЯ"
    private const val RUSSIAN_FULL_UPPER = "АБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
    private const val BULGARIAN_UPPER = "АБВГДЕЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЬЮЯ"
    private const val SERBIAN_UPPER = "АБВГДЂЕЖЗИЈКЛЉМНЊОПРСТЋУФХЦЧЏШ"
    private const val UKRAINIAN_UPPER = "АБВГҐДЕЄЖЗИІЇЙКЛМНОПРСТУФХЦЧШЩЬЮЯ"
    private const val IDEOGRAPH_DIGITS = "〇一二三四五六七八九"
    private const val LEGAL_SIMPLIFIED = "零壹贰叁肆伍陆柒捌玖"
    private const val LEGAL_TRADITIONAL = "零壹貳參肆伍陸柒捌玖"
    private const val AIUEO = "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン"
    private const val HIRAGANA = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん"
    private const val IROHA = "イロハニホヘトチリヌルヲワカヨタレソツネナラムウヰノオクヤマケフコエテアサキユメミシヱヒモセス"
    private const val IROHA_HIRAGANA = "いろはにほへとちりぬるをわかよたれそつねならむうゐのおくやまけふこえてあさきゆめみしゑひもせす"
    private const val HEBREW_ALPHABET = "אבגדהוזחטיכלמנסעפצקרשת"
    private const val ARABIC_ALPHA = "أبتثجحخدذرزسشصضطظعغفقكلمنهوي"
    private const val ARABIC_ABJAD = "أبجدهوزحطيكلمنسعفصقرشتثخذضظغ"
    private const val HINDI_VOWELS = "अआइईउऊऋएऐओऔ"
    private const val HINDI_CONSONANTS = "कखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसह"
    private const val THAI_LETTERS = "กขคงจฉชซฌญฎฏฐฑฒณดตถทธนบปผฝพฟภมยรลวศษสหฬอฮ"
    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val ORDINAL_IRREGULAR = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
        "nine" to "ninth", "twelve" to "twelfth",
    )

    /** MS-DOC MSONFC sırası (RTF \levelnfc ile aynı). */
    private val NFC = arrayOf(
        "decimal", "upperRoman", "lowerRoman", "upperLetter", "lowerLetter", "ordinal", "cardinalText", "ordinalText",
        "hex", "chicago", "ideographDigital", "japaneseCounting", "aiueo", "iroha", "decimalFullWidth", "decimalHalfWidth",
        "japaneseLegal", "japaneseDigitalTenThousand", "decimalEnclosedCircle", "decimalFullWidth2", "aiueoFullWidth",
        "irohaFullWidth", "decimalZero", "bullet", "ganada", "chosung", "decimalEnclosedFullstop", "decimalEnclosedParen",
        "decimalEnclosedCircleChinese", "ideographEnclosedCircle", "ideographTraditional", "ideographZodiac",
        "ideographZodiacTraditional", "taiwaneseCounting", "ideographLegalTraditional", "taiwaneseCountingThousand",
        "taiwaneseDigital", "chineseCounting", "chineseLegalSimplified", "chineseCountingThousand", "koreanDigital",
        "koreanCounting", "koreanLegal", "koreanDigital2", "vietnameseCounting", "russianLower", "russianUpper", "none",
        "numberInDash", "hebrew1", "hebrew2", "arabicAlpha", "arabicAbjad", "hindiVowels", "hindiConsonants",
        "hindiNumbers", "hindiCounting", "thaiLetters", "thaiNumbers", "thaiCounting",
    )
}
