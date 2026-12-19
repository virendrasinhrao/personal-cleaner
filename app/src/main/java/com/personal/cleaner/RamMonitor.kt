package com.personal.cleaner

import android.app.ActivityManager
import android.content.Context

data class RamSnapshot(
    val usedPercent: Int,
    val availMb: Long,
    val totalMb: Long
)

object RamMonitor {
    fun read(context: Context): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)

        val totalMb = info.totalMem / (1024 * 1024)
        val availMb = info.availMem / (1024 * 1024)
        val usedMb = (totalMb - availMb).coerceAtLeast(0L)
        val usedPercent = if (totalMb > 0) ((usedMb * 100) / totalMb).toInt() else 0
        return RamSnapshot(usedPercent, availMb, totalMb)
    }

    fun safeTrim(context: Context, selfPackage: String) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val running = am.runningAppProcesses ?: emptyList()
        for (proc in running) {
            if (proc.processName != selfPackage) {
                am.killBackgroundProcesses(proc.processName)
            }
        }
    }
}
