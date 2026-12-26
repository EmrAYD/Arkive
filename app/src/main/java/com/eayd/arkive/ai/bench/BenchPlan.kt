package com.eayd.arkive.ai.bench

import java.util.Locale

/**
 * Model ölçümünün Android'e bağlı olmayan kuralları: model adları, çalıştırma planı, sonuç dosyası (CSV) ve
 * ölçümlerin toplanması. Testlerle denenir.
 */

/** Ölçülecek model dosyası. */
data class BenchModel(val path: String, val fileName: String, val sizeBytes: Long) {
    val displayName: String get() = BenchNames.displayName(fileName)
}

/** Veri setindeki bir belge; [id] dosya adının "_" öncesidir (T01, S05). */
data class BenchDocument(val id: String, val path: String, val fileName: String)

/** Modelin hangi işlemcide çalışacağı. */
enum class BenchBackend(val code: String) {
    /** Uygulamadaki gibi: önce GPU, olmazsa CPU. */
    App("uygulama"),
    Cpu("cpu"),
    Gpu("gpu"),
}

/** Tek bir ölçüm: hangi model, hangi belge, kaçıncı tekrar. */
data class BenchRun(val model: BenchModel, val document: BenchDocument, val run: Int)

object BenchNames {
    private val KNOWN = listOf(
        // Aralık 2026'da yenilenen dosya; sonuçları önceki dosyanınkiyle karışmasın diye ayrı ad alır.
        Regex("gemma-?4-?e2b-it-20261214", RegexOption.IGNORE_CASE) to "Gemma 4 E2B yeni dosya",
        Regex("gemma-?4-?e2b", RegexOption.IGNORE_CASE) to "Gemma 4 E2B",
        Regex("gemma-?4-?e4b", RegexOption.IGNORE_CASE) to "Gemma 4 E4B",
        Regex("qwen3\\.5-?2b", RegexOption.IGNORE_CASE) to "Qwen3.5 2B",
        Regex("qwen3\\.5-?4b", RegexOption.IGNORE_CASE) to "Qwen3.5 4B",
        Regex("ministral-?3-?3b", RegexOption.IGNORE_CASE) to "Ministral 3 3B",
    )

    /** Dosya adından okunur model adı; tanınmayan dosyada uzantısız dosya adı. */
    fun displayName(fileName: String): String =
        KNOWN.firstOrNull { (pattern, _) -> pattern.containsMatchIn(fileName) }?.second
            ?: fileName.substringBeforeLast('.')

    /** Dosya adındaki niceleme bilgisi (int4, int8, q4...); yoksa boş. */
    fun quantization(fileName: String): String {
        val name = fileName.lowercase(Locale.ROOT)
        return when {
            "mixed_int4" in name -> "mixed int4"
            "int8" in name -> "int8"
            "int4" in name -> "int4"
            Regex("q4_block\\d+").containsMatchIn(name) -> "int4 (blok)"
            Regex("\\bq\\d").containsMatchIn(name) -> Regex("q\\d[\\w]*").find(name)?.value.orEmpty()
            else -> ""
        }
    }

    /**
     * Model her istekte yeniden yüklenmeli mi. Qwen3.5'in LiteRT-LM dosyaları, aynı motorda açılan yeni konuşmada
     * önceki konuşmanın durumunu taşıyabildiği için her konuşmaya yeni motor öneriyor.
     */
    fun prefersFreshEngine(fileName: String): Boolean = fileName.lowercase(Locale.ROOT).startsWith("qwen3.5")

    /** Belge dosyasının kimliği (T01_apartman_duyurusu.txt -> T01). */
    fun documentId(fileName: String): String = fileName.substringBefore('_').substringBeforeLast('.')

    /** Sonuç dosyasının adı: model, arka uç ve hızlı tahmin kapalıysa "_tahminsiz", dosya adına uygun karakterlerle. */
    fun resultFileName(model: BenchModel, backend: BenchBackend, fast: Boolean = true): String =
        "${safe(model.displayName)}_${backend.code}${if (fast) "" else "_tahminsiz"}.csv"

    private fun safe(text: String): String =
        text.replace(Regex("[^A-Za-z0-9.]+"), "_").trim('_').ifEmpty { "model" }
}

