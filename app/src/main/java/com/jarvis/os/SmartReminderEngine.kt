package com.jarvis.os

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

enum class ReminderCategory { GENERAL, STUDY, YSHOP, IMPORTO, HEALTH, BATTERY_CARE }
enum class ReminderPriority { LOW, NORMAL, URGENT }
enum class RecurrenceType { ONCE, DAILY, WEEKLY, INTERVAL }
enum class ReminderContextTrigger { NONE, ON_CHARGE_NIGHT, ON_WIFI_RECONNECT, ON_BATTERY_PCT_GE, ON_USER_PRESENT }

data class BatteryCareAlert(
    val ruleId: String,
    val title: String,
    val body: String,
    val priority: ReminderPriority,
    val accentColorHex: String,
    val deferUntilUnlock: Boolean = false
)

data class SmartReminderDeliveryDecision(
    val deliverIsland: Boolean,
    val deliverNotification: Boolean,
    val speakTts: Boolean,
    val highImportance: Boolean,
    val deferToUnlockOrQuietEnd: Boolean,
    val suppressReason: String? = null
)

/**
 * Pure-JVM stateful hysteresis & cooldown evaluator for Battery & Thermal Care reminders.
 * Zero Android dependencies -> 100% JUnit 4 testable.
 */
class BatteryCareReminderRule(
    var chargeStopTargetPct: Int = 85
) {
    data class RuleLatch(
        var latched: Boolean = false,
        var lastFiredMs: Long = 0L
    )

    private val latches = ConcurrentHashMap<String, RuleLatch>()
    private var slowChargeStartMs: Long = 0L
    private var lastGlobalSoftAlertMs: Long = 0L

    fun evaluate(
        pct: Int,
        isCharging: Boolean,
        wasCharging: Boolean,
        tempC: Float,
        voltageMv: Int,
        currentMa: Int,
        isQuietHours: Boolean,
        nowMs: Long,
        stagedBattery: Boolean = false
    ): BatteryCareAlert? {
        val target = chargeStopTargetPct.coerceIn(75, 98)

        // 1. Critical Battery <= 15% or low voltage <= 3550mV
        val critLatch = latches.getOrPut("BAT_CRIT_15") { RuleLatch() }
        val critTrip = !isCharging && ((!stagedBattery && pct <= 15) || (voltageMv in 2500..3550))
        val critClear = isCharging || (pct >= 20 && (voltageMv !in 2500..3649))
        if (critClear) critLatch.latched = false
        if (critTrip && !critLatch.latched && (critLatch.lastFiredMs == 0L || nowMs - critLatch.lastFiredMs >= 15 * 60_000L)) {
            critLatch.latched = true
            critLatch.lastFiredMs = nowMs
            return BatteryCareAlert(
                ruleId = "BAT_CRIT_15",
                title = "بطارية حرجة ($pct%)",
                body = "اشحن الجهاز الآن لحماية البطارية.",
                priority = ReminderPriority.URGENT,
                accentColorHex = "#EF4444"
            )
        }

        // 2. Thermal Pre-Warning >= 42.5C (clear <= 40.0C)
        val thermLatch = latches.getOrPut("THERMAL_WARN_425") { RuleLatch() }
        if (tempC <= 40.0f) thermLatch.latched = false
        if (tempC >= 42.5f && !thermLatch.latched && (thermLatch.lastFiredMs == 0L || nowMs - thermLatch.lastFiredMs >= 20 * 60_000L)) {
            thermLatch.latched = true
            thermLatch.lastFiredMs = nowMs
            return BatteryCareAlert(
                ruleId = "THERMAL_WARN_425",
                title = "تنبيه حرارة مبكر (${String.format(java.util.Locale.US, "%.1f", tempC)}°C)",
                body = "حرارة الجهاز مرتفعة — خفّف الاستخدام أو أبعده عن الشمس.",
                priority = ReminderPriority.URGENT,
                accentColorHex = "#F59E0B"
            )
        }

        // Anti-spam gate for soft battery rules: max 1 soft alert per 5 minutes
        val softAllowed = lastGlobalSoftAlertMs == 0L || (nowMs - lastGlobalSoftAlertMs) >= 5 * 60_000L

        // 3. Low Battery 20% (16..20%, clear >= 25% or charging)
        val lowLatch = latches.getOrPut("BAT_LOW_20") { RuleLatch() }
        if (isCharging || pct >= 25) lowLatch.latched = false
        if (!stagedBattery && softAllowed && !isCharging && pct in 16..20 && !lowLatch.latched && (lowLatch.lastFiredMs == 0L || nowMs - lowLatch.lastFiredMs >= 30 * 60_000L)) {
            lowLatch.latched = true
            lowLatch.lastFiredMs = nowMs
            lastGlobalSoftAlertMs = nowMs
            return BatteryCareAlert(
                ruleId = "BAT_LOW_20",
                title = "البطارية وصلت $pct%",
                body = "اقتراح: تفعيل وضع التوفير أو إيقاف حركة CP07 لإطالة اليوم.",
                priority = ReminderPriority.NORMAL,
                accentColorHex = "#F59E0B"
            )
        }

        // 4. Optimal Charge-Stop (default 85%, clear on unplug or <= target - 3)
        val capLatch = latches.getOrPut("BAT_CHARGE_STOP") { RuleLatch() }
        if (!isCharging || pct <= target - 3) capLatch.latched = false
        if (softAllowed && isCharging && pct >= target && !capLatch.latched && (capLatch.lastFiredMs == 0L || nowMs - capLatch.lastFiredMs >= 20 * 60_000L)) {
            capLatch.latched = true
            capLatch.lastFiredMs = nowMs
            lastGlobalSoftAlertMs = nowMs
            return BatteryCareAlert(
                ruleId = "BAT_CHARGE_STOP",
                title = "الشحن وصل $pct% — مثالي",
                body = "افصل الشاحن الآن لحماية عمر بطارية جهازك.",
                priority = ReminderPriority.NORMAL,
                accentColorHex = "#22C55E"
            )
        }

        // 5. Overnight Slow Charge Check (< 450mA for >= 15 min during quiet hours & < 80%)
        val slowLatch = latches.getOrPut("OVERNIGHT_SLOW_CHARGE") { RuleLatch() }
        if (!isCharging || currentMa > 600 || pct >= 80) {
            slowChargeStartMs = 0L
            slowLatch.latched = false
        } else if (isQuietHours && currentMa in 1..450) {
            if (slowChargeStartMs == 0L) slowChargeStartMs = nowMs
            if (!slowLatch.latched && (nowMs - slowChargeStartMs >= 15 * 60_000L) && (slowLatch.lastFiredMs == 0L || nowMs - slowLatch.lastFiredMs >= 60 * 60_000L)) {
                slowLatch.latched = true
                slowLatch.lastFiredMs = nowMs
                return BatteryCareAlert(
                    ruleId = "OVERNIGHT_SLOW_CHARGE",
                    title = "ملاحظة: شحن ليلي بطيء ($currentMa mA)",
                    body = "تأكد من الكابل أو الشاحن — البطارية عند $pct%.",
                    priority = ReminderPriority.LOW,
                    accentColorHex = "#818CF8",
                    deferUntilUnlock = true
                )
            }
        }

        // 6. Charger Unplugged Low (< 70%)
        val unplugLatch = latches.getOrPut("CHARGER_UNPLUGGED_LOW") { RuleLatch() }
        if (isCharging) unplugLatch.latched = false
        if (softAllowed && wasCharging && !isCharging && pct < 70 && !unplugLatch.latched && (unplugLatch.lastFiredMs == 0L || nowMs - unplugLatch.lastFiredMs >= 45 * 60_000L)) {
            unplugLatch.latched = true
            unplugLatch.lastFiredMs = nowMs
            lastGlobalSoftAlertMs = nowMs
            return BatteryCareAlert(
                ruleId = "CHARGER_UNPLUGGED_LOW",
                title = "تم فصل الشاحن عند $pct%",
                body = "تذكير سريع: البطارية أقل من 70% قبل خروجك.",
                priority = ReminderPriority.LOW,
                accentColorHex = "#38BDF8"
            )
        }

        return null
    }
}

