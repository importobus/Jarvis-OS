package com.jarvis.os

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.concurrent.Executors

class BootReceiver : BroadcastReceiver() {
    companion object {
        private val bgExecutor = Executors.newSingleThreadExecutor()
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" ||
            action == "android.intent.action.QUICKBOOT_POWERON"
        ) {
            val appCtx = context.applicationContext
            val pending = goAsync()
            bgExecutor.execute {
                try {
                    if (action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED ||
                        action == "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED") {
                        SchedulerManager.rescheduleAll(appCtx)
                        ReminderDelivery.retry(appCtx)
                        return@execute
                    }
                    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    val canStartFgs = action == Intent.ACTION_BOOT_COMPLETED ||
                        (pm?.isIgnoringBatteryOptimizations(appCtx.packageName) == true)
                    if (canStartFgs) {
                        try { SentinelForegroundService.start(appCtx) } catch (_: Throwable) {}
                    }
                    try { JarvisNotificationService.requestRebindSafe(appCtx) } catch (_: Throwable) {}
                    try { SchedulerManager.rescheduleAll(appCtx) } catch (_: Throwable) {}
                    runCatching { ReminderDelivery.retry(appCtx) }
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
