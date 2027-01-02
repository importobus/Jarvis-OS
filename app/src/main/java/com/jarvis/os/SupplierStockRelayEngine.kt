package com.jarvis.os

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Supplier Stock Relay Runtime Engine.
 * - Full state machine persisted in supplier_stock_checks
 * - Checks supplier replies first (multi-pending ambiguity guard, negation-first Yemeni/Arabic classifier)
 * - Backup supplier escalation on OUT_OF_STOCK or 5-min timeout
 * - Dispatch priority: (1) RemoteInput even when locked, (2) unlocked ActionEngine.sendWhatsAppDirect
 *   with header check, (3) QUEUED_LOCKED drained on ACTION_USER_PRESENT if <= 30m
 * - Mode A (default): 1-Tap Confirm via Dynamic Island + persistent Notification
 * - Mode B (AUTO_AVAILABLE): Full Auto-Reply ONLY on AVAILABLE, never on OUT_OF_STOCK/AMBIGUOUS
 */
object SupplierStockRelayEngine {
    private const val CHANNEL_ID = "jarvis_supplier_relay"
    const val ACTION_CONFIRM_SEND = "com.jarvis.os.ACTION_RELAY_CONFIRM_SEND"
    const val ACTION_CANCEL_CHECK = "com.jarvis.os.ACTION_RELAY_CANCEL_CHECK"
    const val EXTRA_CHECK_ID = "extra_check_id"

    private val holdReplyHistory = ConcurrentHashMap<String, Long>()
    private val supplierSbnCache = ConcurrentHashMap<Long, String>()

    fun cacheSupplierSbnKey(context: Context, senderRaw: String, sbnKey: String) {
        if (senderRaw.isBlank() || sbnKey.isBlank()) return
        val sup = runCatching { JarvisDb.getInstance(context).findSupplierBySender(senderRaw) }.getOrNull() ?: return
        supplierSbnCache[sup.id] = sbnKey
    }

    /**
     * Step 1: Check if an incoming WhatsApp message is a reply from a known supplier.
     * Returns true if consumed by the relay engine.
     */
    fun handlePotentialSupplierReply(
        context: Context,
        sbnKey: String,
        accountProfile: String,
        senderRaw: String,
        messageText: String
    ): Boolean {
        val appCtx = context.applicationContext
        val db = JarvisDb.getInstance(appCtx)
        val supplier = runCatching { db.findSupplierBySender(senderRaw) }.getOrNull() ?: return false
        supplierSbnCache[supplier.id] = sbnKey

        val activeChecks = runCatching { db.listActiveChecksForSupplier(supplier.id) }.getOrDefault(emptyList())
        if (activeChecks.isEmpty()) return false

        val now = System.currentTimeMillis()
        val oldestAge = now - activeChecks.first().createdAtMs
        val resolution = SupplierStockClassifier.resolvePendingSupplierReply(
            pendingCountForSupplier = activeChecks.size,
            oldestPendingAgeMs = oldestAge
        )

        return when (resolution) {
            SupplierStockClassifier.PendingReplyResolution.STALE_EXPIRED -> {
                for (c in activeChecks) {
                    db.updateSupplierStockCheck(
                        id = c.id,
                        state = SupplierStockClassifier.STATE_EXPIRED,
                        supplierReplyRaw = messageText,
                        nowMs = now
                    )
                }
                true
            }
            SupplierStockClassifier.PendingReplyResolution.AMBIGUOUS_MULTI_PENDING -> {
                // Multi-pending ambiguity guard: never guess which inquiry the supplier answered
                for (c in activeChecks) {
                    db.updateSupplierStockCheck(
                        id = c.id,
                        state = SupplierStockClassifier.STATE_AMBIGUOUS,
                        supplierReplyRaw = messageText,
                        nowMs = now
                    )
                }
                notifyUserAmbiguous(appCtx, supplier.name, messageText, activeChecks.size)
                true
            }
            SupplierStockClassifier.PendingReplyResolution.MATCH_SINGLE -> {
                val check = activeChecks.first()
                processSingleSupplierReply(appCtx, db, check, supplier, messageText, now)
                true
            }
            SupplierStockClassifier.PendingReplyResolution.NO_PENDING -> false
        }
    }