/**
 * Pure-JVM policy & scheduling math for Smart Personal Reminders.
 */
object SmartReminderPolicy {
    const val REMINDER_REQ_CODE_BASE = 300_000
    const val MAX_SNOOZE_COUNT = 6

    fun requestCodeForReminder(id: Long): Int =
        REMINDER_REQ_CODE_BASE + ((id.coerceAtLeast(0L) % 90_000L).toInt())

    fun canSnooze(currentSnoozeCount: Int): Boolean = currentSnoozeCount < MAX_SNOOZE_COUNT

    fun computeNextTriggerMs(
        nowMs: Long,
        recurrenceType: RecurrenceType,
        recurrenceValue: String,
        windowStartMin: Int = -1,
        windowEndMin: Int = -1
    ): Long? {
        return when (recurrenceType) {
            RecurrenceType.ONCE -> null
            RecurrenceType.INTERVAL -> {
                val mins = recurrenceValue.trim().toIntOrNull()?.coerceIn(5, 1440) ?: 60
                var candidate = nowMs + mins * 60_000L
                if (windowStartMin in 0..1439 && windowEndMin in 0..1439 && windowStartMin < windowEndMin) {
                    val cal = Calendar.getInstance().apply { timeInMillis = candidate }
                    val curMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                    if (curMin < windowStartMin) {
                        cal.set(Calendar.HOUR_OF_DAY, windowStartMin / 60)
                        cal.set(Calendar.MINUTE, windowStartMin % 60)
                        cal.set(Calendar.SECOND, 0)
                        candidate = cal.timeInMillis
                    } else if (curMin > windowEndMin) {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                        cal.set(Calendar.HOUR_OF_DAY, windowStartMin / 60)
                        cal.set(Calendar.MINUTE, windowStartMin % 60)
                        cal.set(Calendar.SECOND, 0)
                        candidate = cal.timeInMillis
                    }
                }
                candidate
            }
            RecurrenceType.DAILY -> {
                val parts = recurrenceValue.split(":")
                val h = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 9
                val m = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, m)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    if (timeInMillis <= nowMs) add(Calendar.DAY_OF_YEAR, 1)
                }
                cal.timeInMillis
            }
            RecurrenceType.WEEKLY -> {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMs
                    add(Calendar.DAY_OF_YEAR, 7)
                }
                cal.timeInMillis
            }
        }
    }

    fun evaluateDelivery(
        category: ReminderCategory,
        priority: ReminderPriority,
        isInCall: Boolean,
        isQuietHours: Boolean,
        drivingProfile: DrivingProfile,
        batteryCareEnabled: Boolean,
        routineRemindersEnabled: Boolean,
        deferQuiet: Boolean = true
    ): SmartReminderDeliveryDecision {
        if (category == ReminderCategory.BATTERY_CARE && !batteryCareEnabled) {
            return SmartReminderDeliveryDecision(false, false, false, false, false, "battery_care_disabled")
        }
        if (category != ReminderCategory.BATTERY_CARE && !routineRemindersEnabled) {
            return SmartReminderDeliveryDecision(false, false, false, false, false, "routine_reminders_disabled")
        }
        if (isInCall) {
            return SmartReminderDeliveryDecision(
                deliverIsland = false,
                deliverNotification = priority == ReminderPriority.URGENT,
                speakTts = false,
                highImportance = false,
                deferToUnlockOrQuietEnd = priority != ReminderPriority.URGENT,
                suppressReason = "in_call"
            )
        }
        if (drivingProfile == DrivingProfile.BIKE) {
            val critical = priority == ReminderPriority.URGENT
            return SmartReminderDeliveryDecision(
                deliverIsland = false,
                deliverNotification = critical,
                speakTts = critical,
                highImportance = false,
                deferToUnlockOrQuietEnd = !critical,
                suppressReason = if (critical) null else "driving_bike_filtered"
            )
        }
        if (drivingProfile == DrivingProfile.CAR) {
            val speak = priority != ReminderPriority.LOW
            return SmartReminderDeliveryDecision(
                deliverIsland = false,
                deliverNotification = true,
                speakTts = speak,
                highImportance = priority == ReminderPriority.URGENT,
                deferToUnlockOrQuietEnd = false
            )
        }
        if (isQuietHours) {
            return when {
                priority == ReminderPriority.URGENT -> SmartReminderDeliveryDecision(
                    deliverIsland = true,
                    deliverNotification = true,
                    speakTts = false,
                    highImportance = true,
                    deferToUnlockOrQuietEnd = false
                )
                category == ReminderCategory.HEALTH || category == ReminderCategory.BATTERY_CARE -> SmartReminderDeliveryDecision(
                    deliverIsland = false,
                    deliverNotification = false,
                    speakTts = false,
                    highImportance = false,
                    deferToUnlockOrQuietEnd = true,
                    suppressReason = "quiet_hours"
                )
                deferQuiet -> SmartReminderDeliveryDecision(
                    deliverIsland = false,
                    deliverNotification = false,
                    speakTts = false,
                    highImportance = false,
                    deferToUnlockOrQuietEnd = true,
                    suppressReason = "quiet_hours_deferred"
                )
                else -> SmartReminderDeliveryDecision(
                    deliverIsland = false,
                    deliverNotification = true,
                    speakTts = false,
                    highImportance = false,
                    deferToUnlockOrQuietEnd = false
                )
            }
        }
        return SmartReminderDeliveryDecision(
            deliverIsland = true,
            deliverNotification = true,
            speakTts = false,
            highImportance = priority == ReminderPriority.URGENT,
            deferToUnlockOrQuietEnd = false
        )
    }
}

