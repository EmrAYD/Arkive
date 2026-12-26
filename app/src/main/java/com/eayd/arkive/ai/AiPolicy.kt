package com.eayd.arkive.ai

import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.formatBytes

/**
 * Özetlenebilen dosya türleri. Docx eski .doc, Xlsx eski .xls, Pptx eski .ppt dosyalarını da kapsar. [Audio] yalnızca
 * sunucuda özetlenir: konuşmayı yazıya çeviren model (Whisper) oradadır.
 */
enum class SummarizableKind { Text, Pdf, Docx, Xlsx, Pptx, Audio }

/** Telefonda açılan belgenin kelime, sayfa ve görsel sayısı. Sayfa sayısı bilinmiyorsa null. */
data class DocumentStats(val words: Int, val pages: Int?, val images: Int)

/** Dosyanın telefonda özetlenememe nedeni. */
enum class LocalRejection {
    TooBig,
    TooManyPages,
    ImageHeavy,
    NoText,
    ServerOnlyAudio,
    ;

    val message: String
        get() = when (this) {
            TooBig -> Txt.ai.rejectTooBig
            TooManyPages -> Txt.ai.rejectTooManyPages(AiPolicy.LOCAL_MAX_PAGES)
            ImageHeavy -> Txt.ai.rejectImageHeavy
            NoText -> Txt.ai.rejectNoText
            ServerOnlyAudio -> Txt.ai.rejectAudio
        }
}

/** Profildeki "Yapay zeka işlem yeri" ayarı. Ücretsiz planda her zaman [Local] geçerlidir. */
enum class AiMode {
    /** Yalnızca telefonda. */
    Local,

    /** Her zaman sunucuda. */
    Cloud,

    /** Küçük dosyalar telefonda, gerisi sunucuda. */
    Hybrid,
    ;

    val allowsLocal: Boolean get() = this != Cloud
    val allowsCloud: Boolean get() = this != Local

    val label: String
        get() = when (this) {
            Local -> Txt.aiMode.local
            Cloud -> Txt.aiMode.cloud
            Hybrid -> Txt.aiMode.hybrid
        }

    val description: String
        get() = when (this) {
            Local -> Txt.aiMode.localDetail(formatBytes(AiPolicy.LOCAL_MAX_BYTES), AiPolicy.LOCAL_MAX_PAGES)
            Cloud -> Txt.aiMode.cloudDetail
            Hybrid -> Txt.aiMode.hybridDetail(formatBytes(AiPolicy.LOCAL_MAX_BYTES), AiPolicy.LOCAL_MAX_PAGES)
        }
}

/** Dosyanın nerede özetleneceği. */
enum class SummaryRoute {
    /** Yalnızca telefonda. */
    PhoneOnly,

    /** Önce telefonda, olmazsa bulutta. */
    PhoneThenCloud,

    /** Doğrudan bulutta. */
    Cloud,
}

/** Yapay zeka özetlemesinin kuralları. Android'e bağlı değil, testlerle denenir. */
object AiPolicy {

    /**
     * Telefonda özetlenebilecek en büyük dosya; ücretsiz plandaki dosya başına sınırla aynıdır. Özetin süresini dosyanın
     * boyutu değil metninin uzunluğu belirler; resimli bir belge büyük olsa da kısa sürede özetlenir.
     */
    const val LOCAL_MAX_BYTES: Long = 10L * 1024 * 1024

    /**
     * Telefonda özetlenebilecek en uzun belge (kelime). Belge 7.000 karakterlik bölümlere ayrılır ve süreyi bölüm sayısı
     * belirler: orta sınıf bir telefonda (saniyede ~300 belirteç okuma, ~9 belirteç yazma) bu uzunluk yaklaşık 5
     * dakikalık özete karşılık gelir, üst sınıf bir telefonda yaklaşık 2 dakikaya.
     */
    const val LOCAL_MAX_WORDS: Int = 10_000

    /** Sınır kullanıcıya sayfayla anlatılırken bir sayfanın kaç kelime sayıldığı. */
    const val WORDS_PER_PAGE: Int = 500

    /** Kullanıcıya gösterilen sayfa sınırı. */
    const val LOCAL_MAX_PAGES: Int = LOCAL_MAX_WORDS / WORDS_PER_PAGE

    /** Bundan çok sayfalı PDF'in metni telefonda hiç çıkarılmaz; okuma uzun sürer ve bellek zorlanır. */
    const val LOCAL_MAX_PDF_PAGES: Int = 100

    /** İnternetsiz de açılabilsin diye listeden arka planda telefona alınan dosyaların en büyüğü. */
    const val PREFETCH_MAX_BYTES: Long = 1L * 1024 * 1024

    /** Bundan az görseli olan PDF görsel ağırlıklı sayılmaz. */
    const val IMAGE_HEAVY_MIN_IMAGES: Int = 4

    /** Sayfa başına bundan fazla görsel varsa PDF görsel ağırlıklıdır. */
    const val IMAGE_HEAVY_PER_PAGE: Double = 0.5

    /** Sayfa başına bundan az kelime varsa PDF taranmış sayılır. */
    const val SCANNED_MIN_WORDS_PER_PAGE: Int = 20

    /** Dosyayı açmadan, türüne ve boyutuna bakarak telefona uygun olup olmadığını söyler. */
    fun localPrecheck(sizeBytes: Long, kind: SummarizableKind? = null): LocalRejection? = when {
        kind == SummarizableKind.Audio -> LocalRejection.ServerOnlyAudio
        sizeBytes > LOCAL_MAX_BYTES -> LocalRejection.TooBig
        else -> null
    }

