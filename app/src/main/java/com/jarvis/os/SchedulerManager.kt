package com.jarvis.os

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ReminderSchedule(
    val id: Long,
    val triggerAtMs: Long
)

object SchedulerManager {
    const val ACTION_TASK_ALARM = "com.jarvis.os.ACTION_TASK_ALARM"
    const val ACTION_DAILY_DIGEST = "com.jarvis.os.ACTION_DAILY_DIGEST"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_TASK_TITLE = "task_title"
    private const val DIGEST_REQ_CODE = 909_001

    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    fun scheduleReminder(context: Context, title: String, triggerAtMs: Long, command: String = "", recurrence: RecurrenceType = RecurrenceType.ONCE): Long =
        scheduleReminderWithResult(context, title, triggerAtMs, command, recurrence).id

    /** Saves and schedules a reminder, returning the exact persisted deadline. */
    fun scheduleReminderWithResult(context: Context, title: String, triggerAtMs: Long, command: String = "", recurrence: RecurrenceType = RecurrenceType.ONCE): ReminderSchedule {
        val safeAt = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        val db = JarvisDb.getInstance(context)
        require(recurrence in setOf(RecurrenceType.ONCE, RecurrenceType.DAILY, RecurrenceType.WEEKLY))
        val local = java.time.Instant.ofEpochMilli(safeAt).atZone(java.time.ZoneId.systemDefault())
        val id = db.addSmartReminder(title.trim().ifEmpty { "تذكير JARVIS" }, command.trim(), safeAt,
            recurrenceType = recurrence.name, recurrenceValue = local.hour * 60 + local.minute)
        check(id > 0) { "Reminder could not be saved" }
        try {
            setAlarmClockSafe(context, id, title, safeAt)
        } catch (t: Throwable) {
            // Do not leave a pending row or alarm that the UI cannot reliably re-arm.
            runCatching { db.cancelScheduledTask(id) }
            runCatching { cancelTaskAlarm(context, id) }
            throw t
        }
        runCatching {
            db.logAudit("USER", "SCHEDULE_REMINDER", title.take(40), "LOCAL", "EXECUTE", "at=${(fmt.get()?.format(Date(safeAt)).orEmpty())}")
        }
        return ReminderSchedule(id, safeAt)
    }

    fun scheduleTaskAlarm(context: Context, taskId: Long, title: String, triggerAtMs: Long) {
        val safeAt = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 5_000L)
        setAlarmClockSafe(context, taskId, title, safeAt)
    }

    fun cancelReminder(context: Context, taskId: Long): Boolean {
        val rows = JarvisDb.getInstance(context).cancelScheduledTask(taskId)
        cancelTaskAlarm(context, taskId)
        return rows > 0
    }

    internal fun cancelTaskAlarm(context: Context, taskId: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildTaskPi(context, taskId, ""))
        cancelLegacyAlarm(context, taskId)
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val tasks = JarvisDb.getInstance(context).getPendingTimedReminders()
        val overdue = tasks.filter { it.triggerAtMs < now + 5_000L }
        val staggeredMap = CampaignSchedulerLogic.staggerOverdueTasks(overdue.map { it.id }, now).toMap()
        var failure: Exception? = null
        for (t in tasks) {
            val target = staggeredMap[t.id] ?: t.triggerAtMs
            try { setAlarmClockSafe(context, t.id, t.title, target) }
            catch (e: Exception) { failure = e }
        }
        if (SecureVault.isDigestEnabled(context)) {
            scheduleDailyDigest(context, SecureVault.getDigestHour(context))
        }
        failure?.let { throw it }
    }

    fun scheduleDailyDigest(context: Context, hour: Int) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 60_000L) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = buildDigestPi(context)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pi)
            }
        } catch (_: Throwable) {
        }
    }

    fun cancelDailyDigest(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(buildDigestPi(context))
    }

    fun formatTriggerTime(ms: Long): String = (fmt.get()?.format(Date(ms)).orEmpty())

    private fun setAlarmClockSafe(context: Context, taskId: Long, title: String, triggerAtMs: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancelLegacyAlarm(context, taskId)
        val alarmPi = buildTaskPi(context, taskId, title)
        val reqCode = (taskId % 100_000L).toInt()
        val showIntent = PendingIntent.getActivity(
            context,
            reqCode,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val info = AlarmManager.AlarmClockInfo(triggerAtMs, showIntent)
                am.setAlarmClock(info, alarmPi)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, alarmPi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, triggerAtMs, alarmPi)
            }
        } catch (_: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, alarmPi)
            } else {
                am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, alarmPi)
            }
        }
    }

    private fun cancelLegacyAlarm(context: Context, taskId: Long) {
        val legacy = PendingIntent.getBroadcast(context, (taskId % 100_000L).toInt(),
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_TASK_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
        if (legacy != null) (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(legacy)
    }

    private fun buildTaskPi(context: Context, taskId: Long, title: String): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_TASK_ALARM
            data = android.net.Uri.parse("jarvis://alarm/$taskId")
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_TASK_TITLE, title)
        }
        return PendingIntent.getBroadcast(
            context,
            (taskId % 100_000L).toInt(),
            i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun buildDigestPi(context: Context): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_DAILY_DIGEST
        }
        return PendingIntent.getBroadcast(
            context,
            DIGEST_REQ_CODE,
            i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /**
     * Parses quick Arabic reminder commands such as:
     * "ذكرني بعد 15 دقيقة اشرب ماء"
     * "ذكرني بعد ساعتين اتصال بمحمد"
     * "ذكرني بعد ساعة المراجعة"
     */
    fun parseQuickReminder(rawInput: String): Pair<Long, String>? =
        QuickReminderParser.parse(rawInput, System.currentTimeMillis())
}
