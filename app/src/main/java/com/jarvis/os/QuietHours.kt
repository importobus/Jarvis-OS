package com.jarvis.os

import android.content.Context
import java.util.Calendar

object QuietHours {
    fun isQuietNow(context: Context): Boolean {
        if (!SecureVault.isQuietHoursEnabled(context)) return false
        val start = SecureVault.getQuietStartHour(context)
        val end = SecureVault.getQuietEndHour(context)
        val nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return isHourInRange(nowHour, start, end)
    }

    fun isHourInRange(hour: Int, start: Int, end: Int): Boolean {
        if (start == end) return false
        return if (start < end) {
            hour in start until end
        } else {
            hour >= start || hour < end
        }
    }

    fun describe(context: Context): String {
        if (!SecureVault.isQuietHoursEnabled(context)) return "ساعات الهدوء معطّلة"
        val start = SecureVault.getQuietStartHour(context)
        val end = SecureVault.getQuietEndHour(context)
        val state = if (isQuietNow(context)) "نشطة الآن 🌙" else "غير نشطة"
        return "%02d:00 → %02d:00 (%s)".format(start, end, state)
    }
}