    /**
     * Dosyanın telefonda mı bulutta mı özetleneceğini seçer.
     *
     * Model hazır değilse "Yerel + Bulut" da buluta gider.
     */
    fun route(
        mode: AiMode,
        modelReady: Boolean,
        sizeBytes: Long,
        kind: SummarizableKind? = null,
    ): SummaryRoute = when (mode) {
        AiMode.Local -> SummaryRoute.PhoneOnly
        AiMode.Cloud -> SummaryRoute.Cloud
        AiMode.Hybrid ->
            if (modelReady && localPrecheck(sizeBytes, kind) == null) SummaryRoute.PhoneThenCloud else SummaryRoute.Cloud
    }

    /** Bu dosya için telefonda model gerekiyor mu. */
    fun wantsModel(mode: AiMode, sizeBytes: Long, kind: SummarizableKind? = null): Boolean =
        mode.allowsLocal && localPrecheck(sizeBytes, kind) == null

    /** Açılan belge telefonda özetlenemiyorsa nedenini döner, uygunsa null. */
    fun localRejection(stats: DocumentStats): LocalRejection? = when {
        stats.words > LOCAL_MAX_WORDS || (stats.pages ?: 0) > LOCAL_MAX_PDF_PAGES -> LocalRejection.TooManyPages
        isImageHeavy(stats) -> LocalRejection.ImageHeavy
        stats.words == 0 -> LocalRejection.NoText
        else -> null
    }

    /** Belge çok görselli ya da taranmış mı. */
    fun isImageHeavy(stats: DocumentStats): Boolean {
        if (stats.images <= 0) return false
        val pages = stats.pages?.coerceAtLeast(1)
        val manyImages = stats.images >= IMAGE_HEAVY_MIN_IMAGES &&
            (pages == null || stats.images.toDouble() / pages > IMAGE_HEAVY_PER_PAGE)
        val scanned = pages != null && stats.words.toDouble() / pages < SCANNED_MIN_WORDS_PER_PAGE
        return manyImages || scanned
    }

    private val textExtensions = setOf(
        "txt", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml", "log", "ini", "conf", "html", "htm",
    )

    private val wordMimeTypes = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/msword",
        "application/vnd.ms-word",
    )

    private val wordExtensions = setOf("docx", "doc", "dot")

    private val excelMimeTypes = setOf(
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
        "application/vnd.ms-excel.sheet.macroenabled.12",
        "application/vnd.ms-excel.template.macroenabled.12",
    )

    private val excelExtensions = setOf("xlsx", "xlsm", "xltx", "xltm", "xls", "xlt")

    private val powerPointMimeTypes = setOf(
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.openxmlformats-officedocument.presentationml.template",
        "application/vnd.ms-powerpoint.presentation.macroenabled.12",
        "application/vnd.ms-powerpoint.slideshow.macroenabled.12",
        "application/vnd.ms-powerpoint.template.macroenabled.12",
    )

    private val powerPointExtensions = setOf("pptx", "pptm", "ppsx", "ppsm", "potx", "potm", "ppt", "pps", "pot")

    private val audioExtensions = setOf(
        "mp3", "m4a", "m4b", "aac", "wav", "ogg", "oga", "opus", "flac", "amr", "wma", "aif", "aiff",
    )

    /** Ses türünde gelen ama konuşma içermeyen dosyalar: nota (MIDI) ve çalma listeleri. */
    private val notSpeechMimeTypes = setOf(
        "audio/midi", "audio/x-midi", "audio/mid", "audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls",
    )

    /**
     * Özetlenebilen türler. Bir türü kapatmak için buradan çıkarın; backend'deki SUMMARY_FILE_KINDS (ses için
     * AUDIO_SUMMARY_ENABLED) ile aynı olmalı.
     */
    val SUPPORTED_KINDS: Set<SummarizableKind> = setOf(
        SummarizableKind.Text,
        SummarizableKind.Pdf,
        SummarizableKind.Docx,
        SummarizableKind.Xlsx,
        SummarizableKind.Pptx,
        SummarizableKind.Audio,
    )

    /**
     * Dosyanın özetlenebilir türü; desteklenmiyorsa null. Önce uzantıya, tanınmazsa türe bakılır; böylece ör. Excel
     * türüyle gelen .csv düz metin sayılır. Backend'deki kind_of ile aynıdır.
     */
    fun kindOf(mimeType: String?, fileName: String): SummarizableKind? {
        val mime = mimeType?.lowercase().orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val kind = when {
            ext == "pdf" -> SummarizableKind.Pdf
            ext in wordExtensions -> SummarizableKind.Docx
            ext in excelExtensions -> SummarizableKind.Xlsx
            ext in powerPointExtensions -> SummarizableKind.Pptx
            ext in textExtensions -> SummarizableKind.Text
            ext in audioExtensions -> SummarizableKind.Audio
            mime == "application/pdf" -> SummarizableKind.Pdf
            mime in wordMimeTypes -> SummarizableKind.Docx
            mime in excelMimeTypes -> SummarizableKind.Xlsx
            mime in powerPointMimeTypes -> SummarizableKind.Pptx
            mime.startsWith("text/") -> SummarizableKind.Text
            mime == "application/ogg" || (mime.startsWith("audio/") && mime !in notSpeechMimeTypes) -> SummarizableKind.Audio
            else -> null
        }
        return kind?.takeIf { it in SUPPORTED_KINDS }
    }
}
