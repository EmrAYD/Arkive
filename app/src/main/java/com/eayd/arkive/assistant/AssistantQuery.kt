package com.eayd.arkive.assistant

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

/** Asistanın tanıdığı dosya türleri; [api] backend'deki adı. [Document] bütün belge türlerini kapsar. */
enum class AssistantKind(val api: String) {
    Image("image"),
    Video("video"),
    Audio("audio"),
    Pdf("pdf"),
    Text("text"),
    Word("word"),
    Excel("excel"),
    Presentation("presentation"),
    Document("document"),
    Archive("archive"),
}

/** Sıralama; [api] backend'deki adı. */
enum class AssistantSort(val api: String) {
    Newest("newest"),
    Oldest("oldest"),
    Largest("largest"),
    Smallest("smallest"),
    Name("name"),
}

/** Ne isteniyor: dosyaların listesi, sayısı ya da kapladığı yer. */
enum class AssistantAsk { List, Count, Size }

enum class PeriodUnit { Hour, Day, Week, Month, Year }

/** Yükleme zamanı. */
sealed interface Period {
    data object Today : Period
    data object Yesterday : Period
    data object ThisWeek : Period
    data object LastWeek : Period
    data object ThisMonth : Period
    data object LastMonth : Period
    data object ThisYear : Period
    data object LastYear : Period

    /** Son [count] [unit] (şu andan geriye). */
    data class Recent(val count: Int, val unit: PeriodUnit) : Period

    /** [year] yılının [month]. ayı (1-12). */
    data class Month(val year: Int, val month: Int) : Period

    data class Year(val year: Int) : Period
}

/** [since] dahil, [until] hariç (milisaniye); [until] null ise şu ana kadar. */
data class TimeRange(val since: Long, val until: Long?)

/** Yükleme zamanının aralığı; [now]'ın saat dilimine göre. Hafta pazartesi başlar. */
fun Period.range(now: Calendar): TimeRange {
    val c = now.clone() as Calendar
    fun dayStart() {
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
    }
    fun weekStart() {
        dayStart()
        c.add(Calendar.DAY_OF_YEAR, -((c.get(Calendar.DAY_OF_WEEK) + 5) % 7))
    }
    fun monthStart() {
        dayStart()
        c.set(Calendar.DAY_OF_MONTH, 1)
    }
    fun yearStart() {
        dayStart()
        c.set(Calendar.DAY_OF_YEAR, 1)
    }
    fun span(field: Int, back: Int): TimeRange {
        val end = c.timeInMillis
        c.add(field, -back)
        return TimeRange(c.timeInMillis, end)
    }
    return when (this) {
        Period.Today -> { dayStart(); TimeRange(c.timeInMillis, null) }
        Period.Yesterday -> { dayStart(); span(Calendar.DAY_OF_YEAR, 1) }
        Period.ThisWeek -> { weekStart(); TimeRange(c.timeInMillis, null) }
        Period.LastWeek -> { weekStart(); span(Calendar.DAY_OF_YEAR, 7) }
        Period.ThisMonth -> { monthStart(); TimeRange(c.timeInMillis, null) }
        Period.LastMonth -> { monthStart(); span(Calendar.MONTH, 1) }
        Period.ThisYear -> { yearStart(); TimeRange(c.timeInMillis, null) }
        Period.LastYear -> { yearStart(); span(Calendar.YEAR, 1) }
        is Period.Recent -> {
            when (unit) {
                PeriodUnit.Hour -> c.add(Calendar.HOUR_OF_DAY, -count)
                PeriodUnit.Day -> c.add(Calendar.DAY_OF_YEAR, -count)
                PeriodUnit.Week -> c.add(Calendar.DAY_OF_YEAR, -7 * count)
                PeriodUnit.Month -> c.add(Calendar.MONTH, -count)
                PeriodUnit.Year -> c.add(Calendar.YEAR, -count)
            }
            TimeRange(c.timeInMillis, null)
        }
        is Period.Month -> {
            c.set(year, month - 1, 1, 0, 0, 0)
            c.set(Calendar.MILLISECOND, 0)
            val start = c.timeInMillis
            c.add(Calendar.MONTH, 1)
            TimeRange(start, c.timeInMillis)
        }
        is Period.Year -> {
            c.set(year, Calendar.JANUARY, 1, 0, 0, 0)
            c.set(Calendar.MILLISECOND, 0)
            val start = c.timeInMillis
            c.add(Calendar.YEAR, 1)
            TimeRange(start, c.timeInMillis)
        }
    }
}

