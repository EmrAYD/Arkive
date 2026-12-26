package com.eayd.arkive.assistant

import com.eayd.arkive.i18n.AppLanguage
import java.util.Locale

/** Asistanın dosya cevaplarının ilk cümlesi; sorguya, bulunan sayıya ve dile göre kurulur. */
interface AssistantReplies {

    /**
     * Sonuç listesinin başlığı, ör. "Bu hafta yüklenen 3 PDF buldum:".
     *
     * [total] eşleşen bütün dosyalar, [shown] listede gösterilenler, [totalSize] hepsinin okunur toplam boyutu.
     */
    fun header(query: FileQuery, total: Int, shown: Int, totalSize: String): String

    /** Tahmin edilen kelimeyle bir şey bulunamadı, onsuz bakıldı. */
    fun textDropped(label: String): String

    companion object {
        fun of(language: AppLanguage): AssistantReplies = when (language) {
            AppLanguage.Turkish -> TrReplies
            AppLanguage.English -> EnReplies
        }
    }
}

object TrReplies : AssistantReplies {

    private val locale = Locale.forLanguageTag("tr")

    private val months = listOf(
        "Ocak", "Şubat", "Mart", "Nisan", "Mayıs", "Haziran", "Temmuz", "Ağustos", "Eylül", "Ekim", "Kasım", "Aralık",
    )

    override fun header(query: FileQuery, total: Int, shown: Int, totalSize: String): String {
        // "favori" sayıdan sonra gelir ("2 favori dosya"); yan cümleler sayıdan önce ("özeti çıkarılmış 4 belge").
        val noun = (if (query.favorite == true) "favori " else "") + noun(query.kinds)
        val q = qualifiers(query)
        fun phrase(middle: String) = listOf(q, middle).filter { it.isNotEmpty() }.joinToString(" ")
        val text = when {
            total == 0 -> if (q.isEmpty() && noun == "dosya") "Hiç dosya bulamadım." else "${phrase(noun)} bulamadım."
            query.ask == AssistantAsk.Count ->
                if (q.isEmpty()) "Toplam $total $noun var." else "${phrase("$total $noun")} var."
            query.ask == AssistantAsk.Size -> {
                val all = if (total > 1) "toplam " else ""
                "${phrase("$total $noun")} $all$totalSize yer kaplıyor."
            }
            query.sortAsked -> sorted(query, q, noun, total, shown)
            else -> "${phrase("$total $noun")} buldum" + when {
                shown >= total -> ":"
                shown == 1 -> ", en yenisi:"
                else -> ", en yeni $shown tanesi:"
            }
        }
        return capitalize(text)
    }

    private fun sorted(query: FileQuery, q: String, noun: String, total: Int, shown: Int): String {
        val counted = if (shown == 1) noun else "$shown $noun"
        fun with(word: String) = listOf(q, word, counted).filter { it.isNotEmpty() }.joinToString(" ") + ":"
        return when (query.sort) {
            AssistantSort.Newest -> if (q.isEmpty()) "Son yüklediğiniz $counted:" else with("son")
            AssistantSort.Oldest -> if (q.isEmpty()) "İlk yüklediğiniz $counted:" else with("en eski")
            AssistantSort.Largest -> with("en büyük")
            AssistantSort.Smallest -> with("en küçük")
            AssistantSort.Name -> {
                val head = listOf(q, "$total $noun").filter { it.isNotEmpty() }.joinToString(" ")
                if (shown < total) "$head, ada göre ilk $shown tanesi:" else "$head, ada göre:"
            }
        }
    }

    override fun textDropped(label: String): String =
        "Adında ya da içinde “$label” geçen bir şey bulamadım; o kelimeye bakmadan aradım."

    /** Sayıdan sonra gelen ad (Türkçede sayıdan sonra tekil). */
    internal fun noun(kinds: Set<AssistantKind>): String = when (kinds.singleOrNull()) {
        AssistantKind.Image -> "resim"
        AssistantKind.Video -> "video"
        AssistantKind.Audio -> "ses dosyası"
        AssistantKind.Pdf -> "PDF"
        AssistantKind.Text -> "metin dosyası"
        AssistantKind.Word -> "Word belgesi"
        AssistantKind.Excel -> "Excel dosyası"
        AssistantKind.Presentation -> "sunum"
        AssistantKind.Document -> "belge"
        AssistantKind.Archive -> "arşiv dosyası"
        null -> "dosya"
    }

    private fun qualifiers(query: FileQuery): String = listOfNotNull(
        query.period?.let { "${period(it)} yüklenen" },
        query.textLabel?.takeIf { query.text != null }?.let {
            if (query.visual) "“$it” ile ilgili" else "adında ya da içinde “$it” geçen"
        },
        when (query.hasSummary) {
            true -> "özeti çıkarılmış"
            false -> "özeti olmayan"
            null -> null
        },
    ).joinToString(" ")