    private fun processSingleSupplierReply(
        context: Context,
        db: JarvisDb,
        check: SupplierStockCheckRow,
        supplier: SupplierDirectoryRow,
        messageText: String,
        now: Long
    ) {
        val classification = SupplierStockClassifier.classifySupplierReply(messageText)
        val binding = db.getStockCampaignBindingById(check.bindingId) ?: return

        when (classification.verdict) {
            SupplierStockClassifier.StockVerdict.AVAILABLE -> {
                db.updateSupplierStockCheck(
                    id = check.id,
                    state = SupplierStockClassifier.STATE_AWAITING_CONFIRM,
                    supplierReplyRaw = messageText,
                    extractedQty = classification.extractedQty,
                    extractedWholesaleCost = classification.extractedWholesaleCost,
                    nowMs = now
                )
                val customerReply = SupplierStockClassifier.renderCustomerSafeReply(
                    template = binding.replyTemplateAvailable,
                    campaignName = binding.campaignName,
                    priceYer = binding.customerPriceYer,
                    priceUsd = binding.customerPriceUsd,
                    currency = binding.currency,
                    verdict = SupplierStockClassifier.StockVerdict.AVAILABLE
                )
                if (SupplierStockClassifier.canAutoReplyCustomer(binding.autoReplyMode, classification.verdict)) {
                    // Mode B: Full Auto-Reply ONLY on AVAILABLE
                    val sent = dispatchToCustomer(context, check, customerReply)
                    if (sent) {
                        db.updateSupplierStockCheck(check.id, SupplierStockClassifier.STATE_CONFIRMED_SENT, nowMs = now)
                        notifySimple(context, check.id, "تم الرد تلقائياً للعميل ${check.customerName}", "${binding.campaignName} متوفر ✅")
                    } else {
                        showOneTapConfirm(context, check, binding, customerReply, "✅ متوفر")
                    }
                } else {
                    // Mode A (default): 1-Tap Confirm
                    showOneTapConfirm(context, check, binding, customerReply, "✅ متوفر عند ${supplier.name}")
                }
            }
            SupplierStockClassifier.StockVerdict.OUT_OF_STOCK -> {
                val backupId = binding.backupSupplierId
                val canEscalate = backupId != null &&
                    backupId > 0L &&
                    backupId != supplier.id &&
                    check.state != SupplierStockClassifier.STATE_BACKUP_ASKED
                if (canEscalate && backupId != null) {
                    val backupSup = db.getSupplierById(backupId)
                    if (backupSup != null && backupSup.active) {
                        val askMsg = "السلام عليكم، هل يتوفر لديكم «${binding.campaignName}» حالياً؟"
                        val dispatched = dispatchToSupplier(context, backupSup, askMsg)
                        db.updateSupplierStockCheck(
                            id = check.id,
                            state = if (dispatched) SupplierStockClassifier.STATE_BACKUP_ASKED else SupplierStockClassifier.STATE_QUEUED_LOCKED,
                            supplierId = backupSup.id,
                            supplierName = backupSup.name,
                            supplierReplyRaw = "primary_oos: $messageText",
                            extractedQty = 0,
                            extractedWholesaleCost = classification.extractedWholesaleCost,
                            expiresAtMs = now + SupplierStockClassifier.STALE_CUTOFF_MS,
                            nowMs = now
                        )
                        notifySimple(context, check.id, "نفد عند ${supplier.name} — تم تحويل السؤال للاحتياطي", backupSup.name)
                        return
                    }
                }
                db.updateSupplierStockCheck(
                    id = check.id,
                    state = SupplierStockClassifier.STATE_OUT_OF_STOCK,
                    supplierReplyRaw = messageText,
                    extractedQty = 0,
                    extractedWholesaleCost = classification.extractedWholesaleCost,
                    nowMs = now
                )
                val customerReply = SupplierStockClassifier.renderCustomerSafeReply(
                    template = "",
                    campaignName = binding.campaignName,
                    verdict = SupplierStockClassifier.StockVerdict.OUT_OF_STOCK
                )
                // NEVER auto-reply OUT_OF_STOCK — always 1-Tap Confirm
                showOneTapConfirm(context, check, binding, customerReply, "⚠️ غير متوفر عند ${supplier.name}")
            }
            SupplierStockClassifier.StockVerdict.AMBIGUOUS -> {
                db.updateSupplierStockCheck(
                    id = check.id,
                    state = SupplierStockClassifier.STATE_AMBIGUOUS,
                    supplierReplyRaw = messageText,
                    extractedQty = classification.extractedQty,
                    extractedWholesaleCost = classification.extractedWholesaleCost,
                    nowMs = now
                )
                // NEVER auto-reply AMBIGUOUS
                notifyUserAmbiguous(context, supplier.name, messageText, 1)
            }
        }
    }

