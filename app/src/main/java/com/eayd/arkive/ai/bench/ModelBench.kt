package com.eayd.arkive.ai.bench

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.eayd.arkive.ai.AiPolicy
import com.eayd.arkive.ai.AiSummarizer
import com.eayd.arkive.ai.DocumentReader
import com.eayd.arkive.ai.LocalModel
import com.eayd.arkive.ai.LocalSummarizer
import com.eayd.arkive.ai.LocalSummaryPipeline
import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Txt
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Model ölçümü: veri setindeki belgeleri telefondaki modellerle tek tek özetler ve süre, belirteç, bellek ve sıcaklık
 * ölçümleriyle birlikte CSV dosyasına yazar.
 *
 * Dosyalar uygulamanın dış depolamasındaki `olcum` klasöründedir: `modeller/` (.litertlm dosyaları), `belgeler/`
 * (veri setinin belgeleri) ve `sonuclar/` (ölçümün yazdığı CSV dosyaları). Klasör yalnızca adb ile dosya koyan
 * kişide bulunduğu için ölçüm ekranı sıradan kullanıcıya görünmez. Özetler uygulamanın özet hattıyla
 * ([LocalSummaryPipeline]) ve aynı istek ayarlarıyla üretilir; yalnızca model dosyası ve işlemci seçimi değişir.
 */
object ModelBench {
    const val FOLDER = "olcum"
    private const val MODELS = "modeller"
    private const val DOCUMENTS = "belgeler"
    private const val RESULTS = "sonuclar"
    private const val MARKER = ".surmekte"
    private const val LOG = "gunluk.txt"

    /** Modeller arasında bekleme; bir önceki modelin belleği boşalsın ve telefon soğusun. */
    private const val BETWEEN_MODELS_MS = 30_000L

    /** Ölçüm klasöründe bulunanlar. */
    data class Inventory(val folder: File, val models: List<BenchModel>, val documents: List<BenchDocument>)

    data class Options(
        val models: List<BenchModel>,
        val backend: BenchBackend,
        val repeats: Int,
        /** Her istekte yeniden yüklenecek modellerin yolları. */
        val freshEngine: Set<String>,
        /** Hızlı tahmin (speculative decoding); kapalıysa sonuç ayrı dosyaya yazılır. */
        val fast: Boolean = true,
    )

    data class Progress(
        val modelIndex: Int,
        val modelCount: Int,
        val modelName: String,
        val documentId: String,
        val run: Int,
        val repeats: Int,
        /** O anki iş: model yükleniyor, belge okunuyor, soğuma bekleniyor, k/n adım. */
        val activity: String,
        val finished: Int,
        val total: Int,
        val elapsedMs: Long,
        val remainingMs: Long?,
        val last: String?,
    )