/** Sorudan çıkarılan dosya sorgusu. */
data class FileQuery(
    val kinds: Set<AssistantKind> = emptySet(),
    /** true: özeti olanlar, false: olmayanlar, null: hepsi. */
    val hasSummary: Boolean? = null,
    val favorite: Boolean? = null,
    val period: Period? = null,
    /** Adında ya da içinde geçmesi gereken kelimeler (backend'e giden hali; ekleri atılmış). */
    val text: String? = null,
    /** [text]'in cevapta gösterilecek hali (kullanıcının yazdığı gibi). */
    val textLabel: String? = null,
    /** [text] soruda belirtilmeden tahmin edildi; sonuç çıkmazsa onsuz yeniden bakılır. */
    val textGuessed: Boolean = false,
    /**
     * [text] yalnızca adda ve yazıda aranır, görsellerde aranmaz: "adında rapor geçen", "içinde “bütçe” yazan" ya da
     * tırnak içinde yazılan kelime.
     */
    val textOnly: Boolean = false,
    /** [text] görsellerde de arandı (cevapta "“köpek” ile ilgili" denir). Soru çözümlenirken değil, aramadan sonra kurulur. */
    val visual: Boolean = false,
    val sort: AssistantSort = AssistantSort.Newest,
    /** Sıralama soruda istendi ("son", "en büyük"...). */
    val sortAsked: Boolean = false,
    val limit: Int = DEFAULT_LIMIT,
    /** Kaç dosya istendiği soruda yazıyordu. */
    val limitAsked: Boolean = false,
    val ask: AssistantAsk = AssistantAsk.List,
) {
    companion object {
        const val DEFAULT_LIMIT = 10
        const val COUNT_LIMIT = 5
        const val MAX_LIMIT = 100
    }
}

/** Sorunun anlamı. */
sealed interface AssistantIntent {
    data class Files(val query: FileQuery) : AssistantIntent
    data object Greeting : AssistantIntent
    data object Thanks : AssistantIntent
    data object Help : AssistantIntent
}

/**
 * Türkçe ve İngilizce soruları kurallarla dosya sorgusuna çevirir: "son yüklediğim 5 dosya", "PDF'leri göster",
 * "özet çıkarılmış belgeler", "bu hafta yüklenen resimler", "en büyük 3 dosya", "kaç PDF'im var"...
 *
 * Dil modeli kullanılmaz; Türkçe harfler, büyük/küçük harf ve kesme işareti fark etmez ("ozetli pdfler" de olur).
 */
object AssistantParser {

    fun parse(input: String, now: Calendar = Calendar.getInstance()): AssistantIntent {
        val text = Normalizer.normalize(input, Normalizer.Form.NFC)
        val quoted = QUOTED.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val rest = QUOTED.replace(text, " ")
        val shown = rest.replace(APOSTROPHES, "").split(SPLIT).filter { it.isNotEmpty() }
        val words = shown.map(::fold)
        return Reader(words, shown, quoted, now).read()
    }