object BenchPlan {
    /** Yapılacak ölçümler; [done] içindeki (sonuç dosyası, belge, tekrar) üçlüleri atlanır. */
    fun runs(
        models: List<BenchModel>,
        documents: List<BenchDocument>,
        repeats: Int,
        backend: BenchBackend,
        done: Map<String, Set<Pair<String, Int>>>,
        fast: Boolean = true,
    ): List<BenchRun> = models.flatMap { model ->
        val skip = done[BenchNames.resultFileName(model, backend, fast)].orEmpty()
        documents.sortedBy { it.id }.flatMap { doc ->
            (1..repeats).filter { (doc.id to it) !in skip }.map { BenchRun(model, doc, it) }
        }
    }
}

/** Tek bir modele isteğin ölçümü. Bilinmeyen değerler null. */
data class CallStat(
    val wallMs: Long,
    val ttftSec: Double? = null,
    val prefillTokens: Int? = null,
    val decodeTokens: Int? = null,
    val prefillTokensPerSec: Double? = null,
    val decodeTokensPerSec: Double? = null,
)

/** Bir özetin bütün isteklerinin toplamı. */
data class RunTotals(
    val calls: Int,
    val firstTtftSec: Double?,
    val inputTokens: Int?,
    val outputTokens: Int?,
    /** Üretim hızı: toplam üretilen belirteç / toplam üretim süresi. */
    val decodeTokensPerSec: Double?,
    val prefillTokensPerSec: Double?,
) {
    companion object {
        fun of(calls: List<CallStat>): RunTotals {
            fun weighted(tokens: (CallStat) -> Int?, speed: (CallStat) -> Double?): Double? {
                val known = calls.filter { (tokens(it) ?: 0) > 0 && (speed(it) ?: 0.0) > 0.0 }
                if (known.isEmpty()) return null
                val totalTokens = known.sumOf { tokens(it)!! }
                val totalSeconds = known.sumOf { tokens(it)!! / speed(it)!! }
                return totalTokens / totalSeconds
            }
            return RunTotals(
                calls = calls.size,
                firstTtftSec = calls.firstOrNull()?.ttftSec,
                inputTokens = calls.mapNotNull { it.prefillTokens }.takeIf { it.size == calls.size && it.isNotEmpty() }?.sum(),
                outputTokens = calls.mapNotNull { it.decodeTokens }.takeIf { it.size == calls.size && it.isNotEmpty() }?.sum(),
                decodeTokensPerSec = weighted({ it.decodeTokens }, { it.decodeTokensPerSec }),
                prefillTokensPerSec = weighted({ it.prefillTokens }, { it.prefillTokensPerSec }),
            )
        }
    }
}

/** Ölçümler arasında telefonun soğumasını bekleme kuralı. */
object Cooldown {
    /** Pil sıcaklığı bunun altına inince sonraki ölçüme geçilir. */
    const val TARGET_C = 35.0

    /** En az bekleme; ölçümler arka arkaya başlamasın. */
    const val MIN_MS = 5_000L

    /** En çok bekleme; telefon soğumasa da ölçüm sürer ve sıcaklık sonuca yazılır. */
    const val MAX_MS = 120_000L

    fun shouldWait(batteryTempC: Double?, waitedMs: Long): Boolean = when {
        waitedMs < MIN_MS -> true
        waitedMs >= MAX_MS -> false
        batteryTempC == null -> false
        else -> batteryTempC >= TARGET_C
    }
}

/** Sonuç dosyası. Sütunlar veri setindeki sonuclar/sablon.csv ile aynı, telefona özgü sütunlar sondadır. */
object BenchCsv {
    val COLUMNS = listOf(
        "model", "model_surumu", "niceleme", "cihaz", "belge_id", "calistirma", "tarih", "ilk_token_sn", "toplam_sn",
        "cikti_token", "token_sn", "tepe_bellek_mb", "ozet", "hata", "sadakat", "kapsam", "ozluk", "hakem",
        "insan_kontrolu", "notlar", "arka_uc", "hizli_tahmin", "motor_yenileme", "motor_acilis_sn", "okuma_sn",
        "llm_cagrisi", "girdi_token", "prefill_token_sn", "tepe_rss_mb", "tepe_grafik_mb", "pil_sicaklik_c",
        "pil_yuzde", "isil_durum", "kelime",
    )