    sealed interface State {
        data object Idle : State
        data class Running(val progress: Progress) : State
        data class Finished(val count: Int, val resultsPath: String) : State
        data class Stopped(val count: Int) : State
        data class Failed(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private fun root(context: Context): File? = context.getExternalFilesDir(null)?.let { File(it, FOLDER) }

    /** Ölçüm klasörü hazır mı: belgeler klasöründe en az bir özetlenebilir dosya var. */
    fun isAvailable(context: Context): Boolean = root(context)?.let { documents(File(it, DOCUMENTS)).isNotEmpty() } == true

    /** Klasördeki modeller ve belgeler. Uygulamanın indirdiği Gemma 4 E2B dosyası da listeye eklenir. */
    fun scan(context: Context): Inventory? {
        val folder = root(context) ?: return null
        val found = File(folder, MODELS).listFiles { f -> f.isFile && f.name.endsWith(".litertlm") }.orEmpty()
            .sortedBy { it.name }
            .map { BenchModel(it.path, it.name, it.length()) }
        val own = LocalModel.file()?.takeIf { file -> found.none { it.fileName == file.name } }
            ?.let { BenchModel(it.path, it.name, it.length()) }
        return Inventory(folder, listOfNotNull(own) + found, documents(File(folder, DOCUMENTS)))
    }

    private fun documents(dir: File): List<BenchDocument> =
        dir.listFiles { f -> f.isFile && AiPolicy.kindOf(null, f.name) != null }.orEmpty()
            .map { BenchDocument(BenchNames.documentId(it.name), it.path, it.name) }
            .sortedBy { it.id }

    fun start(context: Context, options: Options) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            val power = app.getSystemService(PowerManager::class.java)
            val wake = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "arkive:olcum")?.apply { acquire(12 * 3_600_000L) }
            var written = 0
            try {
                written = runAll(app, options) { written = it }
            } catch (e: CancellationException) {
                _state.value = State.Stopped(written)
                throw e
            } catch (e: Throwable) {
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                setBenchmarkFlag(false)
                wake?.let { if (it.isHeld) it.release() }
            }
        }
    }

    /** Ölçümü durdurur; yarım kalan özet yazılmaz, yeniden başlatınca kaldığı yerden sürer. */
    fun stop() {
        job?.cancel()
    }

    /** Bitti, durdu ya da hata mesajı gösterildikten sonra ekran ilk haline döner. */
    fun reset() {
        if (job?.isActive != true) _state.value = State.Idle
    }

    private suspend fun runAll(app: Context, options: Options, onWritten: (Int) -> Unit): Int {
        if (AiSummarizer.running.value.isNotEmpty()) throw IllegalStateException(Txt.bench.busy)
        LocalSummarizer.release()
        delay(1_500)
        val inventory = scan(app) ?: throw IllegalStateException(Txt.bench.noFolder)
        val results = File(inventory.folder, RESULTS).apply { mkdirs() }
        val device = BenchProbe.deviceLabel(app)
        recoverCrash(results, device)
        val done = options.models.associate { model ->
            val name = BenchNames.resultFileName(model, options.backend, options.fast)
            val file = File(results, name)
            if (file.exists()) {
                // Hatalı ölçümler (ör. uygulama güncellenmeden önce alınan hatalar) baştan denenir.
                val (clean, removed) = BenchCsv.withoutErrors(file.readText())
                if (removed > 0) {
                    file.writeText(clean)
                    log(results, "$name: $removed hatalı ölçüm yeniden denenecek")
                }
            }
            name to (file.takeIf { it.exists() }?.readText()?.let(BenchCsv::doneKeys) ?: emptySet())
        }
        val runs = BenchPlan.runs(options.models, inventory.documents, options.repeats, options.backend, done, options.fast)
        if (runs.isEmpty()) {
            _state.value = State.Finished(0, results.path)
            return 0
        }
        log(results, "Başladı: ${options.models.joinToString { it.displayName }}, ${options.backend.code}, " +
            "hızlı tahmin ${if (options.fast) "açık" else "kapalı"}, ${options.repeats} tekrar, ${runs.size} ölçüm, $device")
        val started = SystemClock.elapsedRealtime()
        val durations = mutableListOf<Long>()
        var finished = 0
        var last: String? = null
        val byModel = runs.groupBy { it.model }
        byModel.entries.forEachIndexed { index, (model, modelRuns) ->
            val fresh = model.path in options.freshEngine
            fun progress(run: BenchRun, activity: String) {
                _state.value = State.Running(
                    Progress(
                        modelIndex = index + 1, modelCount = byModel.size, modelName = model.displayName,
                        documentId = run.document.id, run = run.run, repeats = options.repeats, activity = activity,
                        finished = finished, total = runs.size,
                        elapsedMs = SystemClock.elapsedRealtime() - started,
                        remainingMs = BenchFormat.remainingMs(durations, runs.size - finished), last = last,
                    ),
                )
            }
            if (index > 0) waitCool(app, BETWEEN_MODELS_MS) { t -> progress(modelRuns.first(), Txt.bench.cooling(t ?: "-")) }
            val resultFile = File(results, BenchNames.resultFileName(model, options.backend, options.fast))
            var session: EngineSession? = null
            if (!fresh) {
                progress(modelRuns.first(), Txt.bench.loadingModel)
                session = try {
                    withContext(Dispatchers.IO) { openEngine(app, model, options.backend, options.fast) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val message = Txt.bench.engineFailed(options.backend.code, e.message ?: e.javaClass.simpleName)
                    log(results, "${model.displayName}: $message")
                    for (run in modelRuns) {
                        append(resultFile, baseRow(model, run, device, options.backend, fresh) + mapOf("hata" to message))
                        finished++
                    }
                    onWritten(finished)
                    return@forEachIndexed
                }
            }
            try {
                for (run in modelRuns) {
                    waitCool(app, 0) { t -> progress(run, Txt.bench.cooling(t ?: "-")) }
                    val marker = File(results, MARKER)
                    marker.writeText(BenchMarker(resultFile.name, model.fileName, run.document.id, run.run).encode())
                    val runStarted = SystemClock.elapsedRealtime()
                    val row = try {
                        measure(app, run, session, fresh, options.backend, options.fast) { activity -> progress(run, activity) }
                    } catch (e: CancellationException) {
                        // Durdur'a basıldı: yarım ölçüm yazılmaz ve "uygulama kapandı" diye de kaydedilmez.
                        marker.delete()
                        throw e
                    }
                    append(resultFile, baseRow(model, run, device, options.backend, fresh) + row)
                    marker.delete()
                    durations += SystemClock.elapsedRealtime() - runStarted
                    finished++
                    onWritten(finished)
                    last = "${run.document.id} #${run.run}: " + (
                        (row["hata"] as? String)?.let { Txt.bench.lastFailed(it) }
                            ?: Txt.bench.lastDone(BenchCsv.format(row["toplam_sn"]), BenchCsv.format(row["token_sn"]))
                        )
                    log(results, "${model.displayName} ${run.document.id} #${run.run}: $last")
                }
            } finally {
                session?.close()
            }
        }
        log(results, "Bitti: $finished ölçüm")
        _state.value = State.Finished(finished, results.path)
        return finished
    }

    /** Açık bir motor ve nasıl açıldığı. */
    private class EngineSession(val engine: Engine, val backend: String, val fast: Boolean, val openSec: Double) {
        fun close() {
            runCatching { engine.close() }
        }
    }

    /**
     * Seçilen işlemciye göre modeli açar; uygulamadaki gibi önce hızlı tahminle, olmazsa onsuz dener. [useFast]
     * kapalıysa hızlı tahmin hiç denenmez.
     */
    private fun openEngine(app: Context, model: BenchModel, backend: BenchBackend, useFast: Boolean): EngineSession {
        val fast = if (useFast) LocalSummarizer.fastDecoding else null
        val attempts: List<Pair<Backend, SpeculativeDecodingConfig?>> = when (backend) {
            BenchBackend.App -> listOf(Backend.GPU() to fast, Backend.CPU() to fast, Backend.CPU() to null)
            BenchBackend.Cpu -> listOf(Backend.CPU() to fast, Backend.CPU() to null)
            BenchBackend.Gpu -> listOf(Backend.GPU() to fast, Backend.GPU() to null)
        }.distinctBy { (b, s) -> b.name to (s != null) }
        setBenchmarkFlag(true)
        var last: Throwable? = null
        for ((engineBackend, speculative) in attempts) {
            val candidate = Engine(LocalSummarizer.engineConfig(model.path, engineBackend, speculative))
            val t0 = SystemClock.elapsedRealtime()
            try {
                candidate.initialize()
                val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
                return EngineSession(candidate, engineBackend.name.lowercase(Locale.ROOT), speculative != null, seconds)
            } catch (e: Throwable) {
                runCatching { candidate.close() }
                last = e
            }
        }
        throw last ?: IllegalStateException(Txt.localAi.runFailed)
    }

    /** Bir belgenin özetini çıkarır ve ölçümleri sonuç satırının sütunlarıyla döner. */
    private suspend fun measure(
        app: Context,
        run: BenchRun,
        shared: EngineSession?,
        fresh: Boolean,
        backend: BenchBackend,
        useFast: Boolean,
        onActivity: (String) -> Unit,
    ): Map<String, Any?> {
        val started = SystemClock.elapsedRealtime()
        onActivity(Txt.bench.reading)
        val file = File(run.document.path)
        val kind = AiPolicy.kindOf(null, file.name) ?: return mapOf("hata" to Txt.ai.unsupportedType)
        // Uygulamadaki gibi: boyut sınırını aşan dosya açılmadan reddedilir.
        AiPolicy.localPrecheck(file.length())?.let { reason -> return mapOf("hata" to reason.message) }
        val doc = try {
            DocumentReader.read(app, file, kind)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return mapOf("hata" to Txt.bench.readFailed(e.message ?: e.javaClass.simpleName))
        }
        val readSec = (SystemClock.elapsedRealtime() - started) / 1000.0
        AiPolicy.localRejection(doc.stats)?.let { reason ->
            return mapOf("hata" to reason.message, "okuma_sn" to readSec, "kelime" to doc.stats.words)
        }
        val calls = mutableListOf<CallStat>()
        var openSec = shared?.openSec ?: 0.0
        var usedBackend = shared?.backend
        var usedFast = shared?.fast
        val sampler = MemorySampler(scope).also { it.start() }
        var summary = ""
        var error: String? = null
        try {
            summary = LocalSummaryPipeline(
                language = AppLanguage.Turkish,
                ask = { prompt, maxTokens ->
                    if (fresh) {
                        onActivity(Txt.bench.loadingModel)
                        val session = withContext(Dispatchers.IO) { openEngine(app, run.model, backend, useFast) }
                        openSec += session.openSec
                        usedBackend = session.backend
                        usedFast = session.fast
                        try {
                            ask(session.engine, prompt, maxTokens, calls)
                        } finally {
                            session.close()
                        }
                    } else {
                        ask(shared!!.engine, prompt, maxTokens, calls)
                    }
                },
                onStep = { done, total -> onActivity(Txt.bench.step(done, total)) },
            ).summarize(doc.text)
            if (summary.isBlank()) error = Txt.bench.emptySummary
        } catch (e: CancellationException) {
            sampler.stop()
            throw e
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        }
        val peak = sampler.stop()
        val totals = RunTotals.of(calls)
        return mapOf(
            "toplam_sn" to (SystemClock.elapsedRealtime() - started) / 1000.0,
            "okuma_sn" to readSec,
            "ozet" to summary,
            "hata" to error,
            "ilk_token_sn" to totals.firstTtftSec,
            "cikti_token" to totals.outputTokens,
            "girdi_token" to totals.inputTokens,
            "token_sn" to totals.decodeTokensPerSec,
            "prefill_token_sn" to totals.prefillTokensPerSec,
            "llm_cagrisi" to totals.calls,
            "motor_acilis_sn" to openSec,
            "arka_uc" to (usedBackend ?: backend.code),
            "hizli_tahmin" to usedFast,
            "tepe_bellek_mb" to peak.pssMb,
            "tepe_rss_mb" to peak.rssMb,
            "tepe_grafik_mb" to peak.graphicsMb,
            "pil_sicaklik_c" to BenchProbe.batteryTempC(app),
            "pil_yuzde" to BenchProbe.batteryPercent(app),
            "isil_durum" to BenchProbe.thermalStatus(app),
            "kelime" to doc.stats.words,
            "notlar" to if (BenchProbe.isCharging(app)) Txt.bench.chargingNote else null,
        )
    }

    /** Modele tek istek gönderir (uygulamadaki gibi) ve LiteRT-LM'in ölçümlerini [calls]'a ekler. */
    @OptIn(ExperimentalApi::class)
    private suspend fun ask(engine: Engine, prompt: String, maxTokens: Int, calls: MutableList<CallStat>): String =
        withContext(Dispatchers.IO) {
            val conversation = engine.createConversation(LocalSummarizer.conversationConfig(AppLanguage.Turkish, maxTokens))
            try {
                val t0 = SystemClock.elapsedRealtime()
                val text = coroutineScope {
                    val reply = async {
                        try {
                            conversation.sendMessage(prompt).toString()
                        } catch (e: Exception) {
                            if (!isActive) throw CancellationException("Ölçüm durduruldu") else throw e
                        }
                    }
                    try {
                        reply.await()
                    } catch (e: CancellationException) {
                        runCatching { conversation.cancelProcess() }
                        throw e
                    }
                }
                val wall = SystemClock.elapsedRealtime() - t0
                val info = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
                calls += CallStat(
                    wallMs = wall,
                    ttftSec = info?.timeToFirstTokenInSecond?.takeIf { it > 0 },
                    prefillTokens = info?.lastPrefillTokenCount?.takeIf { it > 0 },
                    decodeTokens = info?.lastDecodeTokenCount?.takeIf { it > 0 },
                    prefillTokensPerSec = info?.lastPrefillTokensPerSecond?.takeIf { it > 0 },
                    decodeTokensPerSec = info?.lastDecodeTokensPerSecond?.takeIf { it > 0 },
                )
                text
            } finally {
                runCatching { conversation.close() }
            }
        }

    @OptIn(ExperimentalApi::class)
    private fun setBenchmarkFlag(on: Boolean) {
        runCatching { ExperimentalFlags.enableBenchmark = on }
    }

    /** Pil sıcaklığı hedefin altına inene kadar (en az [minMs], en çok [Cooldown.MAX_MS]) bekler. */
    private suspend fun waitCool(app: Context, minMs: Long, onWait: (String?) -> Unit) {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val waited = SystemClock.elapsedRealtime() - start
            val temp = BenchProbe.batteryTempC(app)
            if (waited >= minMs && !Cooldown.shouldWait(temp, waited)) return
            if (waited >= Cooldown.MAX_MS && waited >= minMs) return
            onWait(temp?.let { BenchCsv.format(it) })
            delay(2_000)
        }
    }

    private fun baseRow(
        model: BenchModel,
        run: BenchRun,
        device: String,
        backend: BenchBackend,
        fresh: Boolean,
    ): Map<String, Any?> = mapOf(
        "model" to model.displayName,
        "model_surumu" to model.fileName,
        "niceleme" to BenchNames.quantization(model.fileName),
        "cihaz" to device,
        "belge_id" to run.document.id,
        "calistirma" to run.run,
        "tarih" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date()),
        "arka_uc" to backend.code,
        "motor_yenileme" to fresh,
    )

    /** Önceki çalıştırmada uygulama bir ölçümün ortasında kapandıysa o ölçümü hatalı olarak kaydeder. */
    private fun recoverCrash(results: File, device: String) {
        val marker = File(results, MARKER)
        val info = marker.takeIf { it.exists() }?.readText()?.let(BenchMarker::decode)
        marker.delete()
        if (info == null) return
        val model = BenchModel(info.modelFile, info.modelFile, 0)
        append(
            File(results, info.resultFile),
            mapOf(
                "model" to model.displayName, "model_surumu" to info.modelFile, "cihaz" to device,
                "belge_id" to info.documentId, "calistirma" to info.run,
                "tarih" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date()),
                "hata" to Txt.bench.appClosed,
            ),
        )
        log(results, "${model.displayName} ${info.documentId} #${info.run}: ${Txt.bench.appClosed}")
    }

    private fun append(file: File, row: Map<String, Any?>) {
        val header = !file.exists() || file.length() == 0L
        file.appendText((if (header) BenchCsv.header else "") + BenchCsv.line(row))
    }

    private fun log(results: File, text: String) {
        runCatching {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())
            File(results, LOG).appendText("$time $text\n")
        }
    }
}
