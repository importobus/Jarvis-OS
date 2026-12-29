package com.jarvis.os

import android.content.Context

/**
 * Clean UI-to-Core Facade Bridge (AndAgent-inspired).
 * Future UI/UX redesigns (XML or Jetpack Compose) bind exclusively to JarvisFacade
 * without touching ActionEngine, JarvisDb, or GeminiClient internals.
 */
object JarvisFacade {

    fun executeLocalCommand(context: Context, input: String): CommandResponse? {
        return CommandGrammar.handleLocalOnly(context, input)
    }

    fun executeHybridCommand(context: Context, input: String): CommandResponse {
        val local = CommandGrammar.handleLocalOnly(context, input)
        if (local != null) return local
        return GeminiClient.ask(context, input)
    }

    fun scanPhotos(context: Context): PhotoScanResult {
        return SmartPhotoCleaner.scanGallery(context)
    }

    fun getCampaignStatusText(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val pCount = db.countWaGroups("PRIMARY", onlyEnabled = true)
        val tCount = db.countWaGroups("TWIN", onlyEnabled = true)
        val campLine = db.getLatestCampaignReport().lines().firstOrNull() ?: "لا توجد حملات سابقة بعد."
        val todayCount = db.getTodayStatusSentCount()
        return "القروبات المفعّلة — أساسي: $pCount • منسوخ Twin: $tCount • اليوم: $todayCount حالة\n$campLine\nآخر حالة: ${ActionEngine.lastStatusMessage}"
    }

    fun getExcludedGroups(context: Context, profile: String): List<WaGroupItem> {
        return JarvisDb.getInstance(context).getDisabledWaGroups(profile)
    }

    fun getPrivacyAuditSummary(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val hasKey = !SecureVault.getApiKey(context).isNullOrBlank()
        val mems = db.memoryCount()
        val crashes = db.getRecentCrashes(5)
        return buildString {
            append("• التخزين: قاعدة بيانات SQLite محلية 100% على جهازك (وضع WAL السريع).\n")
            append("• التشفير: مفتاح API مشفر داخل AndroidKeyStore (AES-256-GCM) — الحالة: ${if (hasKey) "محفوظ ومشفّر ✅" else "غير مُضاف"}.\n")
            append("• الخوادم الخارجية: صفر خوادم للمطور — يُرسل فقط النص الضروري لمزود الذكاء عند تفعيلك لـ Gemini مع إخفاء الأرقام.\n")
            append("• الذاكرة المحلية: $mems سجل • التنظيف التلقائي للسجلات القديمة: كل 60 يوماً.\n")
            append("• أخطاء النظام المسجلة مؤخراً: ${crashes.size}")
        }
    }
}
