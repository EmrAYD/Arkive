package com.eayd.arkive.ai.bench

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Ölçüm sırasında telefonun belleğini, sıcaklığını ve pil durumunu okur. */
internal object BenchProbe {

    /** Pil sıcaklığı (°C); okunamazsa null. */
    fun batteryTempC(context: Context): Double? {
        val intent = batteryIntent(context) ?: return null
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (tenths == Int.MIN_VALUE) null else tenths / 10.0
    }

    /** Pil yüzdesi; okunamazsa null. */
    fun batteryPercent(context: Context): Int? {
        val intent = batteryIntent(context) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level < 0 || scale <= 0) null else level * 100 / scale
    }

    /** Telefon şarja takılı mı. */
    fun isCharging(context: Context): Boolean {
        val intent = batteryIntent(context) ?: return false
        return intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    /** Android'in bildirdiği ısıl durum (yok, hafif, orta, ağır...). Android 10 öncesinde boş. */
    fun thermalStatus(context: Context): String {
        if (Build.VERSION.SDK_INT < 29) return ""
        val power = context.getSystemService(PowerManager::class.java) ?: return ""
        return when (power.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "yok"
            PowerManager.THERMAL_STATUS_LIGHT -> "hafif"
            PowerManager.THERMAL_STATUS_MODERATE -> "orta"
            PowerManager.THERMAL_STATUS_SEVERE -> "agir"
            PowerManager.THERMAL_STATUS_CRITICAL -> "kritik"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "acil"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "kapanma"
            else -> ""
        }
    }

    /** Telefonun kısa tanımı: üretici, model, yonga, Android sürümü ve bellek. */
    fun deviceLabel(context: Context): String {
        val manager = context.getSystemService(ActivityManager::class.java)
        val ram = manager?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo).totalMem } ?: 0L
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it.isNotBlank() && it != "unknown" } else null
        val parts = listOfNotNull(
            "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            soc,
            "Android ${Build.VERSION.RELEASE}",
            if (ram > 0) String.format(Locale.ROOT, "%.1f GB RAM", ram / 1e9) else null,
        )
        return parts.joinToString(", ")
    }

    private fun batteryIntent(context: Context): Intent? =
        runCatching { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
}

/** Ölçüm boyunca sürecin belleğinin en yüksek değerleri (MB). */
data class PeakMemory(val pssMb: Int?, val rssMb: Int?, val graphicsMb: Int?)

/**
 * Bir özet boyunca sürecin belleğini saniyede bir okur ve en yüksek değerleri tutar. PSS, ekran kartına ayrılan
 * belleği de içerir; RSS yalnız işlemcinin gördüğü bellektir.
 */
internal class MemorySampler(private val scope: CoroutineScope) {
    private var job: Job? = null
    @Volatile private var pssKb = 0
    @Volatile private var graphicsKb = 0
    @Volatile private var rssKb = 0

    fun start() {
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                sample()
                delay(1_000)
            }
        }
    }

    suspend fun stop(): PeakMemory {
        job?.cancel()
        job?.join()
        sample()
        return PeakMemory(
            pssMb = (pssKb / 1024).takeIf { it > 0 },
            rssMb = (rssKb / 1024).takeIf { it > 0 },
            graphicsMb = (graphicsKb / 1024).takeIf { it > 0 },
        )
    }

    private fun sample() {
        runCatching {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            pssKb = maxOf(pssKb, info.totalPss)
            info.getMemoryStat("summary.graphics")?.toIntOrNull()?.let { graphicsKb = maxOf(graphicsKb, it) }
        }
        runCatching {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmRSS:") }
                ?.let { line -> Regex("\\d+").find(line)?.value?.toIntOrNull() }
                ?.let { rssKb = maxOf(rssKb, it) }
        }
    }
}