    /**
     * Step 2: Check if an incoming customer message matches an enabled campaign binding.
     */
    fun handlePotentialCustomerInquiry(
        context: Context,
        sbnKey: String,
        accountProfile: String,
        customerName: String,
        messageText: String
    ): Boolean {
        val appCtx = context.applicationContext
        val db = JarvisDb.getInstance(appCtx)
        val bindings = runCatching { db.listStockCampaignBindings(onlyEnabled = true) }.getOrDefault(emptyList())
        if (bindings.isEmpty()) return false

        val matched = bindings.firstOrNull { b ->
            WaAutoReplyPolicy.matchKeyword(
                triggerType = WaAutoReplyPolicy.TRIGGER_KEYWORD_CONTAINS,
                patternRaw = b.keywordsRaw,
                patternNorm = b.keywordsNorm,
                messageText = messageText
            )
        } ?: return false

        val supplier = db.getSupplierById(matched.primarySupplierId) ?: return false
        if (!supplier.active) return false

        val now = System.currentTimeMillis()
        val recentChecks = db.listSupplierStockChecks(limit = 40)
        val inFlight = recentChecks.any {
            it.bindingId == matched.id &&
                it.state in listOf(
                    SupplierStockClassifier.STATE_PENDING_SUPPLIER,
                    SupplierStockClassifier.STATE_BACKUP_ASKED,
                    SupplierStockClassifier.STATE_QUEUED_LOCKED
                ) &&
                it.expiresAtMs > now
        }
        val lastConfirmed = recentChecks.firstOrNull {
            it.bindingId == matched.id &&
                (it.state == SupplierStockClassifier.STATE_CONFIRMED_SENT || it.state == SupplierStockClassifier.STATE_OUT_OF_STOCK)
        }
        val lastVerdict = when (lastConfirmed?.state) {
            SupplierStockClassifier.STATE_CONFIRMED_SENT -> SupplierStockClassifier.StockVerdict.AVAILABLE
            SupplierStockClassifier.STATE_OUT_OF_STOCK -> SupplierStockClassifier.StockVerdict.OUT_OF_STOCK
            else -> null
        }

        val lastAskMs = recentChecks.firstOrNull { it.supplierId == supplier.id }?.createdAtMs ?: 0L
        val asksLastHour = db.countSupplierAsksSince(supplier.id, now - 60L * 60L * 1000L)
        val asksLastDay = db.countSupplierAsksSince(supplier.id, now - 24L * 60L * 60L * 1000L)
        val custKey = "${matched.id}::${WaAutoReplyPolicy.normalizeText(customerName)}"
        val lastHoldMs = holdReplyHistory[custKey] ?: 0L

        val policy = SupplierStockClassifier.evaluateCustomerTrigger(
            SupplierStockClassifier.RelayPolicyInput(
                nowMs = now,
                hasInFlightForBinding = inFlight,
                lastConfirmedVerdict = lastVerdict,
                lastConfirmedAtMs = lastConfirmed?.updatedAtMs ?: 0L,
                lastSupplierAskedAtMs = lastAskMs,
                supplierAsksLastHour = asksLastHour,
                supplierAsksLastDay = asksLastDay,
                lastHoldSentToCustomerAtMs = lastHoldMs
            )
        )

        if (policy.sendHoldReplyToCustomer) {
            val holdText = SupplierStockClassifier.renderCustomerSafeReply(
                template = matched.replyTemplateHold,
                campaignName = matched.campaignName,
                verdict = SupplierStockClassifier.StockVerdict.AMBIGUOUS
            )
            if (JarvisNotificationService.replyToSbn(sbnKey, holdText).ok) {
                holdReplyHistory[custKey] = now
            }
        }

        when (policy.action) {
            SupplierStockClassifier.RelayDecisionAction.CACHE_HIT -> {
                val cachedVerdict = policy.cachedVerdict ?: return true
                val checkId = db.insertSupplierStockCheck(
                    bindingId = matched.id,
                    customerName = customerName,
                    customerSbnKey = sbnKey,
                    customerProfile = accountProfile,
                    supplierId = supplier.id,
                    supplierName = supplier.name,
                    state = SupplierStockClassifier.STATE_AWAITING_CONFIRM,
                    expiresAtMs = now + SupplierStockClassifier.STALE_CUTOFF_MS,
                    nowMs = now
                )
                val check = db.getSupplierStockCheckById(checkId) ?: return true
                val replyText = SupplierStockClassifier.renderCustomerSafeReply(
                    template = if (cachedVerdict == SupplierStockClassifier.StockVerdict.AVAILABLE) matched.replyTemplateAvailable else "",
                    campaignName = matched.campaignName,
                    priceYer = matched.customerPriceYer,
                    priceUsd = matched.customerPriceUsd,
                    currency = matched.currency,
                    verdict = cachedVerdict
                )
                if (SupplierStockClassifier.canAutoReplyCustomer(matched.autoReplyMode, cachedVerdict)) {
                    if (dispatchToCustomer(appCtx, check, replyText)) {
                        db.updateSupplierStockCheck(check.id, SupplierStockClassifier.STATE_CONFIRMED_SENT, nowMs = now)
                    } else {
                        showOneTapConfirm(appCtx, check, matched, replyText, "⚡ نتيجة حديثة (كاش 10د)")
                    }
                } else {
                    showOneTapConfirm(appCtx, check, matched, replyText, "⚡ نتيجة حديثة (كاش 10د)")
                }
            }
            SupplierStockClassifier.RelayDecisionAction.ASK_SUPPLIER -> {
                val askMsg = "السلام عليكم، هل يتوفر لديكم «${matched.campaignName}» حالياً؟"
                val dispatched = dispatchToSupplier(appCtx, supplier, askMsg)
                val state = if (dispatched) {
                    SupplierStockClassifier.STATE_PENDING_SUPPLIER
                } else {
                    SupplierStockClassifier.STATE_QUEUED_LOCKED
                }
                val checkId = db.insertSupplierStockCheck(
                    bindingId = matched.id,
                    customerName = customerName,
                    customerSbnKey = sbnKey,
                    customerProfile = accountProfile,
                    supplierId = supplier.id,
                    supplierName = supplier.name,
                    state = state,
                    expiresAtMs = now + SupplierStockClassifier.STALE_CUTOFF_MS,
                    nowMs = now
                )
                if (state == SupplierStockClassifier.STATE_QUEUED_LOCKED) {
                    notifySimple(appCtx, checkId, "الشاشة مقفلة — تم جدولة سؤال المورد ${supplier.name}", "سيُرسل تلقائياً فور فتح القفل (خلال 30د)")
                }
            }
            SupplierStockClassifier.RelayDecisionAction.COALESCED_WAIT,
            SupplierStockClassifier.RelayDecisionAction.HOLD_ONLY,
            SupplierStockClassifier.RelayDecisionAction.SKIP_RATE_LIMIT -> {
                // Hold reply already sent if permitted; avoid spamming supplier.
            }
        }
        return true
    }

