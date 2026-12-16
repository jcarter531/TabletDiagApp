package com.tabletdiag

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs

/** A missing or inconsistent observation is unavailable, never zero by default. */
fun professionalUsedPercent(total: Long, available: Long): Float? {
    if (total <= 0 || available < 0 || available > total) return null
    return ((total - available).toDouble() * 100.0 / total.toDouble()).toFloat()
}

/** Android reports battery temperature in tenths of a degree Celsius. */
fun professionalBatteryTemperature(rawTenthsC: Int?): Float? =
    rawTenthsC?.takeIf { it in -1000..2000 }?.div(10f)

/** Bound the in-memory observation history to actual timestamps; no interpolation or synthetic samples. */
fun professionalAppendResourceSample(
    previous: List<ProfessionalHealthSample>, sample: ProfessionalHealthSample, limit: Int = 2880
): List<ProfessionalHealthSample> {
    require(limit in 1..2880)
    return professionalRecentHealthSamples((previous + sample).associateBy { it.epochMs }.values.toList(),
        sample.epochMs).takeLast(limit)
}

/** Device-wide RAM, app-private filesystem utilization, and battery sensor evidence.
 * Android provides no portable, reliable device-wide CPU utilization counter here.
 */
class ProfessionalResourceSampler(context: Context) {
    private val app = context.applicationContext

    fun sample(): ProfessionalHealthSample? {
        val observedAt = System.currentTimeMillis()
        if (observedAt <= 0) return null
        val memory = runCatching {
            val manager = app.getSystemService(ActivityManager::class.java) ?: return@runCatching null
            val info = ActivityManager.MemoryInfo()
            manager.getMemoryInfo(info)
            professionalUsedPercent(info.totalMem, info.availMem)
        }.getOrNull()
        val storage = runCatching {
            val stats = StatFs(app.filesDir.absolutePath)
            professionalUsedPercent(stats.totalBytes, stats.availableBytes)
        }.getOrNull()
        val battery = runCatching {
            val intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            professionalBatteryTemperature(intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE))
        }.getOrNull()
        return ProfessionalHealthSample(observedAt,
            ProfessionalResourceMetrics(cpuPercent = null, memoryPercent = memory,
                storagePercent = storage, temperatureC = battery))
    }
}
