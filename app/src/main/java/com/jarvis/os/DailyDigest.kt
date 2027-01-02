package com.jarvis.os

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object DailyDigest {
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("hh:mm", Locale.US) }

    private fun formatArabicTime(ms: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        val amPm = if (cal.get(Calendar.AM_PM) == Calendar.AM) "ص" else "م"
        val hm = timeFmt.get()?.format(Date(ms)).orEmpty()
        return "$hm $amPm"
    }

    private fun pluralMessages(count: Int): String = when {
        count == 1 -> "رسالة واحدة"
        count == 2 -> "رسالتين"
        count in 3..10 -> "$count رسائل"
        else -> "$count رسالة"
    }

    fun buildReport(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val unread = db.unhandledCount()
        val unhandledMsgs = db.getUnhandledInbox(null, limit = 50)
        val voiceNotesCount = unhandledMsgs.count { m ->
            val low = m.text.lowercase()
            low.contains("رسالة صوتية") || low.contains("مقطع صوتي") || low.contains("voice message") || low.contains("🎤")
        }
        val pendingReplies = db.getPendingReplies(limit = 50)
        val vipCache = HashMap<String, Boolean>()
        fun isVip(name: String): Boolean = vipCache.getOrPut(name) { db.isVipTarget(name) }
        val vipPending = pendingReplies.filter { isVip(it.senderRaw) }
        val endOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
        }.timeInMillis
        val dueToday = db.getDueTasksUntil(endOfDay)
        val nowMs = System.currentTimeMillis()
        val overdue = dueToday.filter { it.triggerAtMs < nowMs }
        val upcoming = dueToday.filter { it.triggerAtMs >= nowMs }
        val health = SystemHealthGuard.check(context)
        val activeCampaign = db.getLatestActiveCampaign()

        val sb = StringBuilder()
        sb.append("ملخص اليوم — JARVIS OS\n")
        sb.append("• الرسائل غير المتعامل معها: ${pluralMessages(unread)}")
        if (voiceNotesCount > 0) sb.append(" (منها $voiceNotesCount صوتية 🎤)")
        sb.append("\n")
        sb.append("• حالة الجهاز: ${health.reason}\n")
        sb.append("• ساعات الهدوء: ${QuietHours.describe(context)}\n")
        if (activeCampaign != null) {
            sb.append("• حملة واتساب نشطة: #${activeCampaign.id} (${activeCampaign.status})\n")
        }

        if (vipPending.isNotEmpty()) {
            sb.append("\n⭐ أولوية VIP بانتظار ردك (${vipPending.size}):\n")
            for (p in vipPending.take(5)) {
                val space = if (JarvisNotificationService.isTwinHandle(p.userHandle)) "المنسوخ" else "الأساسي"
                sb.append("• ⭐ ${p.senderRaw} [$space] (${pluralMessages(p.count)} منذ ${formatArabicTime(p.oldestMs)})\n")
            }
        }

        if (pendingReplies.isNotEmpty()) {
            sb.append("\nأقدم من ينتظر ردك (${pendingReplies.size}):\n")
            for (p in pendingReplies.take(8)) {
                val space = if (JarvisNotificationService.isTwinHandle(p.userHandle)) "المنسوخ" else "الأساسي"
                val vipTag = if (isVip(p.senderRaw)) " ⭐" else ""
                sb.append("• ${p.senderRaw}$vipTag [$space] (${pluralMessages(p.count)} منذ ${formatArabicTime(p.oldestMs)})\n")
            }
        } else {
            sb.append("\nلا توجد محادثات شخصية تنتظر ردك حالياً ✅\n")
        }

        if (overdue.isNotEmpty()) {
            sb.append("\nتذكيرات متأخرة (${overdue.size}):\n")
            for (t in overdue) {
                sb.append("• [${formatArabicTime(t.triggerAtMs)}] ${t.title}\n")
            }
        }
        if (upcoming.isNotEmpty()) {
            sb.append("\nتذكيرات اليوم القادمة (${upcoming.size}):\n")
            for (t in upcoming) {
                sb.append("• [${formatArabicTime(t.triggerAtMs)}] ${t.title}\n")
            }
        } else if (overdue.isEmpty()) {
            sb.append("\nلا توجد تذكيرات مستحقة اليوم.\n")
        }
        return sb.toString().trim()
    }

    fun buildShortNotification(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val unread = db.unhandledCount()
        val pending = db.getPendingReplies(limit = 50).size
        val endOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
        }.timeInMillis
        val due = db.getDueTasksUntil(endOfDay).size
        return "غير مقروءة: $unread • بانتظار ردك: $pending • تذكيرات اليوم: $due"
    }
}