    /**
     * Dispatch priority:
     * 1. RemoteInput via supplier's cached sbnKey (works even when screen is locked!)
     * 2. Unlocked & interactive screen -> ActionEngine.sendWhatsAppDirect with contact header verification
     * 3. Otherwise -> false (caller marks QUEUED_LOCKED to drain on ACTION_USER_PRESENT if <= 30m)
     */
    private fun dispatchToSupplier(context: Context, supplier: SupplierDirectoryRow, message: String): Boolean {
        val cachedKey = supplierSbnCache[supplier.id]
        if (!cachedKey.isNullOrBlank()) {
            val ri = JarvisNotificationService.replyToSbn(cachedKey, message)
            if (ri.ok) return true
        }
        if (isScreenUnlockedAndInteractive(context) && supplier.phone.isNotBlank() && ActionEngine.hasService()) {
            val res = ActionEngine.sendWhatsAppDirect(
                context = context,
                phone = supplier.phone,
                message = message,
                accountProfile = supplier.waAccountProfile,
                expectedContactName = supplier.name
            )
            if (!res.startsWith("فعّل") && !res.startsWith("محرك الأتمتة مشغول") && !res.startsWith("الشاشة مقفلة")) {
                return true
            }
        }
        return false
    }

    private fun dispatchToCustomer(context: Context, check: SupplierStockCheckRow, message: String): Boolean {
        if (check.customerSbnKey.isNotBlank()) {
            val ri = JarvisNotificationService.replyToSbn(check.customerSbnKey, message)
            if (ri.ok) return true
        }
        return false
    }

