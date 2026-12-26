package com.eayd.arkive.viewmodel

import androidx.lifecycle.ViewModel
import com.eayd.arkive.assistant.AssistantAsk
import com.eayd.arkive.assistant.AssistantIntent
import com.eayd.arkive.assistant.AssistantParser
import com.eayd.arkive.assistant.AssistantReplies
import com.eayd.arkive.assistant.FileQuery
import com.eayd.arkive.assistant.TimeRange
import com.eayd.arkive.assistant.range
import com.eayd.arkive.data.ApiClient
import com.eayd.arkive.data.AssistantFilesDto
import com.eayd.arkive.data.AssistantVisualDto
import com.eayd.arkive.data.FileDto
import com.eayd.arkive.data.VisualMatchDto
import com.eayd.arkive.i18n.Lang
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.formatBytes
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import retrofit2.HttpException

/** Asistanın bulduğu dosya; [match] görsel aramada eşleşen parça (adı ya da yazısıyla bulunduysa null). */
data class FoundFile(
    val file: FileDto,
    val path: List<String>,
    val match: VisualMatchDto? = null,
)

/** Sohbetteki bir mesaj. */
sealed interface ChatMessage {
    val id: Long

    data class User(override val id: Long, val text: String) : ChatMessage

    /**
     * Asistanın cevabı. [query] varsa dosya cevabıdır: [files] listede gösterilenler (önce adı ya da yazısıyla
     * bulunanlar, sonra yalnızca görselde bulunanlar), [total] adı ya da yazısıyla eşleşen bütün dosyalar,
     * [visualOnly] yalnızca görselde bulunanların sayısı. [failed] ise [text] hata mesajıdır ve "Tekrar dene" gösterilir.
     */
    data class Bot(
        override val id: Long,
        val text: String = "",
        val files: List<FoundFile> = emptyList(),
        val total: Int = 0,
        val visualOnly: Int = 0,
        val query: FileQuery? = null,
        /** Tahmin edilen kelime bir şey bulmadı, onsuz bakıldı. */
        val note: String? = null,
        /** Görsel aramayla ilgili not (yapılamadı ya da taranmamış dosyalar var). */
        val footnote: String? = null,
        val loading: Boolean = false,
        val loadingMore: Boolean = false,
        val failed: Boolean = false,
    ) : ChatMessage {
        /** "Daha fazla göster" ile kaç dosyaya çıkılacağı (yalnızca adı ya da yazısıyla bulunanlar); gerek yoksa null. */
        val moreCount: Int?
            get() {
                val shown = files.size - visualOnly
                return if (query != null && !failed && shown < total && shown < FileQuery.MAX_LIMIT) {
                    minOf(total, FileQuery.MAX_LIMIT)
                } else {
                    null
                }
            }
    }
}

data class AssistantUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
) {
    val busy: Boolean get() = messages.any { it is ChatMessage.Bot && (it.loading || it.loadingMore) }
}

/**
 * Asistan ekranı: soruyu [AssistantParser] ile çözümler, dosya sorularını backend'deki `assistant/files` ucuna sorar.
 * Soruda bir konu varsa ("köpek olan fotoğraflar") `assistant/visual` ile görsellerde de aranır; sunucu adayları
 * Gemma 4'e doğrulatır.
 *
 * Soru telefonda çözümlenir; backend'e yalnızca süzgeçler gider. ViewModel ana ekrana bağlıdır: sohbet asistandan
 * çıkınca silinmez (süren arama da arka planda biter), çıkış yapınca ya da uygulama kapanınca silinir.
 */
class AssistantViewModel : ViewModel() {

    private var nextId = 0L
    private val jobs = mutableMapOf<Long, Job>()

    private val _state = MutableStateFlow(
        AssistantUiState(messages = listOf(ChatMessage.Bot(id = newId(), text = Txt.assistant.welcome))),
    )
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    private fun newId(): Long = nextId++

    fun setInput(text: String) = _state.update { it.copy(input = text) }

    /** Giriş kutusundaki soruyu ya da dokunulan öneriyi gönderir. */
    fun send(text: String = _state.value.input) {
        val question = text.trim()
        if (question.isEmpty()) return
        val user = ChatMessage.User(newId(), question)
        when (val intent = AssistantParser.parse(question)) {
            is AssistantIntent.Files -> {
                val bot = ChatMessage.Bot(id = newId(), query = intent.query, loading = true, text = thinking(intent.query))
                _state.update { it.copy(messages = it.messages + user + bot, input = "") }
                load(bot.id, intent.query, intent.query.limit)
            }
            else -> {
                val reply = when (intent) {
                    AssistantIntent.Greeting -> Txt.assistant.greeting
                    AssistantIntent.Thanks -> Txt.assistant.thanks
                    else -> Txt.assistant.help
                }
                val bot = ChatMessage.Bot(id = newId(), text = reply)
                _state.update { it.copy(messages = it.messages + user + bot, input = "") }
            }
        }
    }

    /** Hata veren dosya sorusunu yeniden sorar. */
    fun retry(id: Long) {
        val bot = find(id) ?: return
        val query = bot.query ?: return
        edit(id) { it.copy(loading = true, failed = false, text = thinking(query)) }
        load(id, query, query.limit)
    }

    /** Adı ya da yazısıyla bulunanları eşleşen bütün dosyalara (en çok 100) genişletir; görselde bulunanlar kalır. */
    fun showMore(id: Long) {
        val bot = find(id) ?: return
        val query = bot.query ?: return
        val count = bot.moreCount ?: return
        edit(id) { it.copy(loadingMore = true) }
        val visual = bot.files.takeLast(bot.visualOnly)
        load(id, query, count, previous = Previous(bot.note, bot.footnote, visual))
    }