    /** Aramaya uygun hali: küçük harf, Türkçe harfler ve aksanlar sade. */
    internal fun fold(text: String): String {
        val turkish = buildString(text.length) {
            for (ch in text) append(
                when (ch) {
                    '\u0130', 'I', '\u0131' -> 'i'
                    else -> ch
                },
            )
        }
        return Normalizer.normalize(turkish.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(MARKS, "")
    }

    /** Kelimenin sonundaki hal ve çoğul ekini atar ("bütçeyle" -> "butce"); içerik araması kelime başından eşleşir. */
    internal fun stem(word: String): String {
        if (word.any { it.isDigit() }) return word
        for (suffix in SUFFIXES) {
            val min = if (suffix.length == 1) 4 else 3
            if (word.endsWith(suffix) && word.length - suffix.length >= min) return word.dropLast(suffix.length)
        }
        if (word.length > 4 && word.endsWith("s") && !word.endsWith("ss")) return word.dropLast(1)
        return word
    }

    private class Reader(
        val w: List<String>,
        val shown: List<String>,
        val quoted: List<String>,
        val now: Calendar,
    ) {
        val used = BooleanArray(w.size)
        var kinds = mutableSetOf<AssistantKind>()
        var hasSummary: Boolean? = null
        var favorite: Boolean? = null
        var period: Period? = null
        var sort: AssistantSort? = null
        var limit: Int? = null
        var ask = AssistantAsk.List
        var marker = false
        var textOnly = false
        var fileNoun = false
        var plural = false
        var showAll = false

        fun at(i: Int): String = w.getOrElse(i) { "" }
        fun has(vararg tokens: String): Boolean = w.any { it in tokens }
        fun use(vararg indices: Int) = indices.forEach { if (it in w.indices) used[it] = true }

        fun read(): AssistantIntent {
            readTime()
            readSize()
            for (i in w.indices) if (!used[i]) readWord(i)
            readNumbers()

            if (kinds.contains(AssistantKind.Document) && kinds.any { it in SPECIFIC_DOCUMENTS }) {
                kinds.remove(AssistantKind.Document)
            }

            val structured = kinds.isNotEmpty() || hasSummary != null || favorite != null || period != null ||
                sort != null || limit != null || ask != AssistantAsk.List
            if (!structured && quoted.isEmpty() && isHelp()) return AssistantIntent.Help
            val leftover = w.indices.filter { !used[it] && w[it] !in STOP && STOP_PREFIXES.none { p -> w[it].startsWith(p) } }

            var text: String? = null
            var label: String? = null
            var guessed = false
            if (quoted.isNotEmpty()) {
                text = quoted.joinToString(" ")
                label = text
            } else if (leftover.isNotEmpty() && !w.any(::isSocial)) {
                text = leftover.joinToString(" ") { stem(w[it]) }
                label = leftover.joinToString(" ") { shown[it] }
                guessed = structured && !marker
            }

            if (!structured && text == null) {
                return when {
                    w.any { it.startsWith("tesekkur") || it.startsWith("sagol") || it.startsWith("thank") || it == "thx" } ->
                        AssistantIntent.Thanks
                    fileNoun -> AssistantIntent.Files(FileQuery())
                    w.any { it in GREETINGS } -> AssistantIntent.Greeting
                    else -> AssistantIntent.Help
                }
            }

            val sortAsked = sort != null
            val finalLimit = when {
                limit != null -> limit!!.coerceIn(1, FileQuery.MAX_LIMIT)
                showAll -> FileQuery.MAX_LIMIT
                ask != AssistantAsk.List -> FileQuery.COUNT_LIMIT
                sortAsked && fileNoun && !plural -> 1
                else -> FileQuery.DEFAULT_LIMIT
            }
            return AssistantIntent.Files(
                FileQuery(
                    kinds = kinds.toSet(),
                    hasSummary = hasSummary,
                    favorite = favorite,
                    period = period,
                    text = text,
                    textLabel = label,
                    textGuessed = guessed,
                    textOnly = text != null && (textOnly || quoted.isNotEmpty()),
                    sort = sort ?: AssistantSort.Newest,
                    sortAsked = sortAsked,
                    limit = finalLimit,
                    limitAsked = limit != null,
                    ask = ask,
                ),
            )
        }

        fun isHelp(): Boolean = w.any { it.startsWith("yardim") || it == "help" || it.startsWith("ornek") || it.startsWith("komut") } ||
            (has("ne", "neler") && w.any { it.startsWith("yapabil") }) ||
            (has("what") && has("can")) ||
            (has("nasil") && w.any { it.startsWith("kullan") })

        /** Selamlaşma ya da teşekkür kelimesi; bunlar aranacak kelime sayılmaz. */
        fun isSocial(word: String): Boolean = word in GREETINGS || word.startsWith("tesekkur") ||
            word.startsWith("sagol") || word.startsWith("thank") || word.startsWith("yardim") || word == "help"

        // ---- Zaman ----

        fun readTime() {
            for (i in w.indices) {
                if (used[i] || period != null) continue
                val t = w[i]
                when {
                    t == "bugun" || t == "bugunku" || t == "today" -> { period = Period.Today; use(i) }
                    t == "dun" || t == "dunku" || t == "yesterday" -> { period = Period.Yesterday; use(i) }
                    (t == "bu" || t == "this") && unitOf(at(i + 1)) in CALENDAR_UNITS -> {
                        period = when (unitOf(at(i + 1))) {
                            PeriodUnit.Week -> Period.ThisWeek
                            PeriodUnit.Month -> Period.ThisMonth
                            else -> Period.ThisYear
                        }
                        use(i, i + 1)
                    }
                    (t == "gecen" || t == "onceki" || t == "last" || t == "previous") && unitOf(at(i + 1)) in CALENDAR_UNITS -> {
                        period = when (unitOf(at(i + 1))) {
                            PeriodUnit.Week -> Period.LastWeek
                            PeriodUnit.Month -> Period.LastMonth
                            else -> Period.LastYear
                        }
                        use(i, i + 1)
                    }
                    // "geçen gün", "geçenlerde", "recently": belirli bir aralık değil, en yeniler.
                    ((t == "gecen" || t == "onceki") && unitOf(at(i + 1)) == PeriodUnit.Day) ||
                        t == "gecenlerde" || t == "recently" || t == "lately" -> {
                        if (sort == null) sort = AssistantSort.Newest
                        use(i)
                        if (unitOf(at(i + 1)) == PeriodUnit.Day) use(i + 1)
                    }
                    (t == "son" || t == "last" || t == "past") && unitOf(at(i + 1)) != null -> {
                        period = Period.Recent(1, unitOf(at(i + 1))!!)
                        use(i, i + 1)
                    }
                    else -> readCountedTime(i) || readMonth(i) || readYear(i)
                }
            }
        }

        /** "son 3 gün", "son bir hafta", "last 7 days", "2 haftadır". */
        fun readCountedTime(i: Int): Boolean {
            val (count, width) = numberAt(i) ?: return false
            val unit = unitOf(at(i + width)) ?: return false
            if (count < 1) return false
            period = Period.Recent(count, unit)
            for (k in i until i + width + 1) use(k)
            if (at(i - 1) in setOf("son", "last", "past", "within")) use(i - 1)
            if (at(i - 1) == "the" && at(i - 2) in setOf("last", "past")) use(i - 1, i - 2)
            return true
        }

        fun readMonth(i: Int): Boolean {
            val month = monthOf(w[i]) ?: return false
            var year: Int? = null
            for (k in listOf(i + 1, i - 1, i + 2)) {
                val y = yearOf(at(k))
                if (y != null && !used.getOrElse(k) { true }) {
                    year = y
                    use(k)
                    break
                }
            }
            if (w[i] == "may" && year == null) return false
            if (year == null) {
                val thisYear = now.get(Calendar.YEAR)
                year = if (month > now.get(Calendar.MONTH) + 1) thisYear - 1 else thisYear
            }
            period = Period.Month(year, month)
            use(i)
            if (at(i + 1).let { it == "ayi" || it == "ayinda" || it == "ayindaki" } ) use(i + 1)
            return true
        }

        /** Yıl yalnızca zaman olduğu belliyse sayılır ("2025'te", "2025 yılında", "in 2025"); yoksa dosya adındaki sayıdır. */
        fun readYear(i: Int): Boolean {
            val match = YEAR.matchEntire(w[i]) ?: return false
            val year = match.groupValues[1].toInt()
            if (year !in 1990..2100) return false
            val suffixed = match.groupValues[2].isNotEmpty()
            val next = at(i + 1)
            val yearWord = next.startsWith("yil") || next.startsWith("sene")
            val english = at(i - 1) == "in" || at(i - 1) == "during"
            if (!suffixed && !yearWord && !english) return false
            period = Period.Year(year)
            use(i)
            if (yearWord) use(i + 1)
            if (english) use(i - 1)
            return true
        }

        // ---- Boyut ve sayı soruları ----

        fun readSize() {
            val mostSpace = (has("en") && has("cok", "fazla") && w.any { it.startsWith("kapl") || it == "yer" }) ||
                (has("most") && has("space", "storage"))
            if (mostSpace) {
                sort = AssistantSort.Largest
                w.indices.filter { w[it].startsWith("kapl") || w[it] in setOf("yer", "cok", "fazla", "most", "space") }.forEach { use(it) }
                return
            }
            val spaceWord = w.any { it == "yer" || it == "alan" || it.startsWith("kapl") || it.startsWith("boyut") || it in BYTE_UNITS }
            val turkish = spaceWord && has("kadar", "kac", "toplam")
            val english = (has("how") && has("much") && has("space", "storage", "room")) ||
                (has("total") && has("size", "space")) || (has("how") && has("big", "large"))
            if (turkish || english) {
                ask = AssistantAsk.Size
                w.indices.filter { w[it] in SIZE_WORDS || w[it].startsWith("kapl") || w[it].startsWith("boyut") }.forEach { use(it) }
            }
        }

        // ---- Tek kelimeler ----

        fun readWord(i: Int) {
            val t = w[i]
            kindOf(t)?.let { kind ->
                kinds.add(kind)
                if (isPlural(t)) plural = true
                fileNoun = true
                use(i)
                return
            }
            when {
                t.startsWith("ozet") || t.startsWith("summar") || t.startsWith("unsummar") -> {
                    hasSummary = !summaryNegated(i)
                    use(i)
                }
                t.startsWith("favori") || t.startsWith("favorite") || t.startsWith("favourite") ||
                    t.startsWith("yildiz") || t == "starred" -> { favorite = true; use(i) }
                t.startsWith("dosya") || t == "file" || t == "files" || t == "upload" || t == "uploads" -> {
                    fileNoun = true
                    if (isPlural(t)) plural = true
                    use(i)
                }
                t == "son" || t.startsWith("yeni") || t in setOf("latest", "recent", "newest", "last") -> setSort(AssistantSort.Newest, i)
                t.startsWith("eski") || t == "ilk" || t in setOf("oldest", "first", "earliest") -> setSort(AssistantSort.Oldest, i)
                t.startsWith("buyuk") || t in setOf("largest", "biggest", "heaviest") -> setSort(AssistantSort.Largest, i)
                t.startsWith("kucuk") || t in setOf("smallest", "tiniest") -> setSort(AssistantSort.Smallest, i)
                t.startsWith("alfabe") || t.startsWith("alphabet") -> setSort(AssistantSort.Name, i)
                (t in setOf("ada", "adina", "isme", "ismine") && at(i + 1) == "gore") || (t == "by" && at(i + 1) == "name") -> {
                    setSort(AssistantSort.Name, i)
                    use(i + 1)
                }
                t == "kac" || t.startsWith("sayisi") || t == "count" || (t == "how" && at(i + 1) == "many") ||
                    (t == "number" && at(i + 1) == "of") -> {
                    if (ask == AssistantAsk.List) ask = AssistantAsk.Count
                    use(i)
                }
                t in setOf("tum", "tumu", "tumunu", "butun", "hepsi", "hepsini", "tamami", "tamamini", "all", "every") -> {
                    showAll = true
                    use(i)
                }
                t in MARKERS -> {
                    marker = true
                    if (t in TEXT_MARKERS) textOnly = true
                    use(i)
                }
            }
        }

        fun setSort(value: AssistantSort, i: Int) {
            if (sort == null) sort = value
            use(i)
        }

        fun summaryNegated(i: Int): Boolean {
            val t = w[i]
            if (t.startsWith("unsummar") || t.startsWith("ozetsiz") || t.startsWith("ozetlenme") || t.startsWith("ozetlenmemis")) return true
            for (k in i + 1..i + 2) {
                val next = at(k)
                if (next in NEGATIONS || next.startsWith("cikarilmam") || next.startsWith("cikarilmay") || next.startsWith("yapilmam")) {
                    use(k)
                    return true
                }
            }
            val negations = setOf("without", "no", "not", "non")
            if (at(i - 1) in negations) {
                use(i - 1)
                return true
            }
            if (at(i - 1) in setOf("a", "any") && at(i - 2) in negations) {
                use(i - 1, i - 2)
                return true
            }
            return false
        }

        /** Kalan sayılar: kaç dosya istendiği. */
        fun readNumbers() {
            var i = 0
            while (i < w.size) {
                if (!used[i]) {
                    val number = numberAt(i)
                    if (number != null && limit == null) {
                        val (count, width) = number
                        val digits = w[i].first().isDigit()
                        val after = at(i + width)
                        val countable = digits || after in setOf("tane", "adet") || kindOf(after) != null ||
                            after.startsWith("dosya") || after.startsWith("file") || after.startsWith("upload") ||
                            after.startsWith("ozet") || after.startsWith("favori") || at(i - 1) in setOf("son", "ilk", "last", "first", "top", "en")
                        if (countable && count in 1..FileQuery.MAX_LIMIT) {
                            limit = count
                            for (k in i until i + width) use(k)
                            if (after == "tane" || after == "adet") use(i + width)
                            i += width
                            continue
                        }
                    }
                }
                i++
            }
        }

        /** [i]'deki sayı ve kaç kelime tuttuğu ("on beş" iki kelime). */
        fun numberAt(i: Int): Pair<Int, Int>? {
            val t = at(i)
            NUMBER.matchEntire(t)?.let { m ->
                if (m.groupValues[2] in BYTE_UNITS) return null
                return m.groupValues[1].toInt() to 1
            }
            val tens = TENS[t]
            if (tens != null) {
                val ones = ONES[at(i + 1)]
                return if (ones != null && ones < 10) (tens + ones) to 2 else tens to 1
            }
            return ONES[t]?.let { it to 1 }
        }
    }

    // ---- Sözlük ----

    private fun kindOf(t: String): AssistantKind? = when {
        t.isEmpty() -> null
        t.startsWith("pdf") -> AssistantKind.Pdf
        IMAGE.any { t.startsWith(it) } -> AssistantKind.Image
        VIDEO.any { t.startsWith(it) } -> AssistantKind.Video
        AUDIO_WORD.matches(t) || AUDIO.any { t.startsWith(it) } -> AssistantKind.Audio
        t.startsWith("word") || t.startsWith("docx") || t == "doc" -> AssistantKind.Word
        EXCEL.any { t.startsWith(it) } -> AssistantKind.Excel
        PRESENTATION.any { t.startsWith(it) } -> AssistantKind.Presentation
        t.startsWith("metin") || t.startsWith("txt") || t == "text" -> AssistantKind.Text
        ARCHIVE.any { t.startsWith(it) } -> AssistantKind.Archive
        DOCUMENT.any { t.startsWith(it) } -> AssistantKind.Document
        else -> null
    }

    private fun isPlural(t: String): Boolean = t.contains("lar") || t.contains("ler") ||
        (t.endsWith("s") && !t.startsWith("ses") && t.length > 3)

    private fun unitOf(t: String): PeriodUnit? = when {
        t.isEmpty() -> null
        t.startsWith("saat") || t == "hour" || t == "hours" -> PeriodUnit.Hour
        (t.startsWith("gun") && !t.startsWith("gunc") && !t.startsWith("gunes")) || t == "day" || t == "days" -> PeriodUnit.Day
        t.startsWith("hafta") || t == "week" || t == "weeks" -> PeriodUnit.Week
        MONTH_WORD.matches(t) || t == "month" || t == "months" -> PeriodUnit.Month
        t.startsWith("yil") || t.startsWith("sene") || t == "year" || t == "years" -> PeriodUnit.Year
        else -> null
    }

    private fun monthOf(t: String): Int? {
        TR_MONTHS.forEachIndexed { index, name ->
            if (t.startsWith(name) && t.length <= name.length + 4) return index + 1
        }
        EN_MONTHS.forEachIndexed { index, name -> if (t == name) return index + 1 }
        return null
    }

    private fun yearOf(t: String): Int? = YEAR.matchEntire(t)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1990..2100 }

