package com.eayd.arkive.data

import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Başka bir uygulamadan "Paylaş > Arkive" ile gelen dosyalar.
 *
 * Ana ekran hedef klasörü sordurur ([pending]); seçilince bir yükleme isteği ([request]) oluşur ve o klasörün listesi
 * dosyaları kendi yükleme sırasına ekler, ilerleme her zamanki gibi listede görünür. Oturum açık değilse dosyalar
 * girişten sonra sorulur.
 */
object SharedFiles {

    /** Hedefi seçilmiş yükleme; [folderId] null ise Ana Sayfa'nın en üstü. */
    class Request(val folderId: String?, val uris: List<Uri>)

    private val _pending = MutableStateFlow<List<Uri>>(emptyList())

    /** Hedef klasörü henüz seçilmemiş dosyalar. */
    val pending: StateFlow<List<Uri>> = _pending.asStateFlow()

    private val _request = MutableStateFlow<Request?>(null)

    /** Bekleyen yükleme isteği; hedef klasörün listesi alınca boşalır. */
    val request: StateFlow<Request?> = _request.asStateFlow()

    /** Intent bir paylaşımsa dosyalarını alır ve true döner. */
    fun offer(intent: Intent?): Boolean {
        val uris = intent?.let(::urisOf).orEmpty()
        if (uris.isEmpty()) return false
        _pending.value = (_pending.value + uris).distinct()
        return true
    }

    /** Bekleyen dosyaları [folderId] klasörüne yükletir. */
    fun uploadTo(folderId: String?) {
        val uris = _pending.value
        if (uris.isEmpty()) return
        _pending.value = emptyList()
        _request.value = Request(folderId, uris)
    }

    /** Paylaşımdan vazgeçildi. */
    fun dismiss() {
        _pending.value = emptyList()
    }

    /** İstek hala bekliyorsa dosyalarını verir; aynı istek iki kez yüklenmez. */
    fun consume(request: Request): List<Uri>? =
        if (_request.compareAndSet(request, null)) request.uris else null

    private fun urisOf(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(singleStream(intent))
        Intent.ACTION_SEND_MULTIPLE -> multipleStreams(intent)
        else -> emptyList()
    }

    @Suppress("DEPRECATION")
    private fun singleStream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun multipleStreams(intent: Intent): List<Uri> {
        val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        return list.orEmpty().filterNotNull()
    }
}
