package com.jarvis.os

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object JarvisState {
    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    @Volatile var a11yLiveConnected: Boolean = false
    @Volatile var nlsLiveConnected: Boolean = false
    @Volatile var fgsRunning: Boolean = false
    @Volatile var lastKillEvent: String = "—"

    fun crashLogFile(context: Context): File {
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "crash_log.txt")
    }

    @Synchronized
    fun logCrash(context: Context, threadName: String, throwable: Throwable) {
        try {
            val f = crashLogFile(context)
            if (f.exists() && f.length() > 100_000L) {
                f.writeText(f.readText().takeLast(50_000))
            }
            f.appendText("=== CRASH @ ${(fmt.get()?.format(Date()).orEmpty())} | thread=$threadName ===\n${throwable.stackTraceToString()}\n\n")
        } catch (_: Throwable) {
        }
    }

    fun getExitReasonsSummary(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "API < 30"
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (reasons.isEmpty()) "لا توجد أعطال أو إيقافات مسجلة."
            else reasons.joinToString("\n") { info ->
                val r = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "CRASH"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                    ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCES"
                    ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
                    else -> "CODE_${info.reason}"
                }
                val desc = info.description?.take(40)?.let { " — $it" }.orEmpty()
                "${(fmt.get()?.format(Date(info.timestamp)).orEmpty())} • $r (${info.rss / 1024}MB)$desc"
            }
        } catch (t: Throwable) {
            "ExitInfo error: ${t.message}"
        }
    }
}