    internal fun period(period: Period): String = when (period) {
        Period.Today -> "bugün"
        Period.Yesterday -> "dün"
        Period.ThisWeek -> "bu hafta"
        Period.LastWeek -> "geçen hafta"
        Period.ThisMonth -> "bu ay"
        Period.LastMonth -> "geçen ay"
        Period.ThisYear -> "bu yıl"
        Period.LastYear -> "geçen yıl"
        is Period.Recent -> {
            val unit = when (period.unit) {
                PeriodUnit.Hour -> "saatte"
                PeriodUnit.Day -> "günde"
                PeriodUnit.Week -> "haftada"
                PeriodUnit.Month -> "ayda"
                PeriodUnit.Year -> "yılda"
            }
            if (period.count == 1) "son bir $unit" else "son ${period.count} $unit"
        }
        is Period.Month -> "${months[period.month - 1]} ${period.year}'${locative(period.year)}"
        is Period.Year -> "${period.year}'${locative(period.year)}"
    }

    /** Sayının okunuşuna göre bulunma eki: 2026'da, 2025'te, 2020'de, 2000'de. */
    internal fun locative(number: Int): String {
        val n = kotlin.math.abs(number)
        return when {
            n % 10 != 0 -> listOf("", "de", "de", "te", "te", "te", "da", "de", "de", "da")[n % 10]
            n % 100 != 0 -> listOf("", "da", "de", "da", "ta", "de", "ta", "te", "de", "da")[(n / 10) % 10]
            n == 0 -> "da"
            n % 1000 != 0 -> "de"
            else -> "de"
        }
    }

    private fun capitalize(text: String): String = text.replaceFirstChar { it.uppercase(locale) }
}

object EnReplies : AssistantReplies {

    private val months = listOf(
        "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November",
        "December",
    )

    override fun header(query: FileQuery, total: Int, shown: Int, totalSize: String): String {
        fun phrase(count: Int) = listOf(prefix(query), noun(query.kinds, count), suffix(query))
            .filter { it.isNotEmpty() }.joinToString(" ")
        val text = when {
            total == 0 -> "I couldn't find any ${phrase(2)}."
            query.ask == AssistantAsk.Count -> "You have $total ${phrase(total)}."
            query.ask == AssistantAsk.Size ->
                if (total == 1) "1 ${phrase(1)} takes up $totalSize." else "$total ${phrase(total)} take up $totalSize in total."
            query.sortAsked -> when (query.sort) {
                AssistantSort.Newest -> ranked("most recent", shown, phrase(shown))
                AssistantSort.Oldest -> ranked("oldest", shown, phrase(shown))
                AssistantSort.Largest -> ranked("largest", shown, phrase(shown))
                AssistantSort.Smallest -> ranked("smallest", shown, phrase(shown))
                AssistantSort.Name ->
                    if (shown < total) "$total ${phrase(total)}, the first $shown by name:" else "$total ${phrase(total)}, by name:"
            }
            else -> "I found $total ${phrase(total)}" + when {
                shown >= total -> ":"
                shown == 1 -> ", here is the newest:"
                else -> ", here are the $shown newest:"
            }
        }
        return text.replaceFirstChar { it.uppercase(Locale.ENGLISH) }
    }

    private fun ranked(word: String, shown: Int, phrase: String): String =
        if (shown == 1) "Your $word $phrase:" else "Your $shown $word $phrase:"

    override fun textDropped(label: String): String = "Nothing mentions “$label”, so I searched without it."

    internal fun noun(kinds: Set<AssistantKind>, count: Int): String {
        val (one, many) = when (kinds.singleOrNull()) {
            AssistantKind.Image -> "image" to "images"
            AssistantKind.Video -> "video" to "videos"
            AssistantKind.Audio -> "audio file" to "audio files"
            AssistantKind.Pdf -> "PDF" to "PDFs"
            AssistantKind.Text -> "text file" to "text files"
            AssistantKind.Word -> "Word document" to "Word documents"
            AssistantKind.Excel -> "Excel file" to "Excel files"
            AssistantKind.Presentation -> "presentation" to "presentations"
            AssistantKind.Document -> "document" to "documents"
            AssistantKind.Archive -> "archive" to "archives"
            null -> "file" to "files"
        }
        return if (count == 1) one else many
    }

    private fun prefix(query: FileQuery): String = listOfNotNull(
        if (query.favorite == true) "favorite" else null,
        if (query.hasSummary == true) "summarized" else null,
    ).joinToString(" ")

    private fun suffix(query: FileQuery): String = listOfNotNull(
        if (query.hasSummary == false) "without a summary" else null,
        query.period?.let { "uploaded ${period(it)}" },
        query.textLabel?.takeIf { query.text != null }?.let { if (query.visual) "related to “$it”" else "mentioning “$it”" },
    ).joinToString(" ")

    internal fun period(period: Period): String = when (period) {
        Period.Today -> "today"
        Period.Yesterday -> "yesterday"
        Period.ThisWeek -> "this week"
        Period.LastWeek -> "last week"
        Period.ThisMonth -> "this month"
        Period.LastMonth -> "last month"
        Period.ThisYear -> "this year"
        Period.LastYear -> "last year"
        is Period.Recent -> {
            val unit = when (period.unit) {
                PeriodUnit.Hour -> "hour"
                PeriodUnit.Day -> "day"
                PeriodUnit.Week -> "week"
                PeriodUnit.Month -> "month"
                PeriodUnit.Year -> "year"
            }
            if (period.count == 1) "in the last $unit" else "in the last ${period.count} ${unit}s"
        }
        is Period.Month -> "in ${months[period.month - 1]} ${period.year}"
        is Period.Year -> "in ${period.year}"
    }
}