/**
 * Local-First Smart Personal Reminders Engine (Layer 0 — 0 API tokens).
 */
object SmartReminderEngine {
    const val ACTION_REMINDER_DONE = "com.jarvis.os.ACTION_REMINDER_DONE"
    const val ACTION_REMINDER_SNOOZE = "com.jarvis.os.ACTION_REMINDER_SNOOZE"
    private const val CHANNEL_SMART_REMINDERS = "jarvis_smart_reminders"
    private const val PREF_CHARGE_TARGET = "smart_charge_stop_pct"

    private val batteryRule = BatteryCareReminderRule(85)
    private var stagePolicy: BatteryStagePolicy? = null
    @Synchronized private fun evaluateStage(context: Context, pct: Int, charging: Boolean, settings: BatteryStageSettings): BatteryStage? {
        val policy = stagePolicy ?: BatteryStagePolicy(BatteryStagePreferences.loadLatch(context)).also { stagePolicy = it }
        val result = policy.evaluate(pct, charging, settings)
        BatteryStagePreferences.saveLatch(context, policy.snapshot())
        return result
    }
    private val pendingUnlockAlerts = mutableListOf<BatteryCareAlert>()

    fun getChargeStopTarget(context: Context): Int {
        val sp = context.applicationContext.getSharedPreferences("jarvis_ai_config", Context.MODE_PRIVATE)
        return sp.getInt(PREF_CHARGE_TARGET, 85).coerceIn(75, 98)
    }

