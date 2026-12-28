package com.jarvis.os

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import jarvis.core.TextNorm
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class JarvisNotificationService : NotificationListenerService() {

    data class CachedReplyTarget(
        val sbnKey: String,
        val userHandle: String,
        val packageName: String,
        val senderRaw: String,
        val senderNorm: String,
        val remoteInput: RemoteInput,
        val pendingIntent: PendingIntent,
        val timestampMs: Long
    )

    data class ReplyResult(
        val ok: Boolean,
        val detail: String
    )

    data class LatestNotif(
        val title: String,
        val text: String,
        val packageName: String,
        val pendingIntent: PendingIntent?,
        val timestampMs: Long
    )

    companion object {
        @Volatile private var activeInstance: JarvisNotificationService? = null
        @Volatile private var latestNotif: LatestNotif? = null
        @Volatile var lastDisconnectedAtMs: Long = 0L
            private set
        @Volatile var lastConnectedAtMs: Long = 0L
            private set
        val inboxVersion = AtomicLong(0L)
        private val replyTargets = ConcurrentHashMap<String, CachedReplyTarget>()
        private val recentContentHashes = ConcurrentHashMap<String, Long>()
        private const val L1_DEDUP_WINDOW_MS = 15L * 60L * 1000L
        private const val LATEST_NOTIF_TTL_MS = 10L * 60L * 1000L
        private const val REPLY_TARGET_TTL_MS = 12L * 60L * 60L * 1000L
        private const val CALL_DEDUP_WINDOW_MS = 90L * 1000L
        private const val POST_FRESHNESS_MAX_AGE_MS = 90L * 1000L
        private const val REBIND_MIN_INTERVAL_MS = 60L * 1000L
        private val lastRebindAttemptMs = AtomicLong(0L)
        private val recentCallKeys = ConcurrentHashMap<String, Long>()
        private val groupMsgCountSuffixRx = Regex("\\s*\\(\\d+\\s+(?:messages?|رسالة|رسائل)\\)\\s*$", RegexOption.IGNORE_CASE)
        private val whatsappPkgs = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val carrierDialerPkgs = setOf(
            "com.android.server.telecom",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.transsion.dialer"
        )

        fun normalizeArabicDigits(raw: String): String {
            if (raw.isEmpty()) return raw
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                sb.append(
                    when (ch) {
                        in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                        in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                        else -> ch
                    }
                )
            }
            return sb.toString()
        }

        fun getLatestNotificationSnapshot(): LatestNotif? {
            val snap = latestNotif ?: return null
            if (System.currentTimeMillis() - snap.timestampMs > LATEST_NOTIF_TTL_MS) {
                return null
            }
            return snap
        }

        private fun isDuplicateInL1(userStr: String, pkg: String, sender: String, text: String, tsMs: Long): Boolean {
            val h = JarvisDb.computeContentHash(userStr, pkg, sender, text)
            val now = if (tsMs > 0L) tsMs else System.currentTimeMillis()
            if (recentContentHashes.size > 400) {
                val cutoff = now - L1_DEDUP_WINDOW_MS
                recentContentHashes.entries.removeIf { it.value < cutoff }
            }
            return claimNotificationDedup(recentContentHashes, h, now, L1_DEDUP_WINDOW_MS)
        }
        private val dbWriteExecutor = Executors.newSingleThreadExecutor()

        fun hasActiveReplyTarget(senderRaw: String, userHandle: String? = null): Boolean {
            val qNorm = TextNorm.key(cleanGroupTitle(senderRaw))
            if (qNorm.isBlank()) return false
            return replyTargets.values.any { t ->
                val senderMatch = t.senderNorm == qNorm || t.senderNorm.contains(qNorm) || qNorm.contains(t.senderNorm)
                val profileMatch = userHandle.isNullOrBlank() || t.userHandle == userHandle
                senderMatch && profileMatch
            }
        }

        fun isTwinHandle(userHandle: String): Boolean {
            return userHandle.isNotBlank() && userHandle != "UserHandle{0}"
        }

        internal fun cleanGroupTitle(rawTitle: String): String =
            groupMsgCountSuffixRx.replace(rawTitle.trim(), "").trim()

        fun syncActiveNotifications(context: Context): Int {
            val svc = activeInstance ?: return -1
            return try {
                dbWriteExecutor.submit<Int> {
                    var inserted = 0
                    try {
                        val list = svc.activeNotifications ?: return@submit 0
                        for (sbn in list) {
                            inserted += svc.captureSbn(context, sbn)
                        }
                    } catch (_: Throwable) {
                        return@submit -1
                    }
                    if (inserted > 0) inboxVersion.incrementAndGet()
                    inserted
                }.get()
            } catch (_: Throwable) {
                -1
            }
        }

        fun replySilently(
            context: Context,
            targetQuery: String,
            messageText: String,
            preferredUserHandle: String? = null
        ): ReplyResult {
            val svc = activeInstance
                ?: return ReplyResult(false, "خدمة الإشعارات (NLS) غير متصلة حالياً — فعّلها وحاول مجدداً.")
            if (messageText.isBlank()) {
                return ReplyResult(false, "نص الرسالة فارغ.")
            }
            if (replyTargets.isEmpty()) {
                syncActiveNotifications(context)
            }
            val qNorm = TextNorm.key(targetQuery)
            if (qNorm.isBlank()) {
                return ReplyResult(false, "لم يُحدد اسم المستلم للرد عبر RemoteInput.")
            }

            val key = FunctionalSafetyPolicy.selectReply(replyTargets.values.map {
                FunctionalSafetyPolicy.ReplyTarget(it.sbnKey, it.senderNorm, it.userHandle, it.timestampMs)
            }, qNorm, preferredUserHandle, System.currentTimeMillis(), REPLY_TARGET_TTL_MS)
                ?: return ReplyResult(false, "لا يوجد هدف رد حديث وفريد مطابق تمامًا للاسم والحساب المحدد. لم أرسل شيئًا.")
            return replyToSbn(key, messageText)
        }

        /**
         * Exact sbnKey RemoteInput reply with <12h freshness guarantee and zero Dual-WA ambiguity.
         */
        fun replyToSbn(sbnKey: String, messageText: String): ReplyResult {
            val svc = activeInstance
                ?: return ReplyResult(false, "خدمة الإشعارات (NLS) غير متصلة حالياً.")
            if (sbnKey.isBlank() || messageText.isBlank()) {
                return ReplyResult(false, "مفتاح الإشعار أو نص الرد فارغ.")
            }
            val target = replyTargets[sbnKey]
                ?: return ReplyResult(false, "لا يوجد هدف رد نشط للمفتاح المحدد.")
            if (runCatching { svc.activeNotifications?.any { it.key == sbnKey } == true }.getOrDefault(false).not())
                return ReplyResult(false, "الإشعار لم يعد نشطًا.")
            val ageMs = System.currentTimeMillis() - target.timestampMs
            if (ageMs < 0L || ageMs > REPLY_TARGET_TTL_MS) {
                replyTargets.remove(sbnKey)
                return ReplyResult(false, "انتهت صلاحية إشعار الرد (>12 ساعة).")
            }
            return try {
                val replyIntent = Intent()
                val bundle = Bundle()
                bundle.putCharSequence(target.remoteInput.resultKey, messageText)
                RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), replyIntent, bundle)
                target.pendingIntent.send(svc, 0, replyIntent)
                ReplyResult(true, "تم تسليم طلب الرد إلى التطبيق؛ لا يوجد تأكيد وصول عبر RemoteInput (${if (isTwinHandle(target.userHandle)) "Twin" else "أساسي"})")
            } catch (t: Throwable) {
                ReplyResult(false, "نتيجة إرسال غير مؤكدة؛ تحقق من المحادثة قبل إعادة المحاولة: ${t.javaClass.simpleName}")
            }
        }

        fun requestRebindSafe(context: Context) {
            val now = System.currentTimeMillis()
            val prev = lastRebindAttemptMs.get()
            if (now - prev < REBIND_MIN_INTERVAL_MS) return
            if (!lastRebindAttemptMs.compareAndSet(prev, now)) return
            try {
                requestRebind(ComponentName(context, JarvisNotificationService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        lastConnectedAtMs = System.currentTimeMillis()
        JarvisState.nlsLiveConnected = true
        dbWriteExecutor.execute {
            try {
                val list = activeNotifications ?: return@execute
                var inserted = 0
                for (sbn in list) inserted += captureSbn(this, sbn)
                if (inserted > 0) inboxVersion.incrementAndGet()
            } catch (_: Throwable) {
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        activeInstance = null
        replyTargets.clear()
        lastDisconnectedAtMs = System.currentTimeMillis()
        JarvisState.nlsLiveConnected = false
        requestRebindSafe(this)
    }

    private fun isDuplicateCallWithinWindow(dedupKey: String, nowMs: Long): Boolean {
        if (recentCallKeys.size > 120) {
            val cutoff = nowMs - CALL_DEDUP_WINDOW_MS
            recentCallKeys.entries.removeIf { it.value < cutoff }
        }
        return claimNotificationDedup(recentCallKeys, dedupKey, nowMs, CALL_DEDUP_WINDOW_MS)
    }

    private fun detectAccurateGroup(n: Notification, extras: Bundle?): Boolean {
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
        if (extras == null) return false
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return true
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        if (convTitle.isNotEmpty()) return true
        val msgsArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        }
        if (msgsArray != null && msgsArray.size >= 2) {
            val distinctSenders = HashSet<String>()
            for (item in msgsArray) {
                val b = item as? Bundle ?: continue
                val s = b.getCharSequence("sender")?.toString()?.trim().orEmpty()
                if (s.isNotEmpty()) distinctSenders.add(s)
                if (distinctSenders.size >= 2) return true
            }
        }
        return false
    }

    private fun isSelfOrEchoMessage(extras: Bundle?, text: String, sender: String): Boolean {
        if (sender.equals("You", ignoreCase = true) || sender == "أنت") return true
        if (text.startsWith("You:") || text.startsWith("أنت:")) return true
        val isFromMe = extras?.getBoolean("android.selfDisplayNameMatches", false) == true
        return isFromMe
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val appCtx = applicationContext
        val n = sbn.notification ?: return
        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == appCtx.packageName) return

        val nowMs = System.currentTimeMillis()
        val postTimeMs = if (sbn.postTime > 0L) sbn.postTime else nowMs
        val userStr = sbn.user?.toString() ?: "UserHandle{0}"
        val profile = if (isTwinHandle(userStr)) "TWIN" else "PRIMARY"
        val extras = n.extras
        val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val title = cleanGroupTitle(extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty())
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        // 1) Cache RemoteInput reply action SYNCHRONOUSLY at the top before any engine dispatch
        if (!isGroupSummary && title.isNotEmpty() && pkg in whatsappPkgs) {
            cacheReplyAction(sbn, userStr, pkg, title, n)
        }

        // 2) CATEGORY_CALL fast-path for WhatsApp packages BEFORE !sbn.isOngoing & isNoise()
        if (n.category == Notification.CATEGORY_CALL && pkg in whatsappPkgs && title.isNotEmpty()) {
            val callDedupKey = "$profile|$pkg|${WaAutoReplyPolicy.normalizeText(title)}"
            if (!isDuplicateCallWithinWindow(callDedupKey, nowMs)) {
                dbWriteExecutor.execute {
                    runCatching {
                        WaAutoReplyEngine.handleIncomingEvent(
                            context = appCtx,
                            sbnKey = sbn.key,
                            accountProfile = profile,
                            packageName = pkg,
                            senderRaw = title,
                            messageText = text,
                            eventKind = WaAutoReplyPolicy.EVENT_WA_CALL,
                            isGroup = false,
                            isSelfOrEcho = false
                        )
                    }
                }
            }
        }

        // 3) Carrier missed-call notification fallback (NO READ_CALL_LOG / SEND_SMS required)
        val lowText = text.lowercase()
        val isMissedCallNotif = pkg in carrierDialerPkgs &&
            (lowText.contains("missed call") || text.contains("مكالمة فائتة") || text.contains("لم يرد عليها"))
        if (isMissedCallNotif && !sbn.isOngoing && !isGroupSummary) {
            val dedupKey = "carrier|${WaAutoReplyPolicy.normalizeText(title)}"
            if (!isDuplicateCallWithinWindow(dedupKey, nowMs)) {
                dbWriteExecutor.execute {
                    runCatching { WaAutoReplyEngine.handleCarrierMissedCall(appCtx, sbn, title, text) }
                }
            }
        }

        if (!sbn.isOngoing && !isGroupSummary && (title.isNotEmpty() || text.isNotEmpty()) && !isNoise(title, text)) {
            latestNotif = LatestNotif(
                title = title,
                text = text,
                packageName = pkg,
                pendingIntent = n.contentIntent,
                timestampMs = postTimeMs
            )
            val template = extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            val isMsgStyle = template.contains("MessagingStyle", ignoreCase = true) ||
                n.category == Notification.CATEGORY_MESSAGE ||
                extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) == true
            val isGroupNotif = detectAccurateGroup(n, extras)
            val isCallNotif = n.category == Notification.CATEGORY_CALL
            runCatching {
                DrivingModeController.handleIncomingNotification(
                    context = appCtx,
                    pkg = pkg,
                    sender = title,
                    text = text,
                    isGroup = isGroupNotif,
                    isCallNotification = isCallNotif
                )
            }
            runCatching {
                AppAwareIslandRouter.dispatchToIsland(
                    context = appCtx,
                    packageName = pkg,
                    title = title,
                    text = text,
                    pendingIntent = n.contentIntent,
                    isMessageStyleOrCategory = isMsgStyle,
                    accountScope = userStr, group = isGroupNotif
                )
            }

            // 4) Dispatch fresh 1:1 WhatsApp messages to SupplierStockRelayEngine first, then WaAutoReplyEngine
            val isFreshPost = (nowMs - postTimeMs) in -5_000L..POST_FRESHNESS_MAX_AGE_MS
            val isEcho = isSelfOrEchoMessage(extras, text, title)
            if (pkg in whatsappPkgs &&
                !isGroupNotif &&
                !isCallNotif &&
                !isEcho &&
                isFreshPost &&
                !WaAutoReplyPolicy.isRedactedStub(text) &&
                !WaAutoReplyPolicy.isOtpOrBankMessage(text)
            ) {
                val sbnKeyCopy = sbn.key
                dbWriteExecutor.execute {
                    runCatching {
                        val communication = CommunicationIntelligence.assess(text)
                        if (communication.kind == CommunicationIntelligence.Kind.ADVERTISEMENT || communication.kind == CommunicationIntelligence.Kind.SECURITY) return@runCatching
                        SupplierStockRelayEngine.cacheSupplierSbnKey(appCtx, title, sbnKeyCopy)
                        val consumedBySupplier = SupplierStockRelayEngine.handlePotentialSupplierReply(
                            context = appCtx,
                            sbnKey = sbnKeyCopy,
                            accountProfile = profile,
                            senderRaw = title,
                            messageText = text
                        )
                        if (consumedBySupplier) return@runCatching

                        val consumedByCampaign = SupplierStockRelayEngine.handlePotentialCustomerInquiry(
                            context = appCtx,
                            sbnKey = sbnKeyCopy,
                            accountProfile = profile,
                            customerName = title,
                            messageText = text
                        )
                        if (consumedByCampaign) return@runCatching

                        WaAutoReplyEngine.handleIncomingEvent(
                            context = appCtx,
                            sbnKey = sbnKeyCopy,
                            accountProfile = profile,
                            packageName = pkg,
                            senderRaw = title,
                            messageText = text,
                            eventKind = WaAutoReplyPolicy.EVENT_MESSAGE,
                            isGroup = false,
                            isSelfOrEcho = false
                        )
                    }
                }
            }
        }
        dbWriteExecutor.execute {
            val inserted = captureSbn(appCtx, sbn)
            if (inserted > 0) inboxVersion.incrementAndGet()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        replyTargets.remove(sbn.key)
    }

    private fun cacheReplyAction(sbn: StatusBarNotification, userStr: String, pkg: String, senderRaw: String, n: Notification) {
        val actions = n.actions ?: return
        val cleanSender = cleanGroupTitle(senderRaw)
        if (cleanSender.isBlank()) return
        for (act in actions) {
            val inputs = act.remoteInputs ?: continue
            val pi = act.actionIntent ?: continue
            if (inputs.isNotEmpty()) {
                val norm = TextNorm.key(cleanSender)
                if (norm.isNotEmpty()) {
                    if (replyTargets.size > 100) {
                        val cutoff = System.currentTimeMillis() - 6L * 3600L * 1000L
                        replyTargets.entries.removeIf { it.value.timestampMs < cutoff }
                    }
                    replyTargets[sbn.key] = CachedReplyTarget(
                        sbnKey = sbn.key,
                        userHandle = userStr,
                        packageName = pkg,
                        senderRaw = cleanSender,
                        senderNorm = norm,
                        remoteInput = inputs[0],
                        pendingIntent = pi,
                        timestampMs = sbn.postTime
                    )
                    return
                }
            }
        }
    }

    private fun captureSbn(context: Context, sbn: StatusBarNotification): Int {
        val pkg = sbn.packageName ?: return 0
        val supportedPkgs = setOf(
            "com.whatsapp", "com.whatsapp.w4b",
            "org.telegram.messenger", "org.telegram.messenger.web",
            "com.google.android.apps.messaging", "com.instagram.android"
        )
        val n = sbn.notification ?: return 0
        if (pkg !in supportedPkgs && (!CommunicationPreferences.genericEnabled(context) ||
                n.category != Notification.CATEGORY_MESSAGE)) return 0
        val extras = n.extras ?: return 0
        val userStr = sbn.user?.toString() ?: "UserHandle{0}"
        val db = JarvisDb.getInstance(context)
        var added = 0

        val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val rawTitle = cleanGroupTitle(extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty())
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        // Cache active RemoteInput reply target (for PolicyGate-confirmed silent WhatsApp replies!)
        if (!isGroupSummary && rawTitle.isNotEmpty()) {
            cacheReplyAction(sbn, userStr, pkg, rawTitle, n)
        }

        // 1) Parse MessagingStyle EXTRA_MESSAGES if present
        val msgsArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        }
        if (msgsArray != null && msgsArray.isNotEmpty()) {
            for (item in msgsArray) {
                val b = item as? Bundle ?: continue
                val msgText = b.getCharSequence("text")?.toString()?.trim().orEmpty()
                val sender = cleanGroupTitle(b.getCharSequence("sender")?.toString()?.trim().orEmpty().ifEmpty { rawTitle })
                val ts = b.getLong("time", sbn.postTime)
                if (msgText.isNotEmpty() && !isNoise(sender, msgText) && !isDuplicateInL1(userStr, pkg, sender, msgText, ts)) {
                    if (db.insertInboxMessage(userStr, pkg, sender, msgText, ts)) added++
                }
            }
            return added
        }

        // 2) Fallback to single notification text
        if (!isGroupSummary && rawTitle.isNotEmpty() && rawText.isNotEmpty() && !isNoise(rawTitle, rawText) && !isDuplicateInL1(userStr, pkg, rawTitle, rawText, sbn.postTime)) {
            if (db.insertInboxMessage(userStr, pkg, rawTitle, rawText, sbn.postTime)) added++
        }
        return added
    }

    private fun isOtpOrSecretCode(text: String): Boolean =
        WaAutoReplyPolicy.isOtpOrBankMessage(text)

    private fun isNoise(title: String, text: String): Boolean {
        if (isOtpOrSecretCode(text)) return true
        if (WaAutoReplyPolicy.isRedactedStub(text)) return true
        val t = text.trim().lowercase()
        return t.contains("checking for new message") ||
            (t.contains("messages from ") && t.contains(" chat")) ||
            t.endsWith("...calling") || t == "calling..." || t == "calling" ||
            t.endsWith("...ringing") || t == "ringing..." || t == "ringing" ||
            (title.equals("WA Business", ignoreCase = true) && t.contains("new messages")) ||
            (title.equals("WhatsApp Business", ignoreCase = true) && t.contains("new messages"))
    }
}

/** Returns true for a duplicate without extending the original suppression window. */
internal fun claimNotificationDedup(entries: ConcurrentHashMap<String, Long>, key: String, now: Long, window: Long): Boolean {
    var duplicate = false
    entries.compute(key) { _, previous ->
        duplicate = previous != null && kotlin.math.abs(now - previous) < window
        if (duplicate) previous else now
    }
    return duplicate
}