    private val QUOTED = Regex("[\"\u201C\u201D\u00AB\u00BB\u201E]([^\"\u201C\u201D\u00AB\u00BB\u201E]{1,100})[\"\u201C\u201D\u00AB\u00BB\u201E]")
    private val APOSTROPHES = Regex("['\u2019\u2018`\u00B4]")
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")
    private val NUMBER = Regex("(\\d{1,3})([a-z]{0,4})")
    private val YEAR = Regex("(\\d{4})(te|ta|de|da|teki|deki|taki|daki|ten|den|tan|dan|e|a|ye|ya)?")
    private val MONTH_WORD = Regex("ay(da|dir|ki|in|lik|lar|larda|dan|daki)?")
    private val AUDIO_WORD = Regex("ses(ler|leri|lerim|lerimi|i|im|li|ler)?")

    private val SPECIFIC_DOCUMENTS = setOf(
        AssistantKind.Pdf, AssistantKind.Text, AssistantKind.Word, AssistantKind.Excel, AssistantKind.Presentation,
    )
    private val CALENDAR_UNITS = setOf(PeriodUnit.Week, PeriodUnit.Month, PeriodUnit.Year)

    private val IMAGE = listOf(
        "resim", "resm", "foto", "gorsel", "goruntu", "image", "photo", "picture", "pic", "img", "png", "jpg", "jpeg",
        "screenshot", "selfie",
    )
    private val VIDEO = listOf("video", "film", "klip", "movie", "mp4")
    private val AUDIO = listOf("muzik", "sarki", "audio", "mp3", "music", "song", "podcast", "voice")
    private val EXCEL = listOf("excel", "xls", "tablo", "spreadsheet", "sheet")
    private val PRESENTATION = listOf("sunum", "slayt", "slide", "powerpoint", "ppt", "presentation", "deck")
    private val ARCHIVE = listOf("arsiv", "zip", "rar", "sikistir", "archive")
    private val DOCUMENT = listOf("belge", "dokuman", "evrak", "document", "docs")

