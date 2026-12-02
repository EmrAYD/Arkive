package com.eayd.arkive.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.eayd.arkive.ai.DocumentReader
import com.eayd.arkive.ai.InputCache
import com.eayd.arkive.data.ApiClient
import com.eayd.arkive.data.AppSettings
import com.eayd.arkive.data.FileDownloader
import com.eayd.arkive.data.FileDto
import com.eayd.arkive.data.ListCache
import com.eayd.arkive.data.NetworkPolicy
import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.android.AndroidFonts
import com.eayd.arkive.doc.android.DisplayListSource
import com.eayd.arkive.doc.android.DocBitmaps
import com.eayd.arkive.doc.android.ImageSources
import com.eayd.arkive.doc.android.PageSource
import com.eayd.arkive.doc.android.PdfSource
import com.eayd.arkive.doc.view.PageViewMode
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import com.eayd.arkive.utils.PreviewKind
import com.eayd.arkive.utils.fileNameForSharing
import com.eayd.arkive.utils.formatBytes
import com.eayd.arkive.utils.mimeTypeForOpening
import com.eayd.arkive.utils.previewKind
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Ön izleme ekranında gösterilecek içerik. */
sealed interface PreviewContent {
    /**
     * Sayfa sayfa gösterilen içerik: PDF, resim, belgeler (Word, RTF, OpenDocument metin ve çizim, EPUB), sunular
     * (PowerPoint, OpenDocument sunu) ve tablolar (Excel, OpenDocument tablo). [incomplete] gösterilemeyen içerik
     * olduğunu söyler.
     */
    class Pages(val source: PageSource, val mode: PageViewMode, val incomplete: Boolean = false) : PreviewContent
    class Text(val text: String, val truncated: Boolean) : PreviewContent
    /** Dosya parolalı; parola girilince açılır. */
    data object PasswordProtected : PreviewContent
    /** Video ya da ses; indirilmeden akıştan oynatılır. */
    class Media(val url: String, val isAudio: Boolean) : PreviewContent
    /** Ön izleme yapılamıyor; neden ve "İndir" düğmesi gösterilir. */
    class NoPreview(val reason: String) : PreviewContent
}

sealed interface PreviewState {
    /** [progress] null ise belirsiz gösterge, değilse 0f..1f. */
    data class Loading(val progress: Float? = null) : PreviewState
    data class Error(val message: String) : PreviewState
    class Ready(val file: FileDto, val content: PreviewContent) : PreviewState
}

/** Ön izlemenin 3 nokta menüsünden açılan pencereler. */
enum class PreviewDialog { Rename, Move, Info, Delete, Password }

/** Başka bir uygulamada açılmak üzere hazırlanmış kopya ve bildirilecek türü. */
class ExternalFile(val file: File, val mimeType: String)

/** Dosya başka bir uygulamada açılabilir mi: Excel ve PowerPoint dosyaları. */
fun canOpenElsewhere(file: FileDto): Boolean =
    previewKind(file.mimeType, file.name).let { it == PreviewKind.Excel || it == PreviewKind.PowerPoint }

