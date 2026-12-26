package com.eayd.arkive.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Özeti telefonda çalışan doğal sesle ([EmaTts]) okur: cümleleri sırayla seslendirir ve çalar.
 *
 * İlk cümle hazır olunca çalmaya başlar, sonrakileri arkadan üretir. Sesler önbelleğe alınır; aynı özet ikinci kez
 * yeniden üretilmeden okunur. Bir cümle üretilemezse ya da çalınamazsa [Listener.onFailed] çağrılır (okuma telefonun
 * metin okuma sesiyle sürdürülür). Bütün geri çağrılar ana iş parçacığındadır.
 */
class NaturalSpeech(context: Context, private val attributes: AudioAttributes, private val listener: Listener) {

    interface Listener {
        /** [index] sıradaki cümle çalmaya başladı. */
        fun onSentence(index: Int)

        fun onFinished()

        /** [index] sıradaki cümle üretilemedi ya da çalınamadı. */
        fun onFailed(index: Int)
    }

    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, SpeechCache.FOLDER)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var player: MediaPlayer? = null

    /** Okuma hızı; çalan cümleye de hemen uygulanır (ses perdesi değişmez). */
    var speed: Float = 1f
        set(value) {
            field = value
            player?.let(::applySpeed)
        }

    /** [pieces] cümlelerini [from] sıradakinden başlayarak okur; süren okumayı durdurur. */
    fun play(pieces: List<String>, from: Int) {
        stop()
        if (from !in pieces.indices) return
        job = scope.launch {
            val files = List(pieces.size) { CompletableDeferred<File>() }
            // Cümleler sırayla, çalmanın önünden üretilir.
            val fetcher = launch(Dispatchers.Default) {
                for (i in from until pieces.size) {
                    try {
                        files[i].complete(audioFile(pieces[i]))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // Model yüklenemedi (ör. eksik dosya, yerel kütüphane) ya da cümle üretilemedi.
                        files[i].completeExceptionally(e)
                        break
                    }
                }
            }
            var index = from
            try {
                while (index < pieces.size) {
                    val file = files[index].await()
                    listener.onSentence(index)
                    playFile(file)
                    index++
                }
                listener.onFinished()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fetcher.cancel()
                listener.onFailed(index)
            }
        }
    }

    /** Okumayı durdurur; geri çağrı yapılmaz. */
    fun stop() {
        player?.let { runCatching { it.stop() } }
        job?.cancel()
        job = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private suspend fun playFile(file: File) {
        val mp = MediaPlayer()
        player = mp
        try {
            suspendCancellableCoroutine { cont ->
                mp.setAudioAttributes(attributes)
                mp.setDataSource(file.path)
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                mp.setOnErrorListener { _, what, extra ->
                    if (cont.isActive) cont.resumeWithException(IOException("Ses çalınamadı ($what, $extra)"))
                    true
                }
                mp.prepare()
                mp.start()
                applySpeed(mp)
            }
        } finally {
            // Yeni bir okuma başladıysa onun oynatıcısına dokunulmaz.
            if (player === mp) player = null
            mp.release()
        }
    }

    private fun applySpeed(mp: MediaPlayer) {
        runCatching { if (mp.isPlaying) mp.playbackParams = mp.playbackParams.setSpeed(speed) }
    }

    /** Cümlenin sesi: önbellekte varsa oradan, yoksa modelle üretilir. */
    private fun audioFile(text: String): File {
        val file = File(cacheDir, SpeechCache.name(text))
        if (file.length() > SpeechCache.WAV_HEADER) {
            file.setLastModified(System.currentTimeMillis())
            return file
        }
        val tts = EmaTts.get(appContext)
        val samples = tts.synthesize(text, seed = SpeechCache.seed(text))
        if (samples.isEmpty()) throw IOException("Ses üretilemedi")
        val bytes = SpeechCache.wav(samples, tts.sampleRate)
        cacheDir.mkdirs()
        val tmp = File(cacheDir, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        SpeechCache.prune(cacheDir, SpeechCache.MAX_BYTES)
        return file
    }
}

/**
 * Doğal ses önbelleği: cümle metninden dosya adı ve tohum, WAV yazma, eskileri silme. Android'e bağlı değil, testlerle
 * denenir.
 */
object SpeechCache {
    const val FOLDER = "dogal-ses"
    const val WAV_HEADER = 44L
    const val MAX_BYTES = 100L * 1024 * 1024

    private fun digest(text: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("ema-1|$text".toByteArray(Charsets.UTF_8))

    /** Aynı metin aynı dosyaya düşer. */
    fun name(text: String): String = digest(text).joinToString("") { "%02x".format(it) } + ".wav"

    /** Aynı metin her seferinde aynı sesle okunsun diye metinden türeyen tohum. */
    fun seed(text: String): Long = ByteBuffer.wrap(digest(text), 0, 8).long and 0x7fff_ffffL

    /** -1..1 örneklerden 16 bit, tek kanallı WAV. */
    fun wav(samples: FloatArray, sampleRate: Int): ByteArray {
        val data = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + data)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(data)
        }
        val pcm = ByteBuffer.allocate(data).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) pcm.putShort((s.coerceIn(-1f, 1f) * 32767f).let { Math.round(it) }.toShort())
        return ByteArrayOutputStream(44 + data).apply {
            write(header.array())
            write(pcm.array())
        }.toByteArray()
    }

    /** Klasör [maxBytes]'ı aşınca en uzun süredir kullanılmayan sesler silinir. */
    fun prune(dir: File, maxBytes: Long) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= maxBytes) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }
}