    private val TR_MONTHS = listOf(
        "ocak", "subat", "mart", "nisan", "mayis", "haziran", "temmuz", "agustos", "eylul", "ekim", "kasim", "aralik",
    )
    private val EN_MONTHS = listOf(
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november",
        "december",
    )

    private val ONES = mapOf(
        "bir" to 1, "iki" to 2, "uc" to 3, "dort" to 4, "bes" to 5, "alti" to 6, "yedi" to 7, "sekiz" to 8,
        "dokuz" to 9, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "fifteen" to 15, "twenty" to 20,
        "thirty" to 30, "fifty" to 50,
    )
    private val TENS = mapOf("on" to 10, "yirmi" to 20, "otuz" to 30, "kirk" to 40, "elli" to 50)

    private val BYTE_UNITS = setOf("gb", "mb", "kb", "tb")
    private val SIZE_WORDS = setOf(
        "yer", "alan", "kadar", "toplam", "gb", "mb", "kb", "tb", "much", "space", "storage", "room", "total", "size",
        "big", "large",
    )
    private val NEGATIONS = setOf("olmayan", "olmayanlar", "olmayanlari", "yok", "bulunmayan", "cikmamis", "yapilmamis", "olmadan")
    private val MARKERS = setOf(
        "iceren", "icerenler", "icerenleri", "iceriyor", "icinde", "icindeki", "icerigi", "icerik", "icerikli",
        "gecen", "gecenler", "gecenleri", "adinda", "adli", "adi", "isimli", "ismi", "ilgili", "hakkinda",
        "hakkindaki", "konulu", "konusu", "about", "containing", "contains", "named", "called", "titled",
        "mentioning", "regarding", "yazan", "yazanlar", "yazili", "mentions",
    )

