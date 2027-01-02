package com.jarvis.os

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class AlarmReceiver : BroadcastReceiver() {
    companion object {
        const val CHANNEL_ALERTS = "jarvis_os_alerts"
        private val bgExecutor = Executors.newSingleThreadExecutor()
        private val lastRecovery = AtomicLong(-60_000L)
        fun recoverOnResume(context: Context) {
            val app = context.applicationContext
            bgExecutor.execute {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastRecovery.get() >= 60_000L &&
                    runCatching { SchedulerManager.rescheduleAll(app) }.isSuccess) lastRecovery.set(now)
                runCatching { ReminderDelivery.retry(app) }
            }
        }

    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appCtx = context.applicationContext
        val pending = goAsync()
        val finished = AtomicBoolean(false)
        val finishOnce = {
            if (finished.compareAndSet(false, true)) {
                try { pending.finish() } catch (_: Throwable) {}
            }
        }
        val mainHandler = Handler(Looper.getMainLooper())
        val timeoutRunnable = Runnable { finishOnce() }
        mainHandler.postDelayed(timeoutRunnable, 8_500L)

        val wl = try {
            (appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:alarm")
                ?.apply { setReferenceCounted(false); acquire(8_000L) }
        } catch (_: Throwable) {
            null
        }

        bgExecutor.execute {
            try {
                ensureChannel(appCtx)
                when (action) {
                    SmartReminderEngine.ACTION_REMINDER_DONE -> {
                        val id = intent.getLongExtra(SchedulerManager.EXTRA_TASK_ID, -1L)
                        if (id > 0) {
                            ReminderDelivery.done(appCtx, id, intent.getLongExtra("occurrence", -1L))
                        }
                    }
                    SmartReminderEngine.ACTION_REMINDER_SNOOZE -> {
                        val id = intent.getLongExtra(SchedulerManager.EXTRA_TASK_ID, -1L)
                        val title = intent.getStringExtra(SchedulerManager.EXTRA_TASK_TITLE).orEmpty().ifEmpty { "تذكير JARVIS" }
                        val mins = intent.getIntExtra("snooze_minutes", 10)
                        if (id > 0) {
                            ReminderDelivery.snooze(appCtx, id, title, mins, intent.getLongExtra("occurrence", -1L))
                        }
                    }
                    SchedulerManager.ACTION_TASK_ALARM -> {
                        val id = intent.getLongExtra(SchedulerManager.EXTRA_TASK_ID, -1L)
                        val title = intent.getStringExtra(SchedulerManager.EXTRA_TASK_TITLE).orEmpty().ifEmpty { "تذكير JARVIS" }
                        if (id <= 0) return@execute
                        val db = JarvisDb.getInstance(appCtx)
                        val (fired, successor) = db.fireTimedOccurrence(id, System.currentTimeMillis())
                        if (!fired) {
                            // An earlier callback after a clock change must not consume a future reminder.
                            db.getPendingTimedReminders().firstOrNull { it.id == id }?.let {
                                runCatching { SchedulerManager.scheduleTaskAlarm(appCtx, it.id, it.title, it.triggerAtMs) }
                            }
                            ReminderDelivery.deliver(appCtx, id)
                            return@execute
                        }
                        successor?.let {
                            runCatching { SchedulerManager.scheduleTaskAlarm(appCtx, it.id, it.title, it.triggerAtMs) }
                                .onFailure { lastRecovery.set(-60_000L); db.logAudit("SYSTEM", "REMINDER_REARM", "error=${it.javaClass.simpleName}", "LOCAL", "ERROR", "pending_reschedule") }
                        }
                        val requested = ReminderDelivery.deliver(appCtx, id)
                        db.logAudit("SYSTEM", "REMINDER_FIRED", "id=$id", "LOCAL", "EXECUTE",
                            if (requested) "notification_requested" else "delivery_pending")
                    }
                    SchedulerManager.ACTION_DAILY_DIGEST -> {
                        if (SecureVault.isDigestEnabled(appCtx)) {
                            SchedulerManager.scheduleDailyDigest(appCtx, SecureVault.getDigestHour(appCtx))
                            if (!QuietHours.isQuietNow(appCtx)) {
                                val summary = DailyDigest.buildShortNotification(appCtx)
                                showNotification(appCtx, 7001, "ملخص JARVIS اليومي", summary)
                                VoiceOutputManager.speakIfHeadset(appCtx, summary, isSentinelAlert = true)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                mainHandler.removeCallbacks(timeoutRunnable)
                try { if (wl?.isHeld == true) wl.release() } catch (_: Throwable) {}
                finishOnce()
            }
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERTS, "JARVIS Alerts & Reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun showNotification(context: Context, notifId: Int, title: String, text: String) {
        val openPi = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_jarvis)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.notify(notifId, n)
    }
}