    /** Sohbeti siler, karşılama mesajıyla yeniden başlar. */
    fun clear() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _state.value = AssistantUiState(
            messages = listOf(ChatMessage.Bot(id = newId(), text = Txt.assistant.welcome)),
        )
    }

    /** "Daha fazla göster"de korunan önceki cevap parçaları; görsel arama yeniden yapılmaz. */
    private data class Previous(val note: String?, val footnote: String?, val visual: List<FoundFile>)

    private fun load(id: Long, query: FileQuery, limit: Int, previous: Previous? = null) {
        jobs[id]?.cancel()
        jobs[id] = launchCatching(onError = { message ->
            edit(id) {
                // Genişletme başarısızsa eldeki liste kalır; ilk sorgu başarısızsa hata ve "Tekrar dene" gösterilir.
                if (it.loadingMore) it.copy(loadingMore = false) else it.copy(loading = false, failed = true, text = message)
            }
        }) {
            val replies = AssistantReplies.of(Lang.app)
            val range = query.period?.range(Calendar.getInstance())
            val searchImages = previous == null && usesVisual(query)

            // Görsel arama (doğrulamayla yarım dakikayı bulabilir) ad ve yazı aramasıyla aynı anda yapılır.
            val (first, visualResult) = coroutineScope {
                val visualCall = if (searchImages) async { fetchVisual(query, range) } else null
                fetch(query, range, limit) to visualCall?.await()
            }
            var text = first
            var visualFailed = false
            val visual: AssistantVisualDto? = visualResult?.getOrElse { e ->
                // 503: görsel arama bu bilgisayarda kapalı; sessizce yalnızca ad ve yazı sonuçları gösterilir.
                if (!(e is HttpException && e.code() == 503)) visualFailed = true
                null
            }

            var used = if (visual != null || previous?.visual?.isNotEmpty() == true) query.copy(visual = true) else query
            var note = previous?.note
            val matches = visual?.files.orEmpty().associateBy { it.file.id }
            val found = text.files.map { FoundFile(it.file, it.path, matches[it.file.id]?.match) }.toMutableList()
            val textIds = found.map { it.file.id }.toSet()
            val visualOnly = previous?.visual
                ?: visual?.files.orEmpty().filter { it.file.id !in textIds }.map { FoundFile(it.file, it.path, it.match) }

            if (previous == null && visual == null && text.total == 0 && query.textGuessed && query.text != null) {
                // Tahmin edilen kelime hiçbir şey bulmadı (görsel arama da yapılamadı): kelimeye bakmadan aranır.
                used = query.copy(text = null, textLabel = null, textGuessed = false)
                note = replies.textDropped(query.textLabel ?: query.text)
                text = fetch(used, range, limit)
                found.clear()
                found += text.files.map { FoundFile(it.file, it.path) }
            }

            val footnote = previous?.footnote ?: listOfNotNull(
                Txt.assistant.visualFailed.takeIf { visualFailed },
                visual?.pending?.takeIf { it > 0 }?.let { Txt.assistant.pendingNote(it) },
            ).joinToString(" ").ifEmpty { null }
            val all = found + visualOnly
            val header = replies.header(used, text.total + visualOnly.size, all.size, formatBytes(text.totalSize))
            edit(id) {
                it.copy(
                    // Notlar önce, ":" ile biten başlık en sonda; altında dosyalar gelir.
                    text = listOfNotNull(footnote, note, header).joinToString(" "),
                    files = all,
                    total = text.total,
                    visualOnly = visualOnly.size,
                    query = used,
                    note = note,
                    footnote = footnote,
                    loading = false,
                    loadingMore = false,
                    failed = false,
                )
            }
        }
    }

    private suspend fun fetch(query: FileQuery, range: TimeRange?, limit: Int): AssistantFilesDto =
        ApiClient.api.assistantFiles(
            kinds = query.kinds.map { it.api }.ifEmpty { null },
            hasSummary = query.hasSummary,
            favorite = query.favorite,
            since = range?.since?.let(::utcIso),
            until = range?.until?.let(::utcIso),
            text = query.text,
            sort = query.sort.api,
            limit = limit,
        )

    /** Görsel arama; hata (503 dahil) sonucun içinde döner, sorunun geri kalanını durdurmaz. */
    private suspend fun fetchVisual(query: FileQuery, range: TimeRange?): Result<AssistantVisualDto> = try {
        Result.success(
            ApiClient.aiApi.assistantVisual(
                query = query.textLabel ?: query.text.orEmpty(),
                kinds = query.kinds.map { it.api }.ifEmpty { null },
                hasSummary = query.hasSummary,
                favorite = query.favorite,
                since = range?.since?.let(::utcIso),
                until = range?.until?.let(::utcIso),
                limit = FileQuery.DEFAULT_LIMIT,
            ),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun thinking(query: FileQuery): String =
        if (usesVisual(query)) Txt.assistant.visualThinking else Txt.assistant.thinking

    private fun find(id: Long): ChatMessage.Bot? = _state.value.messages.firstOrNull { it.id == id } as? ChatMessage.Bot

    private fun edit(id: Long, change: (ChatMessage.Bot) -> ChatMessage.Bot) = _state.update { state ->
        state.copy(messages = state.messages.map { if (it.id == id && it is ChatMessage.Bot) change(it) else it })
    }

    private companion object {
        /** Konu soruları görsellerde de aranır; "adında ... geçen" gibi yazı soruları, sayı ve boyut soruları aranmaz. */
        fun usesVisual(query: FileQuery): Boolean =
            query.text != null && !query.textOnly && query.ask == AssistantAsk.List

        /** Sunucuya giden an: "2026-12-19T09:00:00Z". */
        fun utcIso(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(millis))
    }
}
