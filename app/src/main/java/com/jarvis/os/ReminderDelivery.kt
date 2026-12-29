package com.jarvis.os

import android.content.Context

/** The persisted request survives process death; stable notification tags make retries replace the same notification. */
internal object ReminderDelivery {
    @Synchronized fun deliver(context: Context, id: Long, recovering: Boolean = false): Boolean {
        val db = JarvisDb.getInstance(context)
        val (title, trigger) = db.pendingReminderDelivery(id) ?: return false
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        val silent = recovering || CallStateObserver.isInCall() ||
            (QuietHours.isQuietNow(context) && flags.quietHoursMute) ||
            DrivingModeController.currentProfile() != DrivingProfile.OFF
        val contextual = trigger == ReminderContextTrigger.ON_WIFI_RECONNECT.name
        val accepted = SmartReminderEngine.postReminderNotification(context, id,
            if (contextual) title else "تذكير JARVIS",
            if (contextual) "تذكير عند عودة الواي فاي" else title, silent)
        if (accepted) db.acknowledgeReminderDelivery(id)
        return accepted
    }

    fun retry(context: Context) {
        val ids = JarvisDb.getInstance(context).pendingReminderDeliveryIds()
        for (id in ids.take(20)) {
            if (!runCatching { deliver(context, id, recovering = true) }.getOrDefault(false)) break
        }
    }

    @Synchronized fun done(context: Context, id: Long, occurrence: Long) = SmartReminderEngine.handleDoneAction(context, id, occurrence)

    @Synchronized fun snooze(context: Context, id: Long, title: String, minutes: Int, occurrence: Long) =
        SmartReminderEngine.handleSnoozeAction(context, id, title, minutes, occurrence)
}