    fun isScreenUnlockedAndInteractive(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val unlocked = km?.isKeyguardLocked != true
        val interactive = pm?.isInteractive == true
        return unlocked && interactive
    }

    /**
     * Called from DeviceContextMonitor on Intent.ACTION_USER_PRESENT.
     * Drains QUEUED_LOCKED checks <= 30m old, and escalates expired 5m primary waits to backup supplier.
     */
    fun onUserPresent(context: Context) {
        val appCtx = context.applicationContext
        JarvisExecutors.uiDb.execute {
            runCatching {
                val db = JarvisDb.getInstance(appCtx)
                val now = System.currentTimeMillis()
                val queued = db.listSupplierStockChecks(
                    limit = 20,
                    states = listOf(SupplierStockClassifier.STATE_QUEUED_LOCKED)
                )
                for (check in queued) {
                    if (now > check.expiresAtMs || (now - check.createdAtMs) > SupplierStockClassifier.STALE_CUTOFF_MS) {
                        db.updateSupplierStockCheck(check.id, SupplierStockClassifier.STATE_EXPIRED, nowMs = now)
                        continue
                    }
                    val supplier = db.getSupplierById(check.supplierId) ?: continue
                    val binding = db.getStockCampaignBindingById(check.bindingId) ?: continue
                    val askMsg = "السلام عليكم، هل يتوفر لديكم «${binding.campaignName}» حالياً؟"
                    if (dispatchToSupplier(appCtx, supplier, askMsg)) {
                        db.updateSupplierStockCheck(check.id, SupplierStockClassifier.STATE_PENDING_SUPPLIER, nowMs = now)
                    }
                }
                checkTimeoutsAndEscalate(appCtx, db, now)
            }
        }
    }

    fun checkTimeoutsAndEscalate(context: Context, db: JarvisDb = JarvisDb.getInstance(context), now: Long = System.currentTimeMillis()) {
        val pending = db.listSupplierStockChecks(
            limit = 20,
            states = listOf(SupplierStockClassifier.STATE_PENDING_SUPPLIER)
        )
        for (check in pending) {
            if ((now - check.updatedAtMs) < SupplierStockClassifier.BACKUP_TIMEOUT_MS) continue
            val binding = db.getStockCampaignBindingById(check.bindingId) ?: continue
            val backupId = binding.backupSupplierId
            if (backupId != null && backupId > 0L && backupId != check.supplierId) {
                val backupSup = db.getSupplierById(backupId) ?: continue
                if (!backupSup.active) continue
                val askMsg = "السلام عليكم، هل يتوفر لديكم «${binding.campaignName}» حالياً؟"
                val dispatched = dispatchToSupplier(context, backupSup, askMsg)
                db.updateSupplierStockCheck(
                    id = check.id,
                    state = if (dispatched) SupplierStockClassifier.STATE_BACKUP_ASKED else SupplierStockClassifier.STATE_QUEUED_LOCKED,
                    supplierId = backupSup.id,
                    supplierName = backupSup.name,
                    supplierReplyRaw = "timeout_5m_escalated",
                    expiresAtMs = now + SupplierStockClassifier.STALE_CUTOFF_MS,
                    nowMs = now
                )
            }
        }
    }

    fun confirmAndSendCheck(context: Context, checkId: Long): Boolean {
        val appCtx = context.applicationContext
        val db = JarvisDb.getInstance(appCtx)
        val check = db.getSupplierStockCheckById(checkId) ?: return false
        val binding = db.getStockCampaignBindingById(check.bindingId) ?: return false
        val verdict = when (check.state) {
            SupplierStockClassifier.STATE_OUT_OF_STOCK -> SupplierStockClassifier.StockVerdict.OUT_OF_STOCK
            SupplierStockClassifier.STATE_AMBIGUOUS -> SupplierStockClassifier.StockVerdict.AMBIGUOUS
            else -> SupplierStockClassifier.StockVerdict.AVAILABLE
        }
        val text = SupplierStockClassifier.renderCustomerSafeReply(
            template = if (verdict == SupplierStockClassifier.StockVerdict.AVAILABLE) binding.replyTemplateAvailable else "",
            campaignName = binding.campaignName,
            priceYer = binding.customerPriceYer,
            priceUsd = binding.customerPriceUsd,
            currency = binding.currency,
            verdict = verdict
        )
        val sent = dispatchToCustomer(appCtx, check, text)
        if (sent) {
            db.updateSupplierStockCheck(check.id, SupplierStockClassifier.STATE_CONFIRMED_SENT)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(8200 + (check.id.toInt() and 0xFF))
        }
        return sent
    }

