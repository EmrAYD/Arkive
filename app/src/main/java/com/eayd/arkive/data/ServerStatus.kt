package com.eayd.arkive.data

import com.eayd.arkive.ai.AppVisibility
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Sunucu yoklamaları arasındaki bekleme (ms); son değer sonraki bütün yoklamalarda kullanılır. */
val PROBE_DELAYS_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L, 15_000L)

/**
 * Sunucuya ulaşılıp ulaşılamadığını tutar ve ulaşılamıyorken sunucuyu ara ara yoklar. [ServerStatus] bunu kullanır;
 * test edilebilsin diye yoklama ve bekleme süreleri dışarıdan verilir.
 *
 * @param probe sunucuya ulaşılırsa true döner.
 * @param canProbe false iken yoklama yapılmaz (ör. uygulama arka plandayken), yalnızca beklenir.
 */
class Reachability(
    private val scope: CoroutineScope,
    private val probe: suspend () -> Boolean,
    private val delays: List<Long> = PROBE_DELAYS_MS,
    private val canProbe: () -> Boolean = { true },
) {
    private val _unreachable = MutableStateFlow(false)

    /** Son istek sunucuya bağlanamadı. */
    val unreachable: StateFlow<Boolean> = _unreachable.asStateFlow()

    private val _back = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Sunucuya yeniden ulaşılınca bir kez yayınlanır. */
    val back: SharedFlow<Unit> = _back.asSharedFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var probing: Job? = null

    /** Bir istek sunucudan cevap aldı. */
    fun markReachable() {
        if (_unreachable.compareAndSet(expect = true, update = false)) _back.tryEmit(Unit)
    }

    /** Bir istek sunucuya bağlanamadı; yoklama başlar. */
    fun markUnreachable() {
        if (_unreachable.compareAndSet(expect = false, update = true)) startProbing()
    }

    /** Sunucuya ulaşılamıyorsa sıradaki yoklamayı beklemeden yapar (ör. telefonun interneti geri gelince). */
    fun probeNow() {
        if (_unreachable.value) wake.trySend(Unit)
    }

    @Synchronized
    private fun startProbing() {
        if (probing?.isActive == true) return
        val job = scope.launch {
            var attempt = 0
            while (_unreachable.value) {
                withTimeoutOrNull(delays[minOf(attempt, delays.lastIndex)]) { wake.receive() }
                if (!_unreachable.value) break
                if (!canProbe()) continue
                attempt++
                val reached = try {
                    probe()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
                if (reached) markReachable()
            }
        }
        probing = job
        // Döngü biterken durum yeniden "ulaşılamıyor" olduysa yoklama sürsün.
        job.invokeOnCompletion { if (_unreachable.value) startProbing() }
    }
}

/** Bağlantı kurulamadığını gösteren hata mı: sunucu kapalı, adres bulunamadı ya da internet yok. Okuma zaman aşımı sayılmaz. */
fun IOException.isConnectFailure(): Boolean = when (this) {
    is ConnectException, is NoRouteToHostException, is UnknownHostException -> true
    is SocketTimeoutException -> message?.contains("connect", ignoreCase = true) == true
    else -> false
}

/**
 * Sunucuya ulaşılıp ulaşılamadığı.
 *
 * Bir istek sunucuya bağlanamayınca ekranlar sunucuyu beklemeden telefondaki son listeyi gösterir. Bu sürede sunucu
 * arka planda ara ara yoklanır; bir istek ya da yoklama cevap alınca [back] yayınlanır ve açık ekranlar sessizce
 * yenilenir.
 */
object ServerStatus {

    /** Sunucuya ulaşılamıyorken isteklerin bağlanmayı bekleme süresi (sn); normalde 10 sn. */
    const val OFFLINE_CONNECT_SECONDS = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(OFFLINE_CONNECT_SECONDS.toLong(), TimeUnit.SECONDS)
            .readTimeout(OFFLINE_CONNECT_SECONDS.toLong(), TimeUnit.SECONDS)
            .build()
    }

    private val tracker = Reachability(
        scope = scope,
        probe = { withContext(Dispatchers.IO) { probeHealth() } },
        canProbe = { AppVisibility.visible },
    )

    val unreachable: StateFlow<Boolean> get() = tracker.unreachable
    val back: SharedFlow<Unit> get() = tracker.back
    val isUnreachable: Boolean get() = tracker.unreachable.value

    fun markReachable() = tracker.markReachable()
    fun markUnreachable() = tracker.markUnreachable()
    fun probeNow() = tracker.probeNow()

    /** Sunucunun /health adresine sorar; herhangi bir cevap gelirse sunucu açıktır. */
    private fun probeHealth(): Boolean = try {
        probeClient.newCall(Request.Builder().url("${ApiConfig.BASE_URL}/health").build()).execute().use { true }
    } catch (e: IOException) {
        false
    }
}

/** Sunucu isteklerinin sonucunu [ServerStatus]'a bildirir; sunucuya ulaşılamıyorken bağlanma süresini kısaltır. */
class ServerStatusInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val active = if (ServerStatus.isUnreachable) {
            chain.withConnectTimeout(ServerStatus.OFFLINE_CONNECT_SECONDS, TimeUnit.SECONDS)
        } else {
            chain
        }
        val response = try {
            active.proceed(active.request())
        } catch (e: IOException) {
            if (e.isConnectFailure()) ServerStatus.markUnreachable()
            throw e
        }
        ServerStatus.markReachable()
        return response
    }
}