    /** Kelimenin yazıda (adda ya da metinde) arandığını söyleyenler; bunlarla görsel arama yapılmaz. */
    private val TEXT_MARKERS = setOf(
        "gecen", "gecenler", "gecenleri", "adinda", "adli", "adi", "isimli", "ismi", "yazan", "yazanlar", "yazili",
        "named", "called", "titled", "mentioning", "mentions",
    )
    private val GREETINGS = setOf(
        "merhaba", "merhabalar", "selam", "selamlar", "slm", "hey", "hi", "hello", "gunaydin", "naber", "nasilsin",
    )

    /** Aranacak kelime sayılmayan kelimeler. */
    private val STOP = setOf(
        "bana", "beni", "benim", "bende", "bizim", "senin", "sen", "ben", "ve", "veya", "ya", "yada", "da", "de",
        "ile", "ki", "icin", "mi", "mu", "misin", "musun", "miyim", "lutfen", "bul", "bulur", "bulsana", "bulabilir",
        "bulun", "ara", "arar", "arasana", "ac", "acar", "acsana", "ver", "verir", "versene", "var", "varmi", "yok",
        "mevcut", "hangi", "hangisi", "hangileri", "neler", "ne", "nedir", "nerede", "tane", "adet", "en", "cok",
        "fazla", "az", "olarak", "gibi", "sadece", "yalnizca", "yalniz", "su", "bu", "o", "sey", "seyler", "kac", "ait",
        "gore", "sirali", "siralanmis", "toplam", "kadar", "hadi", "bakalim", "acaba", "simdi", "hemen", "yeniden", "olmayan",
        "cikarilmis", "cikarilan", "oldugu", "olanlar", "olanlari", "hepsi", "tum", "butun", "bir", "son", "ilk",
        "show", "me", "my", "the", "a", "an", "of", "for", "in", "on", "from", "to", "with", "without", "and", "or",
        "list", "find", "get", "open", "give", "please", "i", "ive", "have", "has", "do", "did", "what", "which",
        "where", "are", "is", "there", "any", "uploaded", "added", "saved", "that", "this", "those", "these", "most",
        "much", "many", "how", "can", "you", "could", "would", "by", "sorted", "sort", "order", "ordered", "pls",
        "plz", "some", "only", "just", "whats", "tell", "see", "let", "look", "up", "them", "it", "s", "m", "take",
        "takes", "use", "uses", "using",
    )
    private val STOP_PREFIXES = listOf(
        "dosya", "goster", "getir", "listele", "sirala", "yukle", "ekle", "cikar", "olan", "kaydet", "gonder",
        "aktar", "kayit", "koydu", "attig", "tarih", "zaman",
    )

    private val SUFFIXES = listOf(
        "larindaki", "lerindeki", "larinda", "lerinde", "lariyla", "leriyle", "larini", "lerini", "lardan", "lerden",
        "lari", "leri", "daki", "deki", "taki", "teki", "yla", "yle", "nin", "nun", "dan", "den", "tan", "ten",
        "lar", "ler", "la", "le", "da", "de", "ta", "te", "yi", "yu", "ya", "ye", "i", "u", "a", "e",
    )
}