    fun cancelCheck(context: Context, checkId: Long) {
        JarvisDb.getInstance(context.applicationContext)
            .updateSupplierStockCheck(checkId, SupplierStockClassifier.STATE_CANCELLED)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(8200 + (checkId.toInt() and 0xFF))
    }

    private fun showOneTapConfirm(
        context: Context,
        check: SupplierStockCheckRow,
        binding: StockCampaignBindingRow,
        replyPreview: String,
        statusBadge: String
    ) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val confirmPi = PendingIntent.getBroadcast(
            context,
            (check.id.toInt() and 0x7FFF),
            Intent(context, RelayActionReceiver::class.java).apply {
                action = ACTION_CONFIRM_SEND
                putExtra(EXTRA_CHECK_ID, check.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelPi = PendingIntent.getBroadcast(
            context,
            ((check.id.toInt() + 1000) and 0x7FFF),
            Intent(context, RelayActionReceiver::class.java).apply {
                action = ACTION_CANCEL_CHECK
                putExtra(EXTRA_CHECK_ID, check.id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("$statusBadge • ${binding.campaignName}")
            .setContentText("العميل: ${check.customerName} — «${replyPreview.take(90)}»")
            .setStyle(NotificationCompat.BigTextStyle().bigText("العميل: ${check.customerName}\nالرد المقترح:\n$replyPreview"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_send, "إرسال للعميل ✅", confirmPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إلغاء", cancelPi)
            .build()
        runCatching { nm.notify(8200 + (check.id.toInt() and 0xFF), notif) }

        runCatching {
            JarvisDynamicIslandOverlay.showAppAwareCapsule(
                context = context,
                title = "$statusBadge • ${check.customerName}",
                subtitle = binding.campaignName,
                accentColor = android.graphics.Color.parseColor(ObsidianSheetFactory.ACCENT_SUCCESS),
                actionLabel = "إرسال",
                autoHideMs = 12_000L,
                onAction = {
                    JarvisExecutors.uiDb.execute { confirmAndSendCheck(context, check.id) }
                }
            )
        }
    }

    private fun notifyUserAmbiguous(context: Context, supplierName: String, rawReply: String, pendingCount: Int) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val title = if (pendingCount >= 2) "رد غير محسوم ($pendingCount طلبات مفتوحة)" else "رد مورد يحتاج مراجعة"
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("$title • $supplierName")
            .setContentText(rawReply.take(120))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(8500 + (supplierName.hashCode() and 0xFF), notif) }
    }

    private fun notifySimple(context: Context, id: Long, title: String, text: String) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(8200 + (id.toInt() and 0xFF), notif) }
    }

    fun buildHubSummary(context: Context): String {
        val db = JarvisDb.getInstance(context)
        val suppliers = runCatching { db.listSuppliers(onlyActive = true).size }.getOrDefault(0)
        val bindings = runCatching { db.listStockCampaignBindings(onlyEnabled = true).size }.getOrDefault(0)
        val active = runCatching { db.countActiveStockChecks() }.getOrDefault(0)
        return "الموردون: $suppliers • الحملات المرتبطة: $bindings • طلبات قيد المتابعة: $active"
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "تحويل الموردين (JARVIS)",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ch)
        }
    }

    class RelayActionReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context?.applicationContext ?: return
            val checkId = intent?.getLongExtra(EXTRA_CHECK_ID, -1L) ?: -1L
            if (checkId <= 0L) return
            when (intent?.action) {
                ACTION_CONFIRM_SEND -> JarvisExecutors.uiDb.execute { confirmAndSendCheck(ctx, checkId) }
                ACTION_CANCEL_CHECK -> JarvisExecutors.uiDb.execute { cancelCheck(ctx, checkId) }
            }
        }
    }
}
