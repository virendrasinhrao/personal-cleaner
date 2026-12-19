package com.personal.cleaner

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class RamWatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("cleaner_prefs", Context.MODE_PRIVATE)
        val threshold = prefs.getInt("ram_threshold_pct", 85)
        val lastTrimMs = prefs.getLong("last_ram_trim_ms", 0L)
        val now = System.currentTimeMillis()
        val cooldownMs = 15 * 60 * 1000L

        val snap = RamMonitor.read(applicationContext)
        if (snap.usedPercent >= threshold && (now - lastTrimMs) >= cooldownMs) {
            RamMonitor.safeTrim(applicationContext, applicationContext.packageName)
            prefs.edit().putLong("last_ram_trim_ms", now).apply()

            val afterSnap = RamMonitor.read(applicationContext)
            Notifier.showAutoTrimNotification(
                context = applicationContext,
                usedPercent = snap.usedPercent,
                thresholdPercent = threshold,
                availMb = afterSnap.availMb
            )
        }
        return Result.success()
    }
}