    fun setChargeStopTarget(context: Context, pct: Int) {
        val safe = pct.coerceIn(75, 98)
        batteryRule.chargeStopTargetPct = safe
        context.applicationContext.getSharedPreferences("jarvis_ai_config", Context.MODE_PRIVATE)
            .edit().putInt(PREF_CHARGE_TARGET, safe).apply()
    }

    fun onBatteryTelemetry(
        context: Context,
        pct: Int,
        isCharging: Boolean,
        wasCharging: Boolean,
        tempC: Float,
        voltageMv: Int,
        currentMa: Int,
        isQuietHours: Boolean
    ) {
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        val stages = BatteryStagePreferences.read(context)
        if (!flags.batteryCareReminders) { evaluateStage(context, pct, isCharging, stages.copy(enabled = false)); return }
        val stage = evaluateStage(context, pct, isCharging, stages)
        batteryRule.chargeStopTargetPct = getChargeStopTarget(context)
        val alert = batteryRule.evaluate(
            pct = pct,
            isCharging = isCharging,
            wasCharging = wasCharging,
            tempC = tempC,
            voltageMv = voltageMv,
            currentMa = currentMa,
            isQuietHours = isQuietHours,
            nowMs = System.currentTimeMillis(),
            stagedBattery = stages.enabled
        )
        if (isCharging || pct >= 25) context.getSystemService(NotificationManager::class.java)?.cancel("jarvis_device_care", 1)
        if (stage != null) {
            val message = when(stage.level) {
                5 -> "البطارية منخفضة جدًا. اشحن الجهاز الآن."
                10 -> if(stage.playful) "عشرة بالمئة! أين الشاحن؟" else "اشحن الجهاز قريبًا."
                15 -> "نحتاج إلى الشاحن قريبًا."
                else -> "تذكير هادئ: اقترب موعد الشحن."
            }
            dispatchBatteryAlert(context, BatteryCareAlert("BAT_STAGE_${stage.level}", "البطارية $pct%", message,
                if(stage.level <= 10) ReminderPriority.URGENT else ReminderPriority.NORMAL,
                if(stage.level <= 10) "#EF4444" else "#F59E0B"), isQuietHours)
        }
        if (alert == null || (stage != null && alert.ruleId == "BAT_CRIT_15")) return

        if (alert.deferUntilUnlock) {
            synchronized(pendingUnlockAlerts) {
                if (pendingUnlockAlerts.none { it.ruleId == alert.ruleId }) {
                    pendingUnlockAlerts.add(alert)
                }
            }
            return
        }
        dispatchBatteryAlert(context, alert, isQuietHours)
    }

