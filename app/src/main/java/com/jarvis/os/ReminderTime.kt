package com.jarvis.os

import java.time.Instant
import java.time.ZoneId

internal object ReminderTime {
    fun next(due: Long, now: Long, type: String, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (minute !in 0..1439 || type !in setOf("DAILY", "WEEKLY")) return null
        val anchor = Instant.ofEpochMilli(due).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(maxOf(now, due)).atZone(zone).toLocalDate()
        val days = if (type == "DAILY") 1L else 7L
        val distance = today.toEpochDay() - anchor.toEpochDay()
        var date = anchor.plusDays(distance / days * days)
        fun atDate() = date.atTime(minute / 60, minute % 60).atZone(zone).toInstant().toEpochMilli()
        if (atDate() <= maxOf(now, due)) date = date.plusDays(days)
        return atDate()
    }

    fun remaining(due: Long, now: Long): String {
        if (due <= now) return "حان الموعد / Due"
        val s = (due - now - 1) / 1000 + 1
        return java.lang.String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }
}