/** Tek bir dosyanın ön izlemesini hazırlar: dosyayı indirir ya da akışını hazırlar ve türüne göre açar. */
class PreviewViewModel(
    private val fileId: String,
    cacheDir: File,
) : ViewModel() {

    private val _state = MutableStateFlow<PreviewState>(PreviewState.Loading())
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    /** Üst çubuktaki dosya adı; içerik hazır olmadan dolar. */
    private val _title = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = _title.asStateFlow()

    /** Kısa bildirim. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Açık pencere ve kaydetme durumu. */
    val dialogs = DialogHost<PreviewDialog>(viewModelScope)

    private val storage = StorageLimitLoader(viewModelScope)

    /** Hesabın toplam kotası; yüklenene kadar null. */
    val storageLimit: StateFlow<Long?> = storage.limit

    /** Dosya silindi; ekran listeye dönmeli. */
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    private val tempFile = File(cacheDir, "preview/$fileId")
    private val unlockedFile = File(cacheDir, "preview/$fileId.unlocked")
    private val openDir = File(cacheDir, "open")

    /** Açık sayfa kaynağı; ekran kapanınca ya da yenisi açılınca kapatılır. */
    private var pages: PageSource? = null

    /** Ön izlenen dosyanın telefondaki ham kopyası (indirilen ya da çevrimdışı kayıtlı); yoksa null. */
    private var source: File? = null

    /** Eksik ön izlemede başka uygulama bir kez önerilir. */
    private var offered = false

    /** Başka uygulamada açılmaya hazır kopya; ekran açınca [externalHandled] çağrılır. */
    private val _external = MutableStateFlow<ExternalFile?>(null)
    val external: StateFlow<ExternalFile?> = _external.asStateFlow()

    /** Kopya hazırlanıyor (gerekirse indiriliyor). */
    private val _preparing = MutableStateFlow(false)
    val preparing: StateFlow<Boolean> = _preparing.asStateFlow()

    /** Parola bekleyen dosya ve türü. */
    private var locked: Pair<PreviewKind, File>? = null
    private var job: Job? = null

    init {
        AndroidFonts.ensure(AppSettings.appContext)
        load()
    }

    fun load() {
        job?.cancel()
        _state.value = PreviewState.Loading()
        job = launchCatching(onError = { _state.value = PreviewState.Error(it) }) {
            val file = try {
                ApiClient.api.getFile(fileId)
            } catch (e: IOException) {
                val offline = withContext(Dispatchers.IO) {
                    ListCache.findFile(fileId)
                        ?.let { f -> InputCache.get(f.id, f.size)?.let { f to it } }
                } ?: throw IOException(Txt.preview.offlineNotSaved, e)
                _title.value = offline.first.name
                show(offline.first, buildContent(offline.first, offline.second))
                return@launchCatching
            }
            _title.value = file.name
            show(file, buildContent(file))
        }
    }

    private fun show(file: FileDto, content: PreviewContent) {
        _state.value = PreviewState.Ready(file, content)
        if (content is PreviewContent.PasswordProtected) dialogs.open(PreviewDialog.Password)
        offerOtherApp(file, content)
    }

    /**
     * Excel ya da PowerPoint ön izlemesi eksik kalıyorsa (grafik, video, okunamayan bölüm ya da hiç açılamadıysa)
     * dosyayı bir kez başka uygulamada açmayı önerir; hangi uygulamayla açılacağını Android sorar.
     */
    private fun offerOtherApp(file: FileDto, content: PreviewContent) {
        if (offered || source == null || !canOpenElsewhere(file)) return
        val missing = when (content) {
            is PreviewContent.Pages -> content.incomplete
            is PreviewContent.NoPreview -> true
            else -> false
        }
        if (missing) {
            offered = true
            openElsewhere()
        }
    }

    /** Dosyanın kopyasını hazırlar (telefonda yoksa indirir) ve başka uygulamada açılmak üzere [external]'a koyar. */
    fun openElsewhere() {
        val file = (_state.value as? PreviewState.Ready)?.file ?: return
        if (_preparing.value) return
        _preparing.value = true
        launchCatching(onError = { _preparing.value = false; showNotice(it) }) {
            val original = source?.takeIf { it.isFile } ?: downloadForOpening(file)
            val copy = withContext(Dispatchers.IO) { copyForOpening(original, file) }
            _preparing.value = false
            _external.value = ExternalFile(copy, mimeTypeForOpening(file.mimeType, file.name))
        }
    }

    fun externalHandled() {
        _external.value = null
    }

    private suspend fun downloadForOpening(file: FileDto): File {
        if (file.size > MAX_EXTERNAL_BYTES) throw IOException(Txt.preview.tooBigToOpen(formatBytes(file.size)))
        NetworkPolicy.requireAllowed()
        val url = ApiClient.api.getDownloadUrl(fileId).url
        tempFile.parentFile?.mkdirs()
        FileDownloader.downloadTo(url, tempFile, MAX_EXTERNAL_BYTES) { }
        source = tempFile
        return tempFile
    }

    /**
     * Başka uygulamaya verilecek kopya: dosyanın kendi adıyla "open/<kimlik>/" altında. Uygulama dosyayı
     * ekrandan ayrıldıktan sonra da okuyabileceği için kopya hemen silinmez; eski kopyalar burada temizlenir.
     */
    private fun copyForOpening(original: File, file: FileDto): File {
        val now = System.currentTimeMillis()
        openDir.listFiles()?.forEach { if (now - it.lastModified() > STALE_COPY_MS) it.deleteRecursively() }
        val dir = File(openDir, fileId).apply { mkdirs() }
        val target = File(dir, fileNameForSharing(file.name))
        original.copyTo(target, overwrite = true)
        target.setLastModified(now)
        dir.setLastModified(now)
        return target
    }

    /** İçeriği hazırlar; [local] verilirse telefondaki kopyadan, internetsiz. */
    private suspend fun buildContent(file: FileDto, local: File? = null): PreviewContent {
        val kind = previewKind(file.mimeType, file.name)
        if (kind == PreviewKind.None) {
            return PreviewContent.NoPreview(Txt.preview.unsupportedType)
        }

        val limit = when (kind) {
            PreviewKind.Image -> MAX_IMAGE_BYTES
            PreviewKind.Pdf -> MAX_PDF_BYTES
            PreviewKind.Word -> MAX_WORD_BYTES
            PreviewKind.Document -> MAX_DOCUMENT_BYTES
            PreviewKind.Excel, PreviewKind.PowerPoint -> MAX_OFFICE_BYTES
            else -> Long.MAX_VALUE
        }
        if (file.size > limit) {
            return PreviewContent.NoPreview(Txt.preview.tooBig(formatBytes(file.size)))
        }

        if (local != null) {
            source = local
            return buildLocalContent(kind, local)
        }

        NetworkPolicy.requireAllowed()
        val url = ApiClient.api.getDownloadUrl(fileId).url

        return when (kind) {
            PreviewKind.Video -> PreviewContent.Media(url, isAudio = false)
            PreviewKind.Audio -> PreviewContent.Media(url, isAudio = true)

            PreviewKind.Text -> {
                val (text, truncated) = FileDownloader.readText(url, MAX_TEXT_BYTES)
                PreviewContent.Text(text, truncated)
            }

            PreviewKind.Image -> {
                downloadToTemp(url, limit)
                decodeImage(tempFile)
            }

            PreviewKind.Pdf -> {
                downloadToTemp(url, limit)
                openPdf(tempFile)
            }

            PreviewKind.Word, PreviewKind.Document -> {
                downloadToTemp(url, limit)
                openDocument(tempFile, password = null)
            }

            PreviewKind.Excel, PreviewKind.PowerPoint -> {
                downloadToTemp(url, limit)
                source = tempFile
                openDocument(tempFile, password = null, kind)
            }

            PreviewKind.None -> PreviewContent.NoPreview(Txt.preview.unsupportedType)
        }
    }

    /** İnternetsiz yalnızca telefonda kopyası olan metin, PDF ve Office belgeleri açılır. */
    private suspend fun buildLocalContent(kind: PreviewKind, local: File): PreviewContent = when (kind) {
        PreviewKind.Text -> withContext(Dispatchers.IO) {
            val bytes = local.readBytes()
            PreviewContent.Text(
                String(bytes, 0, minOf(bytes.size, MAX_TEXT_BYTES), Charsets.UTF_8),
                truncated = bytes.size > MAX_TEXT_BYTES,
            )
        }

        PreviewKind.Pdf -> openPdf(local)

        PreviewKind.Image -> decodeImage(local)

        PreviewKind.Word, PreviewKind.Document -> openDocument(local, password = null)

        PreviewKind.Excel, PreviewKind.PowerPoint -> openDocument(local, password = null, kind)

        else -> PreviewContent.NoPreview(Txt.preview.offlineTypeUnsupported)
    }

    /** Sayfa kaynağını saklar; öncekini kapatır. */
    private fun showPages(source: PageSource, mode: PageViewMode, incomplete: Boolean = false): PreviewContent {
        pages?.takeIf { it !== source }?.close()
        pages = source
        return PreviewContent.Pages(source, mode, incomplete)
    }

    private suspend fun decodeImage(file: File): PreviewContent {
        val source = withContext(Dispatchers.IO) {
            try {
                ImageSources.open(file)
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: IOException) {
                null
            }
        }
        return if (source != null && source.pageCount > 0) showPages(source, PageViewMode.Image)
        else PreviewContent.NoPreview(Txt.preview.imageFormatUnsupported)
    }

    private suspend fun openPdf(file: File): PreviewContent = try {
        val doc = withContext(Dispatchers.IO) { PdfSource.open(file) }
        if (doc.pageCount == 0) {
            doc.close()
            PreviewContent.NoPreview(Txt.preview.pdfNoPages)
        } else showPages(doc, PageViewMode.Document)
    } catch (e: SecurityException) {
        locked = PreviewKind.Pdf to file
        PreviewContent.PasswordProtected
    } catch (e: IOException) {
        PreviewContent.NoPreview(Txt.preview.pdfOpenFailed)
    }

    /**
     * Belgeyi, sunuyu ya da tabloyu (Word, RTF, OpenDocument, EPUB, web arşivi, PowerPoint, Excel) okuyup sayfalara
     * dizer ve sayfa görüntüleyicide gösterir; tablolar boşluksuz, Excel ekranı gibi akar. Parola gerekiyorsa
     * [PreviewContent.PasswordProtected] döner.
     */
    private suspend fun openDocument(file: File, password: String?, kind: PreviewKind = PreviewKind.Word): PreviewContent = try {
        val doc = withContext(Dispatchers.Default) { DocumentLoader.load(file.readBytes(), password) }
        when {
            doc.pages.isNotEmpty() -> showPages(
                DisplayListSource.of(doc.pages),
                if (doc.sheet) PageViewMode.Sheet else PageViewMode.Document,
                doc.incomplete,
            )
            kind == PreviewKind.PowerPoint -> PreviewContent.NoPreview(Txt.preview.noSlides)
            else -> PreviewContent.NoPreview(Txt.preview.noTextToShow)
        }
    } catch (e: DocPasswordException) {
        if (e.wrong) throw e
        locked = kind to file
        PreviewContent.PasswordProtected
    } catch (e: DocFormatException) {
        PreviewContent.NoPreview(Txt.preview.documentOpenFailed(e.message))
    } catch (e: IOException) {
        PreviewContent.NoPreview(Txt.preview.documentUnreadable)
    } catch (e: OutOfMemoryError) {
        PreviewContent.NoPreview(Txt.docs.officeTooBig)
    }

    /** Parolayla dosyayı açar. Parola yalnızca telefonda kullanılır, sunucuya gitmez. */
    fun unlock(password: String) = dialogs.submit {
        val (kind, source) = locked ?: return@submit
        val file = (_state.value as? PreviewState.Ready)?.file ?: return@submit
        val content = when (kind) {
            PreviewKind.Word, PreviewKind.Document, PreviewKind.Excel, PreviewKind.PowerPoint -> openDocument(source, password, kind)
            else -> {
                unlockedFile.parentFile?.mkdirs()
                DocumentReader.unlockPdf(AppSettings.appContext, source, password, unlockedFile)
                openPdf(unlockedFile)
            }
        }
        locked = null
        _state.value = PreviewState.Ready(file, content)
        offerOtherApp(file, content)
    }

    private suspend fun downloadToTemp(url: String, maxBytes: Long) {
        tempFile.delete()
        try {
            FileDownloader.downloadTo(url, tempFile, maxBytes) { progress ->
                _state.value = PreviewState.Loading(progress)
            }
        } catch (e: Exception) {
            tempFile.delete()
            throw e
        }
    }

    fun clearNotice() {
        _notice.value = null
    }

    fun showNotice(message: String) {
        _notice.value = message
    }

    fun openDialog(dialog: PreviewDialog) {
        if (dialog == PreviewDialog.Info) storage.ensureLoaded()
        dialogs.open(dialog)
    }

    /** Açık dosyanın bilgisini içeriği yeniden indirmeden günceller. */
    private fun replaceFile(updated: FileDto) {
        _title.value = updated.name
        _state.update { current ->
            if (current is PreviewState.Ready) PreviewState.Ready(updated, current.content) else current
        }
    }

    fun renameFile(newName: String) = dialogs.submit {
        val current = (_state.value as? PreviewState.Ready)?.file
        if (current == null || newName != current.name) {
            replaceFile(ApiClient.api.updateFile(fileId, mapOf("name" to newName)))
        }
    }

    /** Dosyayı taşır; [targetFolderId] null ise en üste. */
    fun moveFile(targetFolderId: String?, targetName: String) = dialogs.submit {
        val name = (_state.value as? PreviewState.Ready)?.file?.name
        replaceFile(ApiClient.api.updateFile(fileId, mapOf("folder_id" to targetFolderId)))
        if (name != null) showNotice(Txt.preview.movedTo(name, targetName))
    }

    fun deleteFile() = dialogs.submit {
        ApiClient.api.deleteFile(fileId)
        _deleted.value = true
    }

    override fun onCleared() {
        pages?.let { p -> Thread { p.close() }.start() }
        DocBitmaps.clear()
        tempFile.delete()
        unlockedFile.delete()
    }

    companion object {
        private const val MAX_IMAGE_BYTES = 60L * 1024 * 1024
        private const val MAX_PDF_BYTES = 50L * 1024 * 1024
        private const val MAX_WORD_BYTES = 30L * 1024 * 1024
        private const val MAX_DOCUMENT_BYTES = 40L * 1024 * 1024
        private const val MAX_OFFICE_BYTES = 30L * 1024 * 1024
        private const val MAX_EXTERNAL_BYTES = 300L * 1024 * 1024
        private const val STALE_COPY_MS = 6L * 60 * 60 * 1000
        private const val MAX_TEXT_BYTES = 512 * 1024

        fun factory(fileId: String, cacheDir: File): ViewModelProvider.Factory = viewModelFactory {
            initializer { PreviewViewModel(fileId, cacheDir) }
        }
    }
}