    val header: String = COLUMNS.joinToString(",") + "\n"

    /** Bir satır; bilinmeyen sütunlar boş kalır. */
    fun line(values: Map<String, Any?>): String {
        require(values.keys.all { it in COLUMNS }) { "bilinmeyen sütun: ${values.keys - COLUMNS.toSet()}" }
        return COLUMNS.joinToString(",") { escape(format(values[it])) } + "\n"
    }

    /** Ondalık ayırıcı noktadır; böylece dosya her dilde aynı okunur. */
    fun format(value: Any?): String = when (value) {
        null -> ""
        is Double -> if (value.isNaN() || value.isInfinite()) "" else String.format(Locale.ROOT, "%.2f", value)
        is Float -> format(value.toDouble())
        is Boolean -> if (value) "1" else "0"
        else -> value.toString()
    }

    fun escape(text: String): String =
        if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + text.replace("\"", "\"\"") + "\"" else text

    /** CSV metnini satırlara ve hücrelere ayırır (tırnak içindeki virgül ve satır sonu korunur). */
    fun parse(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { row.add(cell.toString()); cell.clear() }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row.add(cell.toString()); cell.clear()
                    if (row.any { it.isNotEmpty() }) rows.add(row)
                    row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            row.add(cell.toString())
            if (row.any { it.isNotEmpty() }) rows.add(row)
        }
        return rows
    }

    /**
     * Hata yazılmış satırları çıkarır; ölçüm yeniden başlatılınca bu ölçümler baştan denenir ve yeni sonuç (ya da
     * yeni hata) yazılır. İkinci değer çıkarılan satır sayısıdır.
     */
    fun withoutErrors(text: String): Pair<String, Int> {
        val rows = parse(text)
        if (rows.isEmpty()) return text to 0
        val head = rows.first()
        val error = head.indexOf("hata")
        if (error < 0) return text to 0
        val keep = rows.drop(1).filter { it.getOrNull(error).isNullOrBlank() }
        val removed = rows.size - 1 - keep.size
        if (removed == 0) return text to 0
        return (listOf(head) + keep).joinToString("") { row -> row.joinToString(",") { escape(it) } + "\n" } to removed
    }

    /** Dosyada sonucu (ya da hatası) yazılmış (belge, tekrar) çiftleri. */
    fun doneKeys(text: String): Set<Pair<String, Int>> {
        val rows = parse(text)
        if (rows.isEmpty()) return emptySet()
        val head = rows.first()
        val doc = head.indexOf("belge_id")
        val run = head.indexOf("calistirma")
        if (doc < 0 || run < 0) return emptySet()
        return rows.drop(1).mapNotNull { r ->
            val id = r.getOrNull(doc)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val n = r.getOrNull(run)?.toIntOrNull() ?: return@mapNotNull null
            id to n
        }.toSet()
    }
}

/** Ölçüm sırasında uygulama kapanırsa (ör. bellek yetmediği için) hangi ölçümün yarım kaldığını tutan kayıt. */
data class BenchMarker(val resultFile: String, val modelFile: String, val documentId: String, val run: Int) {
    fun encode(): String = listOf(resultFile, modelFile, documentId, run).joinToString("|")

    companion object {
        fun decode(text: String): BenchMarker? {
            val parts = text.trim().split('|')
            if (parts.size != 4 || parts.take(3).any { it.isEmpty() }) return null
            val run = parts[3].toIntOrNull() ?: return null
            return BenchMarker(parts[0], parts[1], parts[2], run)
        }
    }
}

/** Ekranda gösterilen süreler. */
object BenchFormat {
    fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    /** Kalan süre tahmini: bitenlerin ortalaması x kalan ölçüm sayısı; veri yoksa null. */
    fun remainingMs(finishedMs: List<Long>, remainingRuns: Int): Long? =
        if (finishedMs.isEmpty()) null else finishedMs.average().toLong() * remainingRuns
}