    fun onUserPresent(context: Context) {
        val toDeliver = synchronized(pendingUnlockAlerts) {
            val copy = pendingUnlockAlerts.toList()
            pendingUnlockAlerts.clear()
            copy
        }
        toDeliver.forEach { dispatchBatteryAlert(context, it, isQuietHours = QuietHours.isQuietNow(context) && JarvisFeatureFlags.ensureLoaded(context).quietHoursMute) }
    }

    fun onWifiReconnected(context: Context) {
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        if (!flags.routineReminders) return
        // Trigger any pending ON_WIFI_RECONNECT reminders stored in DB on background executor
        JarvisExecutors.uiDb.execute {
            runCatching {
                val db = JarvisDb.getInstance(context)
                val rows = db.listPendingContextReminders(ReminderContextTrigger.ON_WIFI_RECONNECT.name)
                rows.forEach { r ->
                    if (db.claimContextReminder(r.id, ReminderContextTrigger.ON_WIFI_RECONNECT.name, System.currentTimeMillis())) {
                        ReminderDelivery.deliver(context, r.id)
                    }
                }
            }
        }
    }

    private fun dispatchBatteryAlert(context: Context, alert: BatteryCareAlert, isQuietHours: Boolean) {
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        val decision = SmartReminderPolicy.evaluateDelivery(
            category = ReminderCategory.BATTERY_CARE,
            priority = alert.priority,
            isInCall = CallStateObserver.isInCall(),
            isQuietHours = isQuietHours,
            drivingProfile = DrivingModeController.currentProfile(),
            batteryCareEnabled = flags.batteryCareReminders,
            routineRemindersEnabled = flags.routineReminders
        )
        val stages = BatteryStagePreferences.read(context)
        val staged = alert.ruleId.startsWith("BAT_STAGE_")
        if (staged && (!stages.enabled || alert.ruleId.substringAfterLast('_').toIntOrNull() !in stages.levels)) return
        if (decision.deliverIsland && flags.dynamicIslandMaster && !isQuietHours && (!staged || stages.island)) {
            JarvisDynamicIslandOverlay.showAppAwareCapsule(
                context = context,
                title = alert.title,
                subtitle = alert.body,
                accentColor = Color.parseColor(alert.accentColorHex),
                actionLabel = "تم ✓",
                autoHideMs = if (alert.priority == ReminderPriority.URGENT) 8_000L else 6_000L,
                pendingIntent = null,
                onAction = { JarvisDynamicIslandOverlay.hide() }
            )
        }
        if ((decision.deliverNotification || decision.deferToUnlockOrQuietEnd) && (!staged || stages.notification)) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = "jarvis_device_care_silent_v1"
            nm.createNotificationChannel(NotificationChannel(channel, "Device care / العناية بالجهاز", NotificationManager.IMPORTANCE_LOW))
            val notification = NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(alert.title).setContentText(alert.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.body)).setAutoCancel(true).setOnlyAlertOnce(true).build()
            runCatching { nm.notify("jarvis_device_care", if(staged) 1 else alert.ruleId.hashCode(), notification) }
        }
        if (!staged && !isQuietHours && decision.speakTts && flags.drivingTtsAnnouncements) {
            VoiceOutputManager.speakAlways(context, "${alert.title}. ${alert.body}")
        }
    }

    fun postReminderNotification(context: Context, taskId: Long, title: String, body: String, silent: Boolean = false): Boolean {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_SMART_REMINDERS,
                "تذكيرات جارفيس الذكية",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
        if (!nm.areNotificationsEnabled() ||
            nm.getNotificationChannel(CHANNEL_SMART_REMINDERS)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val occurrence = JarvisDb.getInstance(context).reminderOccurrence(taskId) ?: return false
        val notifId = SmartReminderPolicy.requestCodeForReminder(taskId)
        val donePi = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_REMINDER_DONE
                data = android.net.Uri.parse("jarvis://reminder/$taskId/$occurrence/done")
                putExtra("task_id", taskId)
                putExtra("occurrence", occurrence)
                putExtra("notif_id", notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze10Pi = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_REMINDER_SNOOZE
                data = android.net.Uri.parse("jarvis://reminder/$taskId/$occurrence/snooze10")
                putExtra("task_id", taskId)
                putExtra("occurrence", occurrence)
                putExtra("task_title", body)
                putExtra("snooze_minutes", 10)
                putExtra("notif_id", notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze30Pi = PendingIntent.getBroadcast(
            context,
            notifId + 3,
            Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_REMINDER_SNOOZE
                data = android.net.Uri.parse("jarvis://reminder/$taskId/$occurrence/snooze30")
                putExtra("task_id", taskId)
                putExtra("occurrence", occurrence)
                putExtra("task_title", body)
                putExtra("snooze_minutes", 30)
                putExtra("notif_id", notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val n = NotificationCompat.Builder(context, CHANNEL_SMART_REMINDERS)
            .setSmallIcon(R.drawable.ic_launcher_jarvis)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setSilent(silent)
            .setOnlyAlertOnce(true)
            .addAction(0, "تم ✓", donePi)
            .apply {
                if (!JarvisDb.getInstance(context).isCountdown(taskId)) {
                    addAction(0, "+10د", snooze10Pi)
                    addAction(0, "+30د", snooze30Pi)
                }
            }.build()
        return runCatching { nm.notify("reminder:$taskId", notifId, n) }.isSuccess
    }

    /**
     * Obsidian Dark BottomSheet for managing Battery Care & Personal Smart Reminders in 1 tap.
     */
    fun handleDoneAction(context: Context, taskId: Long, occurrence: Long) {
        runCatching {
            val db = JarvisDb.getInstance(context.applicationContext)
            if (occurrence <= 0 || db.reminderOccurrence(taskId) != occurrence) return@runCatching
            db.acknowledgeReminderDelivery(taskId)
            // Notification acknowledgement must not complete a newly snoozed occurrence.
            db.logAudit("SYSTEM", "REMINDER_DONE", "id=$taskId", "LOCAL", "EXECUTE", "user_action")
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel("reminder:$taskId", SmartReminderPolicy.requestCodeForReminder(taskId))
        }
    }

    fun handleSnoozeAction(context: Context, taskId: Long, title: String, minutes: Int, occurrence: Long) {
        runCatching {
            val newTrigger = System.currentTimeMillis() + minutes.coerceIn(5, 180) * 60_000L
            val db = JarvisDb.getInstance(context.applicationContext)
            if (db.isCountdown(taskId) || occurrence <= 0 || !db.snoozeScheduledTask(taskId, newTrigger, occurrence)) return@runCatching
            SchedulerManager.scheduleTaskAlarm(context.applicationContext, taskId, db.getReminderTitle(taskId) ?: title, newTrigger)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel("reminder:$taskId", SmartReminderPolicy.requestCodeForReminder(taskId))
        }
    }

    fun showRemindersSheet(context: Context, onChanged: () -> Unit = {}) {
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(18), dp(20), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E293B"))
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), Color.parseColor("#2E3E5C"))
            }
        }

        root.addView(TextView(context).apply {
            text = "التذكيرات الذكية وعناية البطارية"
            textSize = 18f
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(0, 0, 0, dp(4))
        })
        root.addView(TextView(context).apply {
            text = "تعمل محلياً بالكامل (0 توكنز) وتحترم المكالمات وساعات الهدوء."
            textSize = 13f
            setTextColor(Color.parseColor("#8FA0B8"))
            setPadding(0, 0, 0, dp(14))
        })

        // Charge stop target chips (80% / 85% / 90%)
        val chargeLabel = TextView(context).apply {
            text = "تنبيه فصل الشاحن عند: ${getChargeStopTarget(context)}%"
            textSize = 14f
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(chargeLabel)

        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(14))
        }
        listOf(80, 85, 90).forEach { targetPct ->
            val btn = TextView(context).apply {
                text = "$targetPct%"
                textSize = 14f
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                val active = getChargeStopTarget(context) == targetPct
                setTextColor(Color.parseColor(if (active) "#06101B" else "#F1F5F9"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (active) "#38BDF8" else "#273549"))
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    setChargeStopTarget(context, targetPct)
                    chargeLabel.text = "تنبيه فصل الشاحن عند: $targetPct%"
                    Toast.makeText(context, "تم ضبط تنبيه فصل الشاحن على $targetPct%", Toast.LENGTH_SHORT).show()
                }
            }
            chipRow.addView(btn)
        }
        root.addView(chipRow)

        // Quick Personal / Business Reminder Presets
        val etTitle = EditText(context).apply {
            hint = "اكتب تذكيراً سريعاً (مثلاً: متابعة مورد IMPORTO)"
            setTextColor(Color.parseColor("#F1F5F9"))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            minimumHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161E2E"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#232F46"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        root.addView(etTitle)

        val quickRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        listOf("بعد 15د" to 15, "بعد ساعة" to 60, "بعد 3 ساعات" to 180).forEach { (lbl, mins) ->
            quickRow.addView(TextView(context).apply {
                text = lbl
                textSize = 13f
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                setTextColor(Color.parseColor("#06101B"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#38BDF8"))
                    cornerRadius = dp(14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    val title = etTitle.text?.toString()?.trim().orEmpty().ifBlank { "تذكير شخصي سريع" }
                    val atMs = System.currentTimeMillis() + mins * 60_000L
                    JarvisExecutors.uiDb.execute {
                        val result = runCatching { SchedulerManager.scheduleReminder(context, title, atMs) }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Toast.makeText(context, if (result.isSuccess) "تم حفظ التذكير «$title»" else "تعذر تأكيد الجدولة؛ راجع التذكيرات", Toast.LENGTH_SHORT).show()
                            if (result.isSuccess) dialog.dismiss()
                        }
                    }
                }
            })
        }
        root.addView(quickRow)

        // One-tap routines (Water / Study / Y-SHOP)
        val routineRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "شرب ماء (60د)" to ("تذكير شرب الماء" to 60),
            "مراجعة Y-SHOP" to ("متابعة طلبات Y-SHOP" to 45),
            "راحة عين (25د)" to ("راحة العين 20 ثانية" to 25)
        ).forEach { (lbl, pair) ->
            routineRow.addView(TextView(context).apply {
                text = lbl
                textSize = 12f
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                setTextColor(Color.parseColor("#F1F5F9"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#273549"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.parseColor("#2E3E5C"))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    val atMs = System.currentTimeMillis() + pair.second * 60_000L
                    JarvisExecutors.uiDb.execute {
                        val result = runCatching { SchedulerManager.scheduleReminder(context, pair.first, atMs) }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Toast.makeText(context, if (result.isSuccess) "تم حفظ: ${pair.first}" else "تعذر تأكيد الجدولة؛ راجع التذكيرات", Toast.LENGTH_SHORT).show()
                            if (result.isSuccess) dialog.dismiss()
                        }
                    }
                }
            })
        }
        root.addView(routineRow)

        dialog.setContentView(root)
        dialog.setOnDismissListener { onChanged() }
        dialog.show()
    }
}
