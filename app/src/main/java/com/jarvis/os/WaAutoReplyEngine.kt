package com.jarvis.os

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * WhatsApp Auto-Reply Runtime Engine.
 * - 0ms background RemoteInput delivery via JarvisNotificationService.replyToSbn()
 * - Strict 1:1 + in-memory wa_groups cache + OTP/bank + QuietHours + loop-breaker
 * - Master pause/resume persisted in SharedPreferences
 * - Carrier missed-call notification pill fallback (NO READ_CALL_LOG / SEND_SMS permissions)
 * - commitSuccess() ONLY after confirmed send
 */
object WaAutoReplyEngine {
    private const val PREFS_NAME = "jarvis_wa_auto_reply"
    private const val KEY_MASTER_ENABLED = "master_enabled"
    private const val CHANNEL_ID = "jarvis_auto_reply_calls"
    private const val GROUP_CACHE_TTL_MS = 5L * 60L * 1000L

    @Volatile private var cachedGroupNorms: Set<String> = emptySet()
    @Volatile private var groupCacheLoadedAtMs: Long = 0L
    private val loopBreakerPausedUntil = ConcurrentHashMap<String, Long>()
    private val recentReplyDedup = ConcurrentHashMap<String, Long>()
    private const val INFLIGHT_DEDUP_TTL_MS = 15_000L
    private fun pruneRecentDedup(nowMs: Long) {
        val it = recentReplyDedup.entries.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().value >= INFLIGHT_DEDUP_TTL_MS) it.remove()
        }
    }

    fun isMasterEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_MASTER_ENABLED, false)
    }

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply()
    }

    fun invalidateGroupCache() {
        groupCacheLoadedAtMs = 0L
    }

    private fun isKnownGroupCached(context: Context, senderRaw: String): Boolean {
        val now = System.currentTimeMillis()
        if (groupCacheLoadedAtMs == 0L || (now - groupCacheLoadedAtMs) > GROUP_CACHE_TTL_MS) {
            runCatching {
                val db = JarvisDb.getInstance(context)
                val primary = db.getWaGroups("PRIMARY", onlyEnabled = false)
                val twin = db.getWaGroups("TWIN", onlyEnabled = false)
                val set = HashSet<String>(primary.size + twin.size)
                for (g in primary) {
                    val n = WaAutoReplyPolicy.normalizeText(g.groupName)
                    if (n.isNotEmpty()) set.add(n)
                }
                for (g in twin) {
                    val n = WaAutoReplyPolicy.normalizeText(g.groupName)
                    if (n.isNotEmpty()) set.add(n)
                }
                cachedGroupNorms = set
                groupCacheLoadedAtMs = now
            }
        }
        val norm = WaAutoReplyPolicy.normalizeText(senderRaw)
        return norm.isNotEmpty() && norm in cachedGroupNorms
    }

    fun handleIncomingEvent(
        context: Context,
        sbnKey: String,
        accountProfile: String,
        packageName: String,
        senderRaw: String,
        messageText: String,
        eventKind: String = WaAutoReplyPolicy.EVENT_MESSAGE,
        isGroup: Boolean = false,
        isSelfOrEcho: Boolean = false
    ): Boolean {
        val appCtx = context.applicationContext
        if (!isMasterEnabled(appCtx)) return false
        if (senderRaw.isBlank()) return false

        val now = System.currentTimeMillis()
        pruneRecentDedup(now)
        val dedupKey = "$accountProfile|$sbnKey|${messageText.hashCode()}"
        val prevDedup = recentReplyDedup.putIfAbsent(dedupKey, now)
        if (prevDedup != null && now - prevDedup < INFLIGHT_DEDUP_TTL_MS) return false
        val db = JarvisDb.getInstance(appCtx)
        val rules = runCatching { db.listWaAutoReplyRules(onlyEnabled = true) }.getOrDefault(emptyList())
        if (rules.isEmpty()) return false

        val senderNorm = WaAutoReplyPolicy.normalizeText(senderRaw)
        val isKnownGroup = isGroup || isKnownGroupCached(appCtx, senderRaw)
        val quietNow = runCatching { QuietHours.isQuietNow(appCtx) }.getOrDefault(false)

        val input = WaAutoReplyPolicy.AutoReplyEvaluationInput(
            nowMs = now,
            masterEnabled = true,
            accountProfile = accountProfile,
            packageName = packageName,
            senderRaw = senderRaw,
            senderPhone = senderRaw,
            messageText = messageText,
            eventKind = eventKind,
            isGroup = isGroup,
            isKnownGroupFromCache = isKnownGroup,
            isSelfOrEcho = isSelfOrEcho,
            isQuietHoursNow = quietNow
        )

        val previewRule = WaAutoReplyPolicy.selectBestRule(rules, input)
        val baseRate = runCatching {
            db.getWaAutoReplyRateSnapshot(senderNorm, previewRule?.id ?: 0L, now)
        }.getOrDefault(WaAutoReplyPolicy.AutoReplyRateSnapshot())
        val memPause = loopBreakerPausedUntil[senderNorm] ?: 0L
        val rate = if (memPause > baseRate.senderPausedUntilMs) {
            baseRate.copy(senderPausedUntilMs = memPause)
        } else {
            baseRate
        }

        val decision = WaAutoReplyPolicy.evaluate(input, rules, rate)
        if (decision.triggerLoopBreakerPauseUntilMs > now) {
            loopBreakerPausedUntil[senderNorm] = decision.triggerLoopBreakerPauseUntilMs
        }

        if (!decision.shouldSend) {
            // Log only meaningful skips (avoid flooding logs for normal unmatched chats)
            if (decision.status != WaAutoReplyPolicy.DecisionStatus.SKIP_NO_MATCH &&
                decision.status != WaAutoReplyPolicy.DecisionStatus.SKIP_GROUP &&
                decision.status != WaAutoReplyPolicy.DecisionStatus.SKIP_SELF_ECHO
            ) {
                runCatching {
                    db.insertWaAutoReplyLog(
                        ruleId = decision.matchedRule?.id ?: 0L,
                        accountProfile = accountProfile,
                        packageName = packageName,
                        sbnKey = sbnKey,
                        senderRaw = senderRaw,
                        eventKind = eventKind,
                        incomingTextPreview = messageText,
                        replySent = "",
                        status = decision.status.name,
                        detail = decision.reason,
                        createdAtMs = now
                    )
                }
            }
            recentReplyDedup.remove(dedupKey, now)
            return false
        }

        val rule = decision.matchedRule ?: run { recentReplyDedup.remove(dedupKey, now); return false }
        val replyRes = JarvisNotificationService.replyToSbn(sbnKey, decision.replyText)
        if (replyRes.ok) {
            // commitSuccess ONLY after confirmed delivery
            runCatching {
                db.insertWaAutoReplyLog(
                    ruleId = rule.id,
                    accountProfile = accountProfile,
                    packageName = packageName,
                    sbnKey = sbnKey,
                    senderRaw = senderRaw,
                    eventKind = eventKind,
                    incomingTextPreview = messageText,
                    replySent = decision.replyText,
                    status = "SENT",
                    detail = "remote_input_ok",
                    createdAtMs = now
                )
            }
            return true
        } else {
            runCatching {
                db.insertWaAutoReplyLog(
                    ruleId = rule.id,
                    accountProfile = accountProfile,
                    packageName = packageName,
                    sbnKey = sbnKey,
                    senderRaw = senderRaw,
                    eventKind = eventKind,
                    incomingTextPreview = messageText,
                    replySent = decision.replyText,
                    status = "FAILED",
                    detail = replyRes.detail,
                    createdAtMs = now
                )
            }
            return false
        }
    }

    /**
     * Carrier missed-call notification pill fallback.
     * Does NOT require READ_CALL_LOG or SEND_SMS permissions.
     */
    fun handleCarrierMissedCall(context: Context, sbn: StatusBarNotification, callerLabel: String, text: String) {
        val appCtx = context.applicationContext
        if (!isMasterEnabled(appCtx)) return
        val db = JarvisDb.getInstance(appCtx)
        val callRules = runCatching {
            db.listWaAutoReplyRules(onlyEnabled = true)
                .filter { it.triggerType.equals(WaAutoReplyPolicy.TRIGGER_CALL, ignoreCase = true) }
        }.getOrDefault(emptyList())
        if (callRules.isEmpty()) return

        val rule = callRules.first()
        val displayCaller = callerLabel.ifBlank { "مكالمة فائتة" }
        ensureChannel(appCtx)

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val waIntent = Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse("https://api.whatsapp.com/send?text=${java.net.URLEncoder.encode(rule.replyText, "UTF-8")}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            appCtx,
            (sbn.key.hashCode() and 0x7FFF),
            waIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle("مكالمة فائتة من $displayCaller")
            .setContentText("اضغط لإرسال الرد الجاهز عبر واتساب")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_menu_send, "رد واتساب سريع", pi)
            .build()
        runCatching { nm.notify(7200 + (displayCaller.hashCode() and 0xFF), notif) }

        runCatching {
            JarvisDynamicIslandOverlay.showAppAwareCapsule(
                context = appCtx,
                title = "مكالمة فائتة: $displayCaller",
                subtitle = "اضغط للرد السريع عبر واتساب",
                accentColor = android.graphics.Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY),
                actionLabel = "رد",
                autoHideMs = 8000L,
                pendingIntent = pi
            )
        }
    }

    fun buildHubSummary(context: Context): String {
        val enabled = isMasterEnabled(context)
        val db = JarvisDb.getInstance(context)
        val activeRules = runCatching { db.listWaAutoReplyRules(onlyEnabled = true).size }.getOrDefault(0)
        val sentToday = runCatching { db.countWaAutoRepliesToday() }.getOrDefault(0)
        return if (enabled) {
            "نشط (1:1 فقط) • $activeRules قاعدة مفعّلة • $sentToday رد اليوم"
        } else {
            "متوقف • $activeRules قاعدة جاهزة • لا يرد على القروبات نهائياً"
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "ردود المكالمات الفائتة (JARVIS)",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
    }
}
