package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import jarvis.core.TextNorm
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Verified Accessibility ActionEngine for JARVIS OS v1.2.3.
 * Uses real viewIds confirmed from Phase 1 WA UI Probe on ITEL S686LN (com.whatsapp.w4b):
 * - MediaComposerActivity: status_mentions, caption_input, send
 * - StatusMentionsPickerActivity: menuitem_search, list, contactpicker_row_container,
 *   contactpicker_row_name, contactpicker_row_phone_type (empty == Group, "MOBILE" == Contact)
 */
object ActionEngine {
    enum class Mode { IDLE, INDEX_GROUPS, STATUS_CAMPAIGN, DIRECT_WA_SEND, SCAN_SUPPLIER_LABEL }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelFlag = AtomicBoolean(false)
    private val runGeneration = RunGenerationToken()
    @Volatile private var activeCampaignId: Long = -1L
    @Volatile private var awaitingTapStepKey: String? = null
    @Volatile private var awaitingTapProfile: String = "PRIMARY"
    @Volatile private var tapLatch: CountDownLatch? = null

    fun isAwaitingUserTap(): Boolean = awaitingTapStepKey != null

    fun onUserAssistedTap(svc: AccessibilityService, event: AccessibilityEvent) {
        val stepKey = awaitingTapStepKey ?: return
        val profile = awaitingTapProfile
        try {
            val src = event.source
            val rawViewId = src?.viewIdResourceName?.substringAfter(":id/", "")?.trim().orEmpty()
            val text = (src?.text?.toString() ?: event.text?.firstOrNull()?.toString()).orEmpty().trim()
            val desc = (src?.contentDescription?.toString() ?: event.contentDescription?.toString()).orEmpty().trim()
            val pkg = (src?.packageName?.toString() ?: event.packageName?.toString()).orEmpty().trim()
            val lower = (text + " " + desc).lowercase()
            if (lower.contains("always") || lower.contains("دائماً") || lower.contains("دائما")) {
                return
            }
            if (rawViewId.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty()) {
                WaSelectorConfig.saveLearnedStep(svc, profile, stepKey, WaSelectorConfig.LearnedStep(rawViewId, text, desc, pkg))
            }
            if (src != null) recycleSafe(src)
        } catch (_: Throwable) {
        }
        awaitingTapStepKey = null
        tapLatch?.countDown()
    }

    @Volatile var currentMode: Mode = Mode.IDLE
        private set
    @Volatile var lastStatusMessage: String = "محرك الأتمتة خامل."
        private set
    @Volatile private var serviceRef: AccessibilityService? = null
    @Volatile private var lastExternalScreenText: String = ""
    @Volatile private var lastExternalPackage: String = ""
    @Volatile private var lastExternalCaptureMs: Long = 0L
    @Volatile private var lastSnapshotTickMs: Long = 0L
    private const val SCREEN_SNAPSHOT_THROTTLE_MS = 1_500L
    private const val SCREEN_CACHE_TTL_MS = 90_000L

    fun getServiceContext(): Context? = serviceRef

    fun attachService(service: AccessibilityService) {
        serviceRef = service
    }

    fun detachService() {
        stopAll("تم فصل خدمة الحماية (Accessibility).")
        serviceRef = null
        lastExternalScreenText = ""
        lastExternalPackage = ""
        lastExternalCaptureMs = 0L
        lastSnapshotTickMs = 0L
    }

    internal fun isExternalPackage(myPkg: String, targetPkg: String?): Boolean {
        val p = targetPkg?.trim().orEmpty()
        if (p.isEmpty() || p == myPkg || p == "com.android.systemui") return false
        val low = p.lowercase()
        if (low.contains("inputmethod") || low.contains("gboard") || low.contains("honeyboard") || low.contains("swiftkey")) {
            return false
        }
        return true
    }

    internal fun isScreenCacheFresh(
        cachedAtMs: Long,
        nowMs: Long,
        ttlMs: Long,
        cachedPkg: String,
        currentPkg: String
    ): Boolean {
        if (cachedAtMs <= 0L || cachedPkg.isBlank()) return false
        val age = nowMs - cachedAtMs
        if (age < 0L || age > ttlMs) return false
        return currentPkg.isBlank() || currentPkg == cachedPkg
    }

    fun updateExternalSnapshot(svc: AccessibilityService, event: AccessibilityEvent?, overridePkg: String? = null) {
        val now = System.currentTimeMillis()
        if (now - lastSnapshotTickMs < SCREEN_SNAPSHOT_THROTTLE_MS) return
        val evPkg = overridePkg ?: event?.packageName?.toString()
        if (evPkg != null && !isExternalPackage(svc.packageName, evPkg)) return
        val root = safeRoot(svc) ?: return
        try {
            val rootPkg = root.packageName?.toString().orEmpty()
            if (!isExternalPackage(svc.packageName, rootPkg)) return
            lastSnapshotTickMs = now
            val captured = extractTextFromNodeTree(root, 2400)
            if (captured.isNotBlank()) {
                lastExternalScreenText = captured
                lastExternalPackage = rootPkg
                lastExternalCaptureMs = now
            }
        } catch (_: Throwable) {
        } finally {
            recycleSafe(root)
        }
    }

    fun getFreshExternalSnapshot(maxChars: Int = 1800, maxAgeMs: Long = SCREEN_CACHE_TTL_MS): String {
        val now = System.currentTimeMillis()
        if (!isScreenCacheFresh(lastExternalCaptureMs, now, maxAgeMs, lastExternalPackage, "")) return ""
        return lastExternalScreenText.take(maxChars).trim()
    }

    private fun extractTextFromNodeTree(root: AccessibilityNodeInfo, maxChars: Int): String {
        val sb = StringBuilder()
        val seen = HashSet<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 260 && sb.length < maxChars) {
            val n = stack.removeLast()
            visited++
            if (n.isPassword) continue
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && seen.add(t)) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(t)
            }
            for (i in (n.childCount - 1) downTo 0) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return sb.toString().take(maxChars).trim()
    }

    private fun waitForExternalForeground(svc: AccessibilityService, timeoutMs: Long = 1_500L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = safeRoot(svc)
            val pkg = root?.packageName?.toString().orEmpty()
            recycleSafe(root)
            if (isExternalPackage(svc.packageName, pkg)) return true
            Thread.sleep(150)
        }
        return false
    }

    fun isRunning(): Boolean = currentMode != Mode.IDLE || AutomationSupervisor.isBusy()
    fun hasService(): Boolean = serviceRef != null

    fun isAccessibilityEnabledInSystem(context: Context): Boolean {
        if (serviceRef != null) return true
        return try {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
            val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            enabled.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName }
        } catch (_: Throwable) {
            false
        }
    }

    fun stopAll(reason: String = "تم إيقاف الأتمتة فوراً.") {
        runGeneration.cancelAll()
        LocalRecipeRuntime.cancelAll()
        serviceRef?.let { svc -> UnifiedTaskRuntime.current()?.let { UnifiedTaskRuntime.cancel(svc,it.id) } }
        cancelFlag.set(true)
        AiCursorOverlay.hideNow()
        awaitingTapStepKey = null
        tapLatch?.countDown()
        val svc = serviceRef
        if (svc != null) {
            HumanGestureEngine.releaseActiveStrokeSafely(svc)
            TouchShieldOverlay.hide(svc)
        } else {
            TouchShieldOverlay.hideAny()
        }
        if (currentMode == Mode.STATUS_CAMPAIGN && svc != null) {
            try {
                JarvisDb.getInstance(svc).getCampaignById(activeCampaignId)?.let {
                    JarvisDb.getInstance(svc).updateCampaignStatus(it.id, "PAUSED")
                }
            } catch (_: Throwable) {
            }
        }
        if (SkydiveEngine.isSessionActive()) SkydiveEngine.stopSession(null, reason)
        AppTeachRecorder.stopAll(reason)
        svc?.let { runCatching { AppUiMapper.stopSession(it, announce = false) } }
        runCatching { VisualCalibrationOverlay.stop() }
        currentMode = Mode.IDLE
        // Workers retain their leases until their own cleanup completes.
        lastStatusMessage = reason
    }

    enum class LaunchResult { LAUNCHED_DIRECT, LAUNCHED_CHOOSER, FAILED }

    /**
     * Hands off an idle/waiting Skydive session cleanly before acquiring AutomationSupervisor,
     * while NEVER preempting an actively executing or confirmation-paused Skydive step.
     */
    private fun automationUnavailableMessage(): String {
        if (EmergencyLatch.isStopped()) return "الإيقاف الطارئ مفعّل. استأنف التشغيل صراحةً قبل بدء مهمة جديدة."
        val mode = currentMode
        val owner = AutomationSupervisor.currentOwner()
        return when {
            owner != null -> "محرك الأتمتة مشغول حالياً ($owner). أوقف المهمة أولاً."
            mode != Mode.IDLE -> "محرك الأتمتة ينهي مهمة ($mode). انتظر اكتمالها."
            else -> "تعذر حجز محرك الأتمتة. حاول مجدداً."
        }
    }

    internal fun tryAcquireWithSkydiveHandoff(owner: String): Boolean =
        acquireWithSkydiveHandoff(owner) != null

    private fun acquireWithSkydiveHandoff(owner: String): AutomationSupervisor.LeaseHandle? {
        if (EmergencyLatch.isStopped()) return null
        if (AutomationSupervisor.currentOwner() == "SKYDIVE" &&
            (SkydiveEngine.state == SkydiveEngine.State.WAITING_USER || SkydiveEngine.state == SkydiveEngine.State.IDLE)
        ) {
            val previousToken = AutomationSupervisor.currentToken() ?: return null
            if (AutomationSupervisor.currentOwner() != "SKYDIVE") return null
            SkydiveEngine.stopSession(null, "تم تسليم التحكم لمهمة $owner.")
            AutomationSupervisor.release("SKYDIVE", previousToken)
        }
        return AutomationSupervisor.tryAcquireHandle(owner)
    }

    /**
     * Launches WhatsApp Business / WhatsApp for either PRIMARY or HiOS TWIN profile.
     * Uses AccessibilityService context first (Android 15 BAL-exempt) and LauncherApps multi-profile for Twin.
     */
    internal val ARCHIVED_ROW_LABELS = listOf("المؤرشفة", "Archived")

    internal fun isArchivedRowLabel(label: String?): Boolean {
        val clean = label?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return ARCHIVED_ROW_LABELS.any { clean.contains(it, ignoreCase = true) }
    }

    internal fun preferredWhatsAppOrder(
        preferredPackage: String? = null,
        accountProfile: String = "PRIMARY"
    ): List<String> {
        val explicit = preferredPackage?.trim()?.takeIf { it.isNotEmpty() }
        return WaPackageAuthority.preferredOrder(
            accountProfile = accountProfile,
            configuredPrimaryPkg = explicit,
            configuredTwinPkg = explicit
        )
    }

    private fun isImeVisible(svc: AccessibilityService): Boolean {
        return try {
            val wins = svc.windows ?: return false
            wins.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.isActive } ||
                wins.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.root != null }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isComposerActivityOpen(svc: AccessibilityService): Boolean {
        if (!isWhatsAppForeground(svc)) return false
        val root = safeRoot(svc) ?: return false
        return try {
            findFirstByViewId(root, "status_mentions") != null ||
                findFirstByViewId(root, "send") != null
        } catch (_: Throwable) {
            false
        } finally {
            recycleSafe(root)
        }
    }

    fun launchWhatsAppForProfile(
        context: Context,
        svc: AccessibilityService?,
        accountProfile: String,
        preferredPackage: String? = null
    ): LaunchResult {
        val launcherCtx: Context = svc ?: context
        val pm = context.packageManager
        val pkgs = preferredWhatsAppOrder(preferredPackage, accountProfile)

        if (accountProfile.equals("TWIN", ignoreCase = true)) {
            // 1) Try secondary/cloned user profile via LauncherApps (HiOS / Android Dual App)
            try {
                val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
                val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
                val myHandle = Process.myUserHandle()
                val secondaryProfiles = um?.userProfiles?.filter { it != myHandle }.orEmpty()
                if (la != null && secondaryProfiles.isNotEmpty()) {
                    for (profile in secondaryProfiles) {
                        for (pkg in pkgs) {
                            val activities = try { la.getActivityList(pkg, profile) } catch (_: Throwable) { emptyList() }
                            val entry = activities.firstOrNull()
                            if (entry != null) {
                                la.startMainActivity(entry.componentName, profile, null, null)
                                return LaunchResult.LAUNCHED_DIRECT
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            // 2) Fallback: system chooser so user can pick Twin WhatsApp directly
            for (pkg in pkgs) {
                val base = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null } ?: continue
                base.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                try {
                    val chooser = Intent.createChooser(base, "اختر واتساب المنسوخ (Twin)").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    launcherCtx.startActivity(chooser)
                    return LaunchResult.LAUNCHED_CHOOSER
                } catch (_: Throwable) {
                }
            }
            return LaunchResult.FAILED
        }

        // PRIMARY profile: launch WhatsApp Business first, then standard WhatsApp
        for (pkg in pkgs) {
            val intent = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null } ?: continue
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            try {
                launcherCtx.startActivity(intent)
                return LaunchResult.LAUNCHED_DIRECT
            } catch (_: Throwable) {
                try {
                    context.startActivity(intent)
                    return LaunchResult.LAUNCHED_DIRECT
                } catch (_: Throwable) {
                }
            }
        }
        return LaunchResult.FAILED
    }

    // ─── Mode 1: Group Indexer (reads ONLY groups where phone_type is empty) ───
    fun startGroupIndexing(context: Context, accountProfile: String): String {
        val svc = serviceRef ?: return "فعّل إذن الحماية (Accessibility) أولاً."
        if (currentMode != Mode.IDLE) return automationUnavailableMessage()
        val indexLeaseToken = acquireWithSkydiveHandoff("INDEX_GROUPS")?.token
            ?: return automationUnavailableMessage()

        cancelFlag.set(false)
        currentMode = Mode.INDEX_GROUPS
        val label = if (accountProfile == "TWIN") "المنسوخ (Twin)" else "الأساسي (Primary)"
        lastStatusMessage = "جاري فتح واتساب $label لسحب القروبات... افتح شاشة المنشن (@)."

        TouchShieldOverlay.show(
            svc,
            "JARVIS • جاري فتح واتساب ($label) — افتح شاشة @ لسحب القروبات",
            stopOnOutsideTouch = false
        ) {
            stopAll("تم إيقاف سحب القروبات بلمس الشريط العلوي.")
        }

        val launchRes = launchWhatsAppForProfile(context, svc, accountProfile)
        if (launchRes == LaunchResult.FAILED) {
            try {
                stopAll("تعذر فتح واتساب ($label) — تأكد من تثبيت واتساب أو واتساب للأعمال.")
            } finally {
                currentMode = Mode.IDLE
                AutomationSupervisor.release("INDEX_GROUPS", indexLeaseToken)
            }
            return lastStatusMessage
        }

        worker.execute {
            var addedTotal = 0
            var staleScrolls = 0
            val deadlineMs = System.currentTimeMillis() + 180_000L

            try {
                val db = JarvisDb.getInstance(svc)
                val rules = WaSelectorConfig.get(svc)
                // Wait up to 60 seconds for user to open StatusMentionsPickerActivity (@)
                var pickerFound = false
                val waitLimit = System.currentTimeMillis() + 60_000L
                while (!cancelFlag.get() && System.currentTimeMillis() < waitLimit) {
                    val found = rules.rowContainerIds.any { id -> findNodeByViewId(svc, id) != null }
                    if (found) {
                        pickerFound = true
                        break
                    }
                    val rem = ((waitLimit - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                    TouchShieldOverlay.update("بانتظار فتح شاشة @ في واتساب ($label) • ${rem}ث")
                    Thread.sleep(700)
                }
                if (!pickerFound && !cancelFlag.get()) {
                    lastStatusMessage = "انتهت مهلة الانتظار (60ث) قبل فتح شاشة المنشن (@) في واتساب."
                    return@execute
                }
                if (!cancelFlag.get()) Thread.sleep(650)

                val deviceContactsNorm = GroupExclusionEngine.loadNormalizedDeviceContactNames(svc)
                val vipNorm = GroupExclusionEngine.loadNormalizedVipNames(svc)
                val excludeRulesNorm = db.getExcludeKeywords().map { PhoneContactsHelper.normalizeForCmd(it) }.filter { it.isNotEmpty() }
                var lastPageSig = ""

                while (!cancelFlag.get() && System.currentTimeMillis() < deadlineMs && staleScrolls < 4) {
                    val root = resolveExternalRoot(svc) ?: safeRoot(svc) ?: break
                    val rows = rules.rowContainerIds.flatMap { findAllByViewId(root, it) }
                    val pageNames = ArrayList<String>(rows.size)
                    for (row in rows) {
                        val phoneType = rules.rowPhoneTypeIds.firstNotNullOfOrNull {
                            findFirstByViewId(row, it)?.text?.toString()?.trim()
                        }.orEmpty()
                        val statusSub = rules.rowStatusIds.firstNotNullOfOrNull {
                            findFirstByViewId(row, it)?.text?.toString()?.trim()
                        }.orEmpty()
                        val name = rules.rowNameIds.firstNotNullOfOrNull {
                            findFirstByViewId(row, it)?.text?.toString()?.trim()
                        }.orEmpty()
                        if (name.isNotEmpty()) pageNames.add(name)
                        if (GroupExclusionEngine.isLikelyIndividualRow(name, phoneType, statusSub, deviceContactsNorm, vipNorm)) continue
                        if (name.isNotEmpty() && db.upsertWaGroup(accountProfile, name)) {
                            val nameNorm = PhoneContactsHelper.normalizeForCmd(name)
                            if (excludeRulesNorm.any { r -> nameNorm.contains(r) }) {
                                db.setWaGroupsEnabledByKeyword(name, false, accountProfile)
                            }
                            addedTotal++
                        }
                    }

                    val totalInDb = db.countWaGroups(accountProfile, onlyEnabled = false)
                    TouchShieldOverlay.update("سحب قروبات $label • جديد: $addedTotal • الإجمالي: $totalInDb")

                    val pageSig = pageNames.joinToString("|")
                    if (shouldIncrementStale(lastPageSig, pageSig)) staleScrolls++ else staleScrolls = 0
                    if (pageSig.isNotEmpty()) lastPageSig = pageSig

                    val listNode = rules.listIds.firstNotNullOfOrNull { findFirstByViewId(root, it) }
                    val scrolled = (listNode?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) == true) ||
                        (listNode?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true) ||
                        scrollMentionSearchResults(svc)
                    recycleSafe(root)
                    if (!scrolled) break
                    Thread.sleep(950)
                }

                val finalCount = db.countWaGroups(accountProfile, onlyEnabled = false)
                db.logAudit("USER", "INDEX_WA_GROUPS", accountProfile, "READ", "EXECUTE", "added=$addedTotal,total=$finalCount")
                lastStatusMessage = "انتهى سحب قروبات $label ✅ (جديدة: $addedTotal • الإجمالي: $finalCount)"
            } catch (t: Throwable) {
                lastStatusMessage = "توقف سحب القروبات: ${t.message}"
                runCatching { JarvisDb.getInstance(svc).logCrash("IndexGroups", "${t.javaClass.simpleName}: ${t.message}") }
            } finally {
                val finalMsg = lastStatusMessage
                try { TouchShieldOverlay.hide(svc) } finally {
                    currentMode = Mode.IDLE
                    AutomationSupervisor.release("INDEX_GROUPS", indexLeaseToken)
                }
                try {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        try {
                            android.widget.Toast.makeText(svc.applicationContext, finalMsg, android.widget.Toast.LENGTH_LONG).show()
                        } catch (_: Throwable) {}
                    }
                } catch (_: Throwable) {}
            }
        }
        return lastStatusMessage
    }

    // ─── Mode 2: Resumable Status Mention Campaign (5 groups per status) ───
    fun startOrResumeStatusCampaign(context: Context, campaignId: Long, teachFirstChunk: Boolean = false): String {
        val svc = serviceRef ?: return "فعّل إذن الحماية (Accessibility) أولاً."
        val db = JarvisDb.getInstance(svc)
        val campaign = db.getCampaignById(campaignId) ?: return "الحملة المحددة غير موجودة."
        if (!FunctionalSafetyPolicy.canStartCampaign(campaign.status)) return "الحملة ليست قابلة للاستئناف (${campaign.status})."
        if (currentMode != Mode.IDLE) return automationUnavailableMessage()
        val campaignLeaseToken = acquireWithSkydiveHandoff("STATUS_CAMPAIGN")?.token
            ?: return automationUnavailableMessage()
        try {
            val recoveredUnknown = db.recoverSubmittingChunksAsUnknown()
            if (recoveredUnknown > 0) db.logAudit("SYSTEM", "RECOVER_UNKNOWN_CHUNKS", "campaign=$campaignId", "LOCAL", "WARN", "count=$recoveredUnknown")
            db.updateCampaignStatus(campaignId, "RUNNING")
        } catch (e: Exception) {
            AutomationSupervisor.release("STATUS_CAMPAIGN", campaignLeaseToken)
            return "لم تبدأ الحملة: ${e.javaClass.simpleName}"
        }
        activeCampaignId = campaign.id
        val gen = runGeneration.startNewRun()
        cancelFlag.set(false)
        currentMode = Mode.STATUS_CAMPAIGN
        lastStatusMessage = "بدأت حملة الحالات (#${campaign.id})..."

        TouchShieldOverlay.show(
            svc,
            "JARVIS • جاري تشغيل حملة الحالات... (اضغط الشريط أو خفض الصوت ×2 للإيقاف)",
            stopOnOutsideTouch = false
        ) {
            stopAll("تم إيقاف الحملة مؤقتاً (يمكن الاستئناف من نفس النقطة).")
        }

        worker.execute {
            var completedInWave = 0
            var thermalPaused = false
            try {
                while (!cancelFlag.get() && runGeneration.isActive(gen)) {
                    // Thermal / Low-Voltage Auto-Pause & Auto-Resume Campaign Governor
                    val health = SystemHealthGuard.check(svc, isUserInitiated = true)
                    val govDecision = ThermalCampaignGovernor.evaluate(health, thermalPaused)
                    val isLowBatt = health.batteryPct in 1..15 && !health.charging
                    val isThermalWarn = health.tempC >= 45.0f
                    OrganismStateBus.update {
                        it.copy(
                            lowVoltageAlert = health.voltageWarning,
                            lowBatteryAlert = isLowBatt,
                            thermalWarning = isThermalWarn,
                            emotion = when {
                                isThermalWarn || health.voltageWarning -> OrganismStateBus.Emotion.SURPRISED
                                else -> OrganismStateBus.Emotion.WAITING
                            }
                        )
                    }
                    if (govDecision == ThermalCampaignGovernor.Decision.HARD_STOP || !health.ok) {
                        db.updateCampaignStatus(campaign.id, "PAUSED")
                        lastStatusMessage = "تم إيقاف الحملة مؤقتاً لحماية الجهاز: ${health.reason}"
                        break
                    }
                    if (govDecision == ThermalCampaignGovernor.Decision.PAUSE_THERMAL ||
                        govDecision == ThermalCampaignGovernor.Decision.PAUSE_LOW_VOLTAGE
                    ) {
                        thermalPaused = true
                        lastStatusMessage = "هدنة حماية تلقائية (${health.reason}) — ستستأنف الحملة تلقائياً عند استقرار الحرارة/الجهد."
                        TouchShieldOverlay.update(lastStatusMessage)
                        Thread.sleep(15_000L)
                        continue
                    }
                    thermalPaused = false

                    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                    if (km?.isKeyguardLocked == true) {
                        db.updateCampaignStatus(campaign.id, "PAUSED")
                        lastStatusMessage = "توقفت الحملة مؤقتاً لأن الشاشة قُفلت — افتح الشاشة واضغط استئناف."
                        break
                    }
                    val dailyCap = SecureVault.getDailyStatusCap(context)
                    if (db.getTodayStatusSentCount() >= dailyCap) {
                        db.updateCampaignStatus(campaign.id, "PAUSED")
                        lastStatusMessage = "توقف أمان يومي (Anti-Ban): وصلت إلى $dailyCap حالة اليوم. يمكنك الاستئناف غداً."
                        break
                    }
                    val chunk = db.getNextPendingChunk(campaign.id)
                    if (chunk == null) {
                        db.updateCampaignStatus(campaign.id, "DONE")
                        val (d, f, _) = db.countChunksByStatus(campaign.id)
                        val tot = d + f
                        lastStatusMessage = "انتهت الحملة ✅ (نجح: $d/$tot • فشل: $f)"
                        db.logAudit("USER", "STATUS_CAMPAIGN_DONE", campaign.accountProfile, "EXTERNAL", "EXECUTE", "done=$d,failed=$f")
                        break
                    }

                    val (doneBefore, failedBefore, pendingBefore) = db.countChunksByStatus(campaign.id)
                    val totalChunks = doneBefore + failedBefore + pendingBefore
                    val groups = parseJsonStringList(chunk.groupsJson)
                    TouchShieldOverlay.update("دفعة ${chunk.chunkIndex + 1}/$totalChunks • نجح:$doneBefore فشل:$failedBefore • ${campaign.accountProfile}")
                    val frac = if (totalChunks > 0) (doneBefore.toFloat() / totalChunks.toFloat()).coerceIn(0f, 1f) else 0f
                    OrganismStateBus.update {
                        it.copy(
                            emotion = OrganismStateBus.Emotion.WAITING,
                            orbitProgress = frac,
                            orbitLabel = "$doneBefore/$totalChunks"
                        )
                    }

                    val rulesCheck = WaSelectorConfig.get(context)
                    val rootCheck = try { svc.rootInActiveWindow } catch (_: Throwable) { null }
                    val isRateLimited = rootCheck != null && hasAnyKeywordInTree(rootCheck, rulesCheck.rateLimitKeywords)
                    recycleSafe(rootCheck)
                    if (isRateLimited) {
                        db.updateCampaignStatus(campaign.id, "PAUSED")
                        lastStatusMessage = "تحذير أمان من واتساب (Rate Limit) — تم إيقاف الحملة لحماية الحساب."
                        break
                    }
                    val (ok, failReason) = executeSingleStatusChunk(svc, db, campaign, chunk.id, groups, teachThisChunk = (teachFirstChunk && chunk.chunkIndex == 0))
                    if (cancelFlag.get()) {
                        db.updateCampaignStatus(campaign.id, "PAUSED")
                        break
                    }

                    if (ok) {
                        db.updateChunkStatus(chunk.id, "DONE")
                        completedInWave++
                    } else {
                        db.updateChunkStatus(chunk.id, "FAILED", failReason)
                    }

                    // Post-send composer-closed verification gate before cooldown
                    if (ok && !cancelFlag.get()) {
                        var closeChecks = 0
                        while (closeChecks < 12 && !cancelFlag.get()) {
                            val gate = MentionSelectionVerifier.evaluatePostSendCooldownGate(isComposerActivityOpen(svc))
                            if (gate == MentionSelectionVerifier.GateDecision.ALLOW) break
                            Thread.sleep(500)
                            closeChecks++
                        }
                    }

                    // Human-like anti-spam delay + wave cooldown
                    val nextExists = db.getNextPendingChunk(campaign.id) != null
                    if (nextExists && !cancelFlag.get()) {
                        val (doneAfter, failedAfter, _) = db.countChunksByStatus(campaign.id)
                        val waitSec = if (completedInWave >= campaign.waveSize) {
                            completedInWave = 0
                            90
                        } else {
                            Random.nextInt(campaign.delayMinSec, campaign.delayMaxSec + 1)
                        }
                        for (sec in waitSec downTo 1) {
                            if (cancelFlag.get()) break
                            TouchShieldOverlay.update("استراحة ${sec}ث • نجح:$doneAfter فشل:$failedAfter من $totalChunks")
                            Thread.sleep(1_000)
                        }
                    }
                }
            } catch (t: Throwable) {
                lastStatusMessage = "توقفت الحملة مؤقتاً: ${t.message}"
                runCatching { db.logCrash("StatusCampaign", "${t.javaClass.simpleName}: ${t.message}") }
                runCatching { db.updateCampaignStatus(campaign.id, "PAUSED") }.onFailure {
                    lastStatusMessage = "توقفت الحملة وتعذر حفظ حالة الإيقاف: ${it.javaClass.simpleName}"
                }
            } finally {
                try { TouchShieldOverlay.hide(svc) } finally {
                    currentMode = Mode.IDLE
                    activeCampaignId = -1L
                    AutomationSupervisor.release("STATUS_CAMPAIGN", campaignLeaseToken)
                }
            }
        }
        return "انطلقت حملة الحالات (#$campaignId) ✅ — اضغط خفض الصوت مرتين للإيقاف الفوري في أي وقت."
    }

    private fun isWhatsAppForeground(svc: AccessibilityService): Boolean {
        val pkg = try { svc.rootInActiveWindow?.packageName?.toString().orEmpty() } catch (_: Throwable) { "" }
        return WaPackageAuthority.isWhatsAppPackage(pkg)
    }

    private val hardPaymentKeywords = listOf(
        "estimated total", "estimated cost", "ad account", "ad account restricted",
        "message pricing", "meta terms", "mastercard", "payment was declined",
        "suggested audiences", "existing audiences",
        "حساب إعلاني", "التكلفة المقدرة", "رسوم الرسائل", "شروط ميتا", "ماستركارد", "تم رفض الدفع",
        "جمهور مقترح", "مراجعة البث"
    )

    private val conditionalBroadcastKeywords = listOf(
        "business broadcast", "new business broadcast", "new broadcast",
        "بث تجاري", "بث جديد"
    )

    fun isForbiddenBroadcastText(text: String, myStatusVisible: Boolean = false): Boolean {
        val lower = text.lowercase()
        if (hardPaymentKeywords.any { lower.contains(it.lowercase()) }) return true
        if (!myStatusVisible && conditionalBroadcastKeywords.any { lower.contains(it.lowercase()) }) return true
        return false
    }

    private fun findFirstKeywordInTree(root: AccessibilityNodeInfo, keywords: List<String>): String? {
        val lowerKws = keywords.map { it to it.lowercase() }
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 150) {
            val n = stack.removeLast()
            visited++
            val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
            if (t.isNotBlank()) {
                for ((orig, low) in lowerKws) {
                    if (t.contains(low)) return orig
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return null
    }

    private fun findMatchedBroadcastKeyword(svc: AccessibilityService): String? {
        val root = safeRoot(svc) ?: return null
        return try {
            val rules = WaSelectorConfig.get(svc)
            val hasMyStatus = findMyStatusNode(svc, rules) != null
            val hitHard = findFirstKeywordInTree(root, hardPaymentKeywords)
            if (hitHard != null) return hitHard
            if (!hasMyStatus) {
                return findFirstKeywordInTree(root, conditionalBroadcastKeywords)
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            recycleSafe(root)
        }
    }

    private fun isForbiddenBroadcastOrPaymentScreen(svc: AccessibilityService): Boolean =
        findMatchedBroadcastKeyword(svc) != null

    private fun isBroadcastLikeNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val p1 = node.parent
        val p2 = p1?.parent
        val parts = listOf(
            node.text?.toString(),
            node.contentDescription?.toString(),
            p1?.text?.toString(),
            p1?.contentDescription?.toString(),
            p2?.text?.toString(),
            p2?.contentDescription?.toString()
        )
        val combined = parts.filterNotNull().joinToString(" ").lowercase()
        return combined.contains("broadcast") || combined.contains("بث") ||
            combined.contains("estimated") || combined.contains("ad account") ||
            combined.contains("mastercard") || combined.contains("إعلان") || combined.contains("اعلان") ||
            combined.contains("suggested audiences") || combined.contains("boost") || combined.contains("ترويج")
    }

    private fun isForbiddenAlwaysNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val t = node.text?.toString().orEmpty().lowercase()
        val d = node.contentDescription?.toString().orEmpty().lowercase()
        return t == "always" || d == "always" || t.contains("دائماً") || t.contains("دائما") || d.contains("دائماً")
    }

    private fun findByLearnedStep(svc: AccessibilityService, profile: String, stepKey: String): AccessibilityNodeInfo? {
        val learned = WaSelectorConfig.getLearnedStep(svc, profile, stepKey) ?: return null
        if (learned.viewId.isNotEmpty()) {
            val n = findNodeByViewId(svc, learned.viewId)
            if (n != null && !isForbiddenAlwaysNode(n)) return n
        }
        val labels = listOf(learned.text, learned.desc).filter { it.isNotBlank() }
        if (labels.isNotEmpty()) {
            val n = findNodeByExactOrDesc(svc, labels)
            if (n != null && !isForbiddenAlwaysNode(n)) return n
        }
        return null
    }

    private fun waitForUserAssistedTap(svc: AccessibilityService, profile: String, stepKey: String, labelAr: String, timeoutSec: Long = 25L): Boolean {
        val latch = CountDownLatch(1)
        awaitingTapProfile = profile
        awaitingTapStepKey = stepKey
        tapLatch = latch
        TouchShieldOverlay.setRescueMode(true, "🖐️ اضغط «$labelAr» بيدك الآن ليحفظه JARVIS ويكمل تلقائياً")
        val ok = try {
            latch.await(timeoutSec, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        } finally {
            awaitingTapStepKey = null
            tapLatch = null
            TouchShieldOverlay.setRescueMode(false, "JARVIS • جاري الإكمال تلقائياً...")
        }
        if (ok) Thread.sleep(650)
        return ok
    }

    internal fun splitScriptBoundaries(input: String): String {
        if (input.length < 2) return input
        fun scriptClass(c: Char): Int = when {
            c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' || c in '\u08A0'..'\u08FF' -> 1 // Arabic
            c in 'A'..'Z' || c in 'a'..'z' -> 2 // Latin
            c.isDigit() -> 3 // Digit
            else -> 0
        }
        val sb = StringBuilder(input.length + 8)
        var prevClass = 0
        for (ch in input) {
            val curClass = scriptClass(ch)
            if (prevClass != 0 && curClass != 0 && curClass != prevClass) {
                if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') sb.append(' ')
            }
            sb.append(ch)
            prevClass = curClass
        }
        return sb.toString()
    }

    private fun cleanSearchQuery(raw: String): String {
        val noCtrl = raw
            .replace("\u0640", "")
            .replace("\uFE0F", "")
            .replace("\u20E3", "")
            .replace("{", " ")
            .replace("}", " ")
        val spaced = splitScriptBoundaries(noCtrl)
        val sb = StringBuilder(spaced.length)
        for (ch in spaced) {
            if (ch.isLetterOrDigit() || ch == ' ') sb.append(ch) else sb.append(' ')
        }
        val cleaned = sb.toString().replace(Regex("\\s+"), " ").trim()
        return if (cleaned.length >= 2) cleaned else raw.trim()
    }

    internal fun cleanSearchQueryPreserveTatweel(raw: String): String {
        val noCtrl = raw
            .replace("\uFE0F", "")
            .replace("\u20E3", "")
            .replace("{", " ")
            .replace("}", " ")
        val spaced = splitScriptBoundaries(noCtrl)
        val sb = StringBuilder(spaced.length)
        for (ch in spaced) {
            if (ch.isLetterOrDigit() || ch == ' ' || ch == '\u0640') sb.append(ch) else sb.append(' ')
        }
        val cleaned = sb.toString().replace(Regex("\\s+"), " ").trim()
        val tokens = cleaned.split(" ").filter { it.isNotBlank() && !it.all { c -> c.isDigit() } }
        val compact = if (tokens.size > 3) tokens.take(3).joinToString(" ") else cleaned
        return if (compact.length >= 2) compact else cleanSearchQuery(raw)
    }

    internal fun extractBestSearchToken(raw: String): String {
        val cleaned = cleanSearchQuery(raw)
        val filler = setOf("group", "groups", "om", "ye", "sa", "wa", "chat", "قروب", "مجموعة", "مجموعه", "جروب")
        val tokens = cleaned.split(" ").filter { tok ->
            tok.length >= 2 && tok.lowercase() !in filler && !tok.all { it.isDigit() }
        }
        val arabicTokens = tokens.filter { tok -> tok.any { it in '\u0600'..'\u06FF' } }
        val chosen = when {
            arabicTokens.isNotEmpty() -> arabicTokens.take(3)
            tokens.isNotEmpty() -> tokens.take(3)
            else -> listOf(cleaned)
        }
        return chosen.joinToString(" ").trim().ifEmpty { cleaned }
    }

    private fun findMyStatusNode(svc: AccessibilityService, rules: WaSelectorConfig.Rules): AccessibilityNodeInfo? {
        findNodeByExactOrDesc(svc, rules.myStatusLabels)?.let { return it }
        val root = safeRoot(svc) ?: return null
        val rejected = listOf("updates", "privacy", "broadcast", "بث", "خصوصية", "التحديثات", "boost", "ad ", "إعلان", "اعلان")
        val allLabels = (rules.myStatusLabels + listOf("my status", "حالتي")).map { it.lowercase() }.distinct()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        try {
            while (stack.isNotEmpty() && visited < 450) {
                val n = stack.removeLast()
                visited++
                if (isBroadcastLikeNode(n)) continue
                val t = n.text?.toString()?.trim().orEmpty()
                val d = n.contentDescription?.toString()?.trim().orEmpty()
                val candidates = listOf(t, d).filter { it.isNotEmpty() }
                for (checkStr in candidates) {
                    val low = checkStr.lowercase()
                    if (rejected.any { low.contains(it) }) continue
                    val matched = allLabels.any { l ->
                        low == l ||
                            low.startsWith("$l ") ||
                            low.startsWith("$l,") ||
                            low.startsWith("$l،") ||
                            low.startsWith("$l•") ||
                            low.startsWith("$l(") ||
                            low.startsWith("$l-") ||
                            low.startsWith("$l:")
                    }
                    if (matched) return n
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { stack.addLast(it) }
                }
            }
        } finally {
            recycleSafe(root)
        }
        return null
    }

    private fun ensureSearchExpanded(svc: AccessibilityService, rules: WaSelectorConfig.Rules): AccessibilityNodeInfo? {
        for (id in rules.searchInputIds) {
            findNodeByViewId(svc, id)?.let { return it }
        }
        findFirstEditable(svc)?.let { return it }
        for (mId in rules.searchMenuIds) {
            val searchBtn = findNodeByViewId(svc, mId)
            if (searchBtn != null) {
                clickClickableParent(searchBtn)
                waitUntil(3_000L) {
                    rules.searchInputIds.any { findNodeByViewId(svc, it) != null } || findFirstEditable(svc) != null
                }
                break
            }
        }
        for (id in rules.searchInputIds) {
            findNodeByViewId(svc, id)?.let { return it }
        }
        return findFirstEditable(svc)
    }

    private fun resetAndTypeSearchQuery(svc: AccessibilityService, rules: WaSelectorConfig.Rules, query: String): Boolean {
        val expectedNorm = TextNorm.key(query)
        for (attempt in 0..1) {
            var editNode = ensureSearchExpanded(svc, rules) ?: return false
            val currentText = editNode.text?.toString()?.trim().orEmpty()
            val hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) editNode.hintText?.toString()?.trim().orEmpty() else ""
            val hasRealText = currentText.isNotEmpty() && currentText != hintText

            if (hasRealText) {
                // Step 1: select all + clear to commit/flush Gboard composing span without collapsing SearchView
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentText.length)
                }
                editNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                val clearArgs = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
                Thread.sleep(180)

                // Step 2: verify empty; ONLY tap search_close_btn if Gboard left stale text behind
                val afterClear = ensureSearchExpanded(svc, rules)
                val remText = afterClear?.text?.toString()?.trim().orEmpty()
                if (remText.isNotEmpty() && remText != hintText) {
                    val closeBtn = rules.searchCloseBtnIds.firstNotNullOfOrNull { findNodeByViewId(svc, it) }
                        ?: findNodeByExactOrDesc(svc, listOf("Clear query", "مسح طلب البحث", "مسح البحث"))
                    if (closeBtn != null && closeBtn.isEnabled) {
                        clickClickableParent(closeBtn)
                        Thread.sleep(240)
                    }
                }
                editNode = ensureSearchExpanded(svc, rules) ?: return false
            }

            // Step 3: focus + inject query + verify against Gboard stale composing text
            editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
            }
            editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Thread.sleep(180)

            val verifyNode = ensureSearchExpanded(svc, rules)
            val actualText = verifyNode?.text?.toString()?.trim().orEmpty()
            if (expectedNorm.isEmpty() || TextNorm.key(actualText) == expectedNorm) {
                return true
            }
            // Clipboard paste fallback if Gboard ignored ACTION_SET_TEXT
            if (attempt == 1) {
                try {
                    val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    if (cm != null && verifyNode != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("jarvis_wa_q", query))
                        verifyNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        verifyNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        Thread.sleep(300)
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
                        val pastedText = ensureSearchExpanded(svc, rules)?.text?.toString()?.trim().orEmpty()
                        if (TextNorm.key(pastedText) == expectedNorm) return true
                    }
                } catch (_: Throwable) {
                }
            }
            if (attempt == 0) Thread.sleep(200)
        }
        return false
    }

    private fun scrollMentionSearchResults(svc: AccessibilityService): Boolean {
        val root = safeRoot(svc) ?: return false
        return try {
            val listNode = findFirstByViewId(root, "list")
            if (listNode != null && listNode.isScrollable) {
                return listNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) ||
                    listNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            while (stack.isNotEmpty() && visited < 120) {
                val n = stack.removeLast()
                visited++
                if (n.isScrollable) {
                    val cls = n.className?.toString().orEmpty()
                    if ((cls.contains("RecyclerView") || cls.contains("ListView")) && !isHorizontalScrollClass(cls)) {
                        return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id) ||
                            n.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { stack.addLast(it) }
                }
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            recycleSafe(root)
        }
    }

    private fun hasNoResultsText(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 120) {
            val n = stack.removeLast()
            visited++
            val t = n.text?.toString()?.lowercase().orEmpty()
            if (t.contains("no results found") || t.contains("لا توجد نتائج") || t.contains("لم يتم العثور")) {
                return true
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return false
    }

    private fun findClickableDoneIconFallback(svc: AccessibilityService): AccessibilityNodeInfo? {
        val root = safeRoot(svc) ?: return null
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        var best: AccessibilityNodeInfo? = null
        var bestScore = -1
        while (stack.isNotEmpty() && visited < 180) {
            val n = stack.removeLast()
            visited++
            val cls = n.className?.toString().orEmpty()
            val id = n.viewIdResourceName?.lowercase().orEmpty()
            if ((cls.endsWith("ImageButton") || cls.endsWith("FloatingActionButton") || id.contains("fab") || id.contains("done") || id.contains("confirm")) && n.isClickable && n.isEnabled) {
                val rect = android.graphics.Rect()
                n.getBoundsInScreen(rect)
                // WhatsApp's checkmark FAB sits in the lower-right/lower-left corner
                if (rect.height() in 60..260 && rect.width() in 60..260 && rect.bottom > 700) {
                    val score = rect.bottom
                    if (score > bestScore) {
                        bestScore = score
                        best = n
                    }
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return best
    }

    private fun isInactiveGroupRow(row: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(row)
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst()
            val t = n.text?.toString()?.lowercase().orEmpty()
            if (t.contains("no longer a member") ||
                t.contains("لم تعد عضوا") ||
                t.contains("لم تعد عضو") ||
                t.contains("you left") ||
                t.contains("غادرت")
            ) {
                return true
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return false
    }

    private fun hasLoadingSpinner(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst()
            val cls = n.className?.toString()?.lowercase().orEmpty()
            if (cls.contains("progressbar")) return true
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return false
    }

    private fun isMentionRowSelected(row: AccessibilityNodeInfo): Boolean {
        if (row.isSelected || row.isChecked) return true
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(row)
        while (stack.isNotEmpty()) {
            val n = stack.removeFirst()
            if (n.isChecked || n.isSelected) return true
            val vid = n.viewIdResourceName?.substringAfterLast("/")?.lowercase().orEmpty()
            val desc = n.contentDescription?.toString()?.lowercase().orEmpty()
            if ((vid.contains("selection_check") || vid.contains("check")) &&
                (n.isChecked || n.isSelected || desc.contains("selected") || desc.contains("محدد"))
            ) {
                return true
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.add(it) }
            }
        }
        return false
    }

    private fun readMentionSelectedCount(svc: AccessibilityService): Int {
        val root = safeRoot(svc) ?: return -1
        var chipBarCount = -1
        var subtitleCount = -1
        var removeChips = 0
        try {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.add(root)
            val digitRx = Regex("(\\d+)\\s*(contact|contacts|جهة|جهات|مجموعة|مجموعات|selected|محدد)", RegexOption.IGNORE_CASE)
            while (stack.isNotEmpty()) {
                val n = stack.removeFirst()
                val vid = n.viewIdResourceName?.substringAfterLast("/")?.lowercase().orEmpty()
                if (vid == "selected_items" || vid == "selected_list") {
                    chipBarCount = maxOf(chipBarCount, n.childCount)
                }
                val t = n.text?.toString().orEmpty()
                val d = n.contentDescription?.toString().orEmpty()
                if (subtitleCount < 0 && t.isNotBlank()) {
                    val m = digitRx.find(t)
                    if (m != null) subtitleCount = m.groupValues[1].toIntOrNull() ?: -1
                }
                val dl = d.lowercase()
                if (dl.startsWith("remove ") || dl.contains("إزالة ") || dl.contains("ازالة ")) {
                    removeChips++
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { stack.add(it) }
                }
            }
        } catch (_: Throwable) {
        } finally {
            recycleSafe(root)
        }
        if (chipBarCount >= 0) return maxOf(chipBarCount, subtitleCount, removeChips)
        if (subtitleCount >= 0 || removeChips > 0) return maxOf(subtitleCount, removeChips)
        return -1
    }

    private fun findMentionButton(svc: AccessibilityService, profile: String): AccessibilityNodeInfo? {
        return findNodeByViewId(svc, "status_mentions")
            ?: findByLearnedStep(svc, profile, "MENTION_BTN")
            ?: findNodeByExactOrDesc(svc, listOf("Add mentions", "Mention", "إشارة", "منشن", "@"))
    }

    private fun executeSingleStatusChunk(
        svc: AccessibilityService,
        db: JarvisDb,
        campaign: StatusCampaign,
        chunkId: Long,
        groups: List<String>,
        teachThisChunk: Boolean = false
    ): Pair<Boolean, String> {
        val uri = Uri.parse(campaign.mediaUri)
        val profile = campaign.accountProfile
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = campaign.mediaMime
            putExtra(Intent.EXTRA_STREAM, uri)
            if (campaign.caption.isNotBlank()) {
                putExtra(Intent.EXTRA_TEXT, campaign.caption)
            }
            setPackage(WaPackageAuthority.resolveForContext(svc, profile))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            svc.startActivity(shareIntent)
        } catch (t: Throwable) {
            return false to "فشل فتح المشاركة: ${t.message}"
        }

        // v1.4.1 Safety: one-time purge of any polluted learned MY_STATUS / SEND_TO_NEXT steps
        WaSelectorConfig.clearPollutedStatusStepsOnce(svc)

        // 1) Auto-handle itel HiOS Share sheet (0=Primary, 1=Twin) + WhatsApp Send-To ("My status") -> MediaComposerActivity
        var shareTapped = false
        var myStatusTapAttempts = 0
        var myStatusConfirmed = false
        var lastMyStatusTapMs = 0L

        if (teachThisChunk) {
            Thread.sleep(900)
            val rulesT = WaSelectorConfig.get(svc)
            val waTilesT = rulesT.waTilePrefixes.flatMap { findNodesMatchingPrefix(svc, it) }.distinctBy { WaPackageAuthority.structuralNodeKey(it) }
            if (waTilesT.size >= 2) {
                waitForUserAssistedTap(svc, profile, "SHARE_TILE", "أيقونة واتساب ($profile)")
                shareTapped = true
            }
            if (findMentionButton(svc, profile) == null) {
                waitForUserAssistedTap(svc, profile, "MY_STATUS", "حالتي (My status)")
                if (findMentionButton(svc, profile) == null) {
                    waitForUserAssistedTap(svc, profile, "SEND_TO_NEXT", "زر التالي/الإرسال")
                }
            }
        }

        var composerReady = waitUntil(18_000L) {
            // CALM BROADCAST RESCUE: never crash/abort on broadcast/ad screen — hand over calmly to manual touch!
            val matchedKw = if (isWhatsAppForeground(svc)) findMatchedBroadcastKeyword(svc) else null
            if (matchedKw != null) {
                db.logAudit("SYSTEM", "CALM_BROADCAST_RESCUE", "chunk=$chunkId", "FINANCIAL", "RESCUE", "kw=$matchedKw")
                waitForUserAssistedTap(
                    svc,
                    profile,
                    "MY_STATUS",
                    "شاشة بث/إعلان — ارجع واضغط «حالتي» بيدك وسأكمل تلقائياً",
                    timeoutSec = 25L
                )
                return@waitUntil false
            }

            if (isWhatsAppForeground(svc) && findMentionButton(svc, profile) != null) return@waitUntil true

            val rules = WaSelectorConfig.get(svc)
            // A) Check for App Twin Share disambiguation sheet (never tap Always!)
            val waTiles = rules.waTilePrefixes.flatMap { findNodesMatchingPrefix(svc, it) }.distinctBy { WaPackageAuthority.structuralNodeKey(it) }
            if (waTiles.size >= 2 && !shareTapped) {
                val learnedTile = findByLearnedStep(svc, profile, "SHARE_TILE")
                val targetTile = learnedTile ?: waTiles[if (profile == "TWIN") 1 else 0]
                if (!isForbiddenAlwaysNode(targetTile) && !isBroadcastLikeNode(targetTile) && clickClickableParent(targetTile)) {
                    shareTapped = true
                    Thread.sleep(550)
                    val justOnce = findNodeByExactOrDesc(svc, rules.justOnceLabels)
                    if (justOnce != null && justOnce.isEnabled && !isForbiddenAlwaysNode(justOnce)) {
                        clickClickableParent(justOnce)
                        Thread.sleep(600)
                    }
                }
                return@waitUntil false
            }

            // B) Check for WhatsApp "Send to..." screen -> STRICT My status row (ancestor check + no double-tap toggle!)
            if (isWhatsAppForeground(svc)) {
                val now = System.currentTimeMillis()
                val myStatus = findMyStatusNode(svc, rules)
                if (myStatus != null && !isForbiddenAlwaysNode(myStatus) && !isBroadcastLikeNode(myStatus)) {
                    val statusRow = findClickableAncestor(myStatus)
                    val alreadySelected = isMentionRowSelected(statusRow) || isMentionRowSelected(myStatus)
                    val sendVisible = (findNodeByViewId(svc, "send") ?: findNodeByViewId(svc, "fab") ?: findNodeByViewId(svc, "next_btn")) != null

                    if (alreadySelected || (myStatusTapAttempts > 0 && sendVisible)) {
                        myStatusTapAttempts = maxOf(myStatusTapAttempts, 1)
                        myStatusConfirmed = true
                    } else if (now - lastMyStatusTapMs >= 1_500L && myStatusTapAttempts < 3) {
                        var clicked = clickClickableParent(statusRow)
                        if (!clicked) {
                            clicked = tapNodeCenterByGesture(svc, statusRow)
                        }
                        if (clicked) {
                            myStatusTapAttempts++
                            lastMyStatusTapMs = now
                            Thread.sleep(750)
                            val recheck = findMyStatusNode(svc, rules)
                            val recheckRow = recheck?.let { findClickableAncestor(it) }
                            val recheckSel = (recheckRow != null && isMentionRowSelected(recheckRow)) ||
                                (recheck != null && isMentionRowSelected(recheck))
                            val recheckSend = (findNodeByViewId(svc, "send") ?: findNodeByViewId(svc, "fab") ?: findNodeByViewId(svc, "next_btn")) != null
                            if (recheckSel || recheckSend) {
                                myStatusConfirmed = true
                            }
                        }
                    }
                }

                // NEVER tap Next/Send blindly: require myStatusConfirmed && no broadcast/payment screen!
                if (myStatusConfirmed && findMentionButton(svc, profile) == null && !isForbiddenBroadcastOrPaymentScreen(svc)) {
                    val nextBtn = findNodeByViewId(svc, "send")
                        ?: findNodeByViewId(svc, "fab")
                        ?: findNodeByViewId(svc, "next_btn")
                        ?: findNodeByExactOrDesc(svc, rules.sendLabels)
                    if (nextBtn != null && nextBtn.isEnabled && !isBroadcastLikeNode(nextBtn) && !isForbiddenAlwaysNode(nextBtn)) {
                        if (!clickClickableParent(nextBtn)) {
                            tapNodeCenterByGesture(svc, nextBtn)
                        }
                        Thread.sleep(800)
                        return@waitUntil false
                    }
                }
            }
            false
        }

        // Manual Rescue if still stuck before composer (calm handoff — never kills campaign!)
        if (!composerReady && !cancelFlag.get() && isWhatsAppForeground(svc) && findMentionButton(svc, profile) != null) {
            composerReady = true
        }
        if (!composerReady && !cancelFlag.get()) {
            waitForUserAssistedTap(svc, profile, "MY_STATUS", "حالتي (My status) ثم التالي", timeoutSec = 25L)
            composerReady = waitUntil(8_000L) {
                if (isWhatsAppForeground(svc) && findMentionButton(svc, profile) != null) return@waitUntil true
                false
            }
        }

        if (!composerReady || cancelFlag.get()) {
            val step = when {
                !shareTapped && findNodesMatchingPrefix(svc, "WhatsApp Bus").size >= 2 -> "توقف عند نافذة اختيار Share"
                myStatusTapAttempts == 0 -> "توقف قبل شاشة My status (لم أجد النص الصريح)"
                else -> "توقف بعد My status ولم يفتح محرر الحالة"
            }
            return false to step
        }

        // 2) Tap @ mention button (with 10s rescue fallback)
        var mentionBtn = findMentionButton(svc, profile)
        if (mentionBtn == null) {
            if (waitForUserAssistedTap(svc, profile, "MENTION_BTN", "زر المنشن (@)", timeoutSec = 20L)) {
                mentionBtn = null // user already tapped it
            } else {
                return false to "لم يظهر زر المنشن (@)"
            }
        } else {
            clickClickableParent(mentionBtn)
        }

        // 3) Wait for StatusMentionsPickerActivity (id=menuitem_search)
        val pickerReady = waitUntil(8_000L) {
            isWhatsAppForeground(svc) && (findNodeByViewId(svc, "menuitem_search") != null || findNodeByViewId(svc, "list") != null)
        }
        if (!pickerReady || cancelFlag.get()) return false to "لم تفتح قائمة اختيار القروبات (@)"

        // 4) Select each group by exact full-name match with dynamic loading wait + skip 'No longer a member'!
        // Wait for initial mention list to finish loading if a ProgressBar is visible
        waitUntil(6_000L) {
            if (cancelFlag.get()) return@waitUntil true
            findNodeByViewId(svc, "contactpicker_row_container") != null || findNodeByViewId(svc, "menuitem_search") != null
        }

        var selectedCount = 0
        val skippedMissing = ArrayList<String>()
        val targetCount = groups.size.coerceAtMost(5)
        val groupQueue = ArrayDeque<String>(groups)
        val attemptedGroups = HashSet<String>(groups)
        var backfillsUsed = 0
        val maxBackfills = 5

        while (groupQueue.isNotEmpty() && selectedCount < targetCount) {
            val groupName = groupQueue.removeFirst()
            if (cancelFlag.get()) return false to "تم الإيقاف يدوياً"

            val rules = WaSelectorConfig.get(svc)
            val pass1Query = cleanSearchQueryPreserveTatweel(groupName)
            val pass2Token = extractBestSearchToken(groupName)
            val searchPasses = if (pass2Token != pass1Query && pass2Token.length >= 2) {
                listOf(pass1Query to 3_400L, pass2Token to 5_000L)
            } else {
                listOf(pass1Query to 6_500L)
            }

            val exactTarget = TextNorm.key(groupName)
            val cleanedTarget = TextNorm.key(cleanSearchQuery(groupName))
            var matchedAlreadySelected = false
            var tapped = false
            var searchSettled = false
            var sawInactiveMatch = false
            var maxRowsSeen = 0
            var beforeTapCount = -1

            for ((passIdx, passPair) in searchPasses.withIndex()) {
                if (cancelFlag.get() || matchedAlreadySelected || tapped || sawInactiveMatch) break
                val (queryToType, passBudgetMs) = passPair
                resetAndTypeSearchQuery(svc, rules, queryToType)

                val passStart = System.currentTimeMillis()
                val searchDeadline = passStart + passBudgetMs
                var scrollsDone = 0
                var lastScrollMs = passStart
                while (System.currentTimeMillis() < searchDeadline && !cancelFlag.get()) {
                    Thread.sleep(320)
                    val root = safeRoot(svc) ?: continue
                    var foundActiveRow: AccessibilityNodeInfo? = null
                    val rows = findAllByViewId(root, "contactpicker_row_container")
                    if (rows.size > maxRowsSeen) maxRowsSeen = rows.size
                    for (row in rows) {
                        val phoneType = findFirstByViewId(row, "contactpicker_row_phone_type")?.text?.toString()?.trim().orEmpty()
                        if (phoneType.isNotEmpty()) continue
                        val rowName = findFirstByViewId(row, "contactpicker_row_name")?.text?.toString()?.trim().orEmpty()
                        val nameMatches = rowName == groupName || TextNorm.key(rowName) == exactTarget || TextNorm.key(cleanSearchQuery(rowName)) == cleanedTarget
                        if (!nameMatches) continue
                        if (isInactiveGroupRow(row)) {
                            sawInactiveMatch = true
                            continue
                        }
                        foundActiveRow = row
                        break
                    }
                    if (foundActiveRow != null) {
                        if (isMentionRowSelected(foundActiveRow)) {
                            matchedAlreadySelected = true
                        } else {
                            beforeTapCount = readMentionSelectedCount(svc)
                            if (clickClickableParent(foundActiveRow)) {
                                tapped = true
                            }
                        }
                        searchSettled = true
                        recycleSafe(root)
                        break
                    }
                    if (sawInactiveMatch) {
                        searchSettled = true
                        recycleSafe(root)
                        break
                    }
                    val nowLoop = System.currentTimeMillis()
                    val elapsed = nowLoop - passStart
                    val loadingVisible = hasLoadingSpinner(root)
                    val noResults = hasNoResultsText(root)
                    recycleSafe(root)
                    if (!loadingVisible && rows.isEmpty() && ((noResults && elapsed >= 1_200L) || elapsed >= 2_200L)) {
                        if (passIdx == searchPasses.lastIndex) searchSettled = true
                        break
                    }
                    // Scroll through search results up to 3 times if target group is below contacts/similar groups
                    if (!loadingVisible && rows.isNotEmpty() && scrollsDone < 3 && elapsed >= 1_200L && nowLoop - lastScrollMs >= 900L) {
                        if (scrollMentionSearchResults(svc)) {
                            scrollsDone++
                            lastScrollMs = nowLoop
                        }
                    }
                }
            }

            if (matchedAlreadySelected) {
                selectedCount++
            } else if (tapped) {
                // Single tap only: NEVER blind-retry a clicked row (WhatsApp toggles selection on 2nd tap!)
                Thread.sleep(550)
                val afterCount = readMentionSelectedCount(svc)
                if (beforeTapCount >= 0 && afterCount >= 0) {
                    if (MentionSelectionVerifier.hasVerifiedDelta(beforeTapCount, afterCount)) {
                        selectedCount++
                    } else {
                        skippedMissing.add(groupName)
                        db.logAudit("SYSTEM", "MENTION_DELTA_MISS", groupName, "LOCAL", "INFO", "before=$beforeTapCount,after=$afterCount")
                    }
                } else {
                    selectedCount++
                }
            } else {
                skippedMissing.add(groupName)
                if (sawInactiveMatch) {
                    db.autoExcludeInactiveGroup(profile, groupName)
                    db.logAudit("SYSTEM", "AUTO_EXCLUDE_GROUP", groupName, "LOCAL", "INFO", "inactive_member")
                } else if (!searchSettled) {
                    db.logCrash("MentionTimeout", "لم يظهر القروب (rows=$maxRowsSeen, q1=$pass1Query, q2=$pass2Token): $groupName")
                }
                // Auto-Backfill 5/5: pull a fresh replacement from the last PENDING chunk!
                if (selectedCount < targetCount && backfillsUsed < maxBackfills && !cancelFlag.get()) {
                    val replacement = db.popReplacementGroupForBackfill(campaign.id, attemptedGroups)
                    if (replacement != null) {
                        attemptedGroups.add(replacement)
                        groupQueue.addLast(replacement)
                        backfillsUsed++
                        TouchShieldOverlay.update("تعويض تلقائي ($selectedCount/$targetCount) • جاري إضافة: ${replacement.take(18)}")
                    }
                }
            }
        }

        var finalCircles = readMentionSelectedCount(svc)
        if (finalCircles == 0 && selectedCount > 0 && !cancelFlag.get()) {
            Thread.sleep(600)
            finalCircles = readMentionSelectedCount(svc)
        }
        db.logAudit(
            "SYSTEM",
            "MENTION_PICK_RESULT",
            "chunk=$chunkId",
            "LOCAL",
            "INFO",
            "selected=$selectedCount/$targetCount, circles=$finalCircles, skipped=${skippedMissing.size}, backfilled=$backfillsUsed"
        )
        if (selectedCount == 0 || (finalCircles == 0 && selectedCount < targetCount && skippedMissing.size == groups.size) || cancelFlag.get()) {
            return false to "لم يُعثر على أي قروب نشط من الـ ${groups.size} (تم تخطي ${skippedMissing.size})"
        }

        // 5) Dismiss IME if visible before tapping Done / Confirm button in StatusMentionsPickerActivity
        val doneGate = MentionSelectionVerifier.evaluateMentionDoneGate(isImeVisible(svc), selectedCount, targetCount)
        if (doneGate == MentionSelectionVerifier.GateDecision.WAIT_DISMISS_IME) {
            try { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) } catch (_: Throwable) {}
            waitUntil(2_000L) { !isImeVisible(svc) || cancelFlag.get() }
        } else if (doneGate == MentionSelectionVerifier.GateDecision.TRIGGER_BACKFILL) {
            val missing = MentionSelectionVerifier.missingBackfillCount(selectedCount, targetCount)
            db.logAudit("SYSTEM", "MENTION_BACKFILL_NEEDED", "chunk=$chunkId", "LOCAL", "INFO", "missing=$missing")
        }
        val doneRules = WaSelectorConfig.get(svc)
        val doneBtn = findByLearnedStep(svc, profile, "MENTION_DONE")
            ?: doneRules.doneBtnIds.firstNotNullOfOrNull { findNodeByViewId(svc, it) }
            ?: findNodeByExactOrDesc(svc, doneRules.doneLabels)
            ?: findClickableDoneIconFallback(svc)
        if (doneBtn != null && !isForbiddenAlwaysNode(doneBtn)) {
            clickClickableParent(doneBtn)
        } else {
            waitForUserAssistedTap(svc, profile, "MENTION_DONE", "علامة الصح (✓)", timeoutSec = 15L)
        }

        // 6) Wait for MediaComposerActivity and tap Send (id=send) with SUBMITTING crash-safety state!
        val backInComposer = waitUntil(12_000L) {
            isWhatsAppForeground(svc) && (findNodeByViewId(svc, "send") != null || findMentionButton(svc, profile) != null)
        }
        if (!backInComposer || cancelFlag.get()) return false to "لم يرجع لمحرر الحالة بعد اختيار القروبات"

        val sendBtn = findNodeByViewId(svc, "send") ?: return false to "لم يظهر زر الإرسال النهائي"
        if (!sendBtn.isEnabled || !isWhatsAppForeground(svc)) {
            return false to "زر الإرسال غير جاهز أو تغيّرت نافذة واتساب"
        }
        // CON-03: commit SUBMITTING immediately BEFORE irreversible tap so crash recovers as UNKNOWN (never blind duplicate)
        db.logAudit("SYSTEM", "STATUS_SEND_COMMIT", "chunk=$chunkId", "EXTERNAL", "EXECUTE", "mentions=$selectedCount/${groups.size}, circles=$finalCircles")
        db.updateChunkStatus(chunkId, "SUBMITTING")
        val clickedSend = clickClickableParent(sendBtn)
        if (!clickedSend) {
            // Check 1s post-tap whether composer actually closed (prevents false-negative double-posts)
            Thread.sleep(1_000L)
            val composerClosed = !isComposerActivityOpen(svc)
            val safeState = WaPackageAuthority.resolvePostSubmitOutcome("SUBMITTING", confirmedPosted = false, composerClosedAfter1s = composerClosed)
            db.updateChunkStatus(chunkId, safeState, "لم يتأكد النقر على زر الإرسال — تحقق قبل إعادة المحاولة")
            OrganismStateBus.update { it.copy(unknownChunkCount = it.unknownChunkCount + 1) }
            return false to "حالة الإرسال غير مؤكدة (UNKNOWN) — تحقق من واتساب قبل الإعادة"
        }
        Thread.sleep(1_200)
        return true to ""
    }

    // ─── Mode 3: Direct WhatsApp Send without active notification ───
    fun sendWhatsAppDirect(
        context: Context,
        phone: String,
        message: String,
        accountProfile: String = "PRIMARY",
        expectedContactName: String = ""
    ): String {
        val svc = serviceRef ?: return "فعّل إذن الحماية (Accessibility) لإرسال واتساب بدون إشعار نشط."
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (km?.isKeyguardLocked == true || pm?.isInteractive == false) {
            return "الشاشة مقفلة أو مطفأة — لم يتم الإرسال المباشر لحماية الدقة."
        }
        val digits = PhoneContactsHelper.formatYemenWhatsAppDigits(phone)
        if (digits.length < 8) return "رقم الواتساب غير مكتمل ($phone)."
        if (currentMode != Mode.IDLE) return automationUnavailableMessage()
        val leaseToken = acquireWithSkydiveHandoff("DIRECT_SEND")?.token
            ?: return automationUnavailableMessage()

        cancelFlag.set(false)
        currentMode = Mode.DIRECT_WA_SEND
        TouchShieldOverlay.show(
            svc,
            "JARVIS • جاري إرسال رسالة واتساب... (اضغط الشريط للإيقاف)",
            stopOnOutsideTouch = false
        ) {
            stopAll("تم إيقاف الإرسال بلمس الشريط العلوي.")
        }

        worker.execute {
            try {
                val encoded = URLEncoder.encode(message, "UTF-8")
                val uri = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=$encoded")
                val preferredPkg = preferredWhatsAppOrder(accountProfile = accountProfile).first()
                val launchLatch = CountDownLatch(1)
                var launchError: Throwable? = null
                mainHandler.post {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            setPackage(preferredPkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        try {
                            svc.startActivity(intent)
                        } catch (_: ActivityNotFoundException) {
                            val fallback = Intent(Intent.ACTION_VIEW, uri).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            svc.startActivity(fallback)
                        }
                    } catch (t: Throwable) {
                        launchError = t
                    } finally {
                        launchLatch.countDown()
                    }
                }
                launchLatch.await(3_000L, TimeUnit.MILLISECONDS)
                launchError?.let { throw it }

                val sent = waitUntil(10_000L) {
                    if (!isWhatsAppForeground(svc)) return@waitUntil false
                    val btn = findNodeByViewId(svc, "send")
                    if (btn != null && btn.isEnabled && !isForbiddenAlwaysNode(btn)) {
                        if (!verifyOpenChatHeaderMatches(svc, digits, expectedContactName)) {
                            return@waitUntil false
                        }
                        clickClickableParent(btn)
                    } else false
                }
                JarvisDb.getInstance(svc).logAudit("USER", "DIRECT_WA_SEND", digits, "EXTERNAL", if (sent) "EXECUTE" else "FAILED", message.take(40))
                lastStatusMessage = if (sent) "تم إرسال رسالة واتساب بنجاح ✅" else "فتحت المحادثة لكن لم يتأكد تطابق المستلم أو زر الإرسال."
            } catch (t: Throwable) {
                JarvisDb.getInstance(svc).logCrash("DirectSend", "${t.javaClass.simpleName}: ${t.message}")
                lastStatusMessage = "فشل الإرسال المباشر: ${t.message}"
            } finally {
                try { TouchShieldOverlay.hide(svc) } finally {
                    currentMode = Mode.IDLE
                    AutomationSupervisor.release("DIRECT_SEND", leaseToken)
                }
            }
        }
        return "جاري فتح المحادثة وإرسال الرسالة..."
    }

    private fun verifyOpenChatHeaderMatches(
        svc: AccessibilityService,
        targetDigits: String,
        expectedContactName: String
    ): Boolean {
        val headerNode = findNodeByViewId(svc, "conversation_contact_name")
            ?: findNodeByViewId(svc, "toolbar_title")
            ?: return false // Fail closed: never send when recipient header cannot be verified
        val headerText = headerNode.text?.toString()?.trim().orEmpty()
        if (headerText.isBlank()) return false
        val expectedNorm = WaAutoReplyPolicy.normalizeText(expectedContactName)
        val headerNorm = WaAutoReplyPolicy.normalizeText(headerText)
        if (expectedNorm.length >= 2 && (headerNorm.contains(expectedNorm) || expectedNorm.contains(headerNorm))) {
            return true
        }
        val targetSuffix = WaAutoReplyPolicy.phoneSuffix9(targetDigits)
        val headerSuffix = WaAutoReplyPolicy.phoneSuffix9(headerText)
        if (targetSuffix.length >= 7 && headerSuffix.length >= 7) {
            return targetSuffix == headerSuffix
        }
        return expectedNorm.isBlank()
    }

    // ─── Mode 4: Guided 1-Time Scan of WhatsApp Business Labels Screen ───
    fun startScanSupplierLabel(
        context: Context,
        accountProfile: String = "PRIMARY",
        onComplete: (List<String>, String) -> Unit
    ): String {
        val svc = serviceRef ?: return "فعّل إذن الحماية (Accessibility) أولاً."
        if (currentMode != Mode.IDLE) return automationUnavailableMessage()
        val leaseToken = acquireWithSkydiveHandoff("SCAN_SUPPLIER_LABEL")?.token
            ?: return automationUnavailableMessage()
        cancelFlag.set(false)
        currentMode = Mode.SCAN_SUPPLIER_LABEL
        lastStatusMessage = "افتح شاشة التصنيف (Labels) في واتساب للأعمال..."

        TouchShieldOverlay.show(
            svc,
            "JARVIS • افتح شاشة تصنيف الموردين في واتساب للأعمال لقراءة الأسماء",
            stopOnOutsideTouch = false
        ) {
            stopAll("تم إيقاف فحص التصنيف يدوياً.")
        }

        if (launchWhatsAppForProfile(context, svc, accountProfile) == LaunchResult.FAILED) {
            val msg = "تعذر فتح واتساب لفحص التصنيف."
            try {
                stopAll(msg)
            } finally {
                currentMode = Mode.IDLE
                AutomationSupervisor.release("SCAN_SUPPLIER_LABEL", leaseToken)
            }
            mainHandler.post { onComplete(emptyList(), msg) }
            return msg
        }

        worker.execute {
            val foundNames = LinkedHashSet<String>()
            try {
                val rules = WaSelectorConfig.get(svc)
                // Give user up to 20s to navigate to the Labels screen
                val waitLimit = System.currentTimeMillis() + 20_000L
                while (!cancelFlag.get() && System.currentTimeMillis() < waitLimit) {
                    if (isWhatsAppForeground(svc)) {
                        val root = safeRoot(svc)
                        if (root != null) {
                            val nameNodes = rules.rowNameIds.flatMap { findAllByViewId(root, it) }
                            val titleNodes = findAllByViewId(root, "conversations_row_contact_name")
                            for (node in nameNodes + titleNodes) {
                                val t = node.text?.toString()?.trim().orEmpty()
                                if (t.length >= 2 && t.length <= 60) foundNames.add(t)
                            }
                            recycleSafe(root)
                            if (foundNames.isNotEmpty()) {
                                Thread.sleep(1_200L)
                                break
                            }
                        }
                    }
                    Thread.sleep(700L)
                }
                val list = foundNames.toList()
                val msg = if (list.isNotEmpty()) "تم قراءة ${list.size} اسم من الشاشة ✅" else "لم يتم العثور على أسماء واضحة — افتح شاشة التصنيف وحاول مجدداً."
                lastStatusMessage = msg
                mainHandler.post { onComplete(list, msg) }
            } catch (t: Throwable) {
                val msg = "تعذر قراءة التصنيف: ${t.message}"
                lastStatusMessage = msg
                mainHandler.post { onComplete(emptyList(), msg) }
            } finally {
                try { TouchShieldOverlay.hide(svc) } finally {
                    currentMode = Mode.IDLE
                    AutomationSupervisor.release("SCAN_SUPPLIER_LABEL", leaseToken)
                }
            }
        }
        return lastStatusMessage
    }

    // ─── Accessibility Node Helpers ───
    private fun waitUntil(timeoutMs: Long, check: () -> Boolean): Boolean {
        val start = MonotonicTtlClock.nowMs()
        while (!cancelFlag.get() && !MonotonicTtlClock.isExpired(start, timeoutMs)) {
            if (check()) return true
            Thread.sleep(450)
        }
        return false
    }

    internal fun safeRoot(svc: AccessibilityService): AccessibilityNodeInfo? =
        try { svc.rootInActiveWindow } catch (_: Throwable) { null }

    internal fun shouldIncrementStale(prevSig: String, curSig: String): Boolean =
        curSig.isNotEmpty() && curSig == prevSig

    internal fun findNodeByViewId(svc: AccessibilityService, shortId: String, expectedPkg: String = ""): AccessibilityNodeInfo? {
        val root = resolveExternalRoot(svc, expectedPkg) ?: safeRoot(svc) ?: return null
        return findFirstByViewId(root, shortId)
    }

    private fun findFirstByViewId(root: AccessibilityNodeInfo, shortId: String): AccessibilityNodeInfo? {
        val target = ":id/$shortId"
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            val id = n.viewIdResourceName
            if (id != null && id.endsWith(target)) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return null
    }

    private fun findAllByViewId(root: AccessibilityNodeInfo, shortId: String): List<AccessibilityNodeInfo> {
        val target = ":id/$shortId"
        val out = ArrayList<AccessibilityNodeInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            val id = n.viewIdResourceName
            if (id != null && id.endsWith(target)) out.add(n)
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return out
    }

    internal fun findFirstEditable(svc: AccessibilityService, expectedPkg: String = ""): AccessibilityNodeInfo? {
        val root = resolveExternalRoot(svc, expectedPkg) ?: safeRoot(svc) ?: return null
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            if (n.isEditable) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return null
    }

    internal fun findNodeByExactOrDesc(svc: AccessibilityService, labels: List<String>, expectedPkg: String = ""): AccessibilityNodeInfo? {
        val root = resolveExternalRoot(svc, expectedPkg) ?: safeRoot(svc) ?: return null
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            val txt = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (labels.any { it.equals(txt, ignoreCase = true) || it.equals(desc, ignoreCase = true) }) {
                return n
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 10) {
            if (cur.isClickable) return cur
            cur = cur.parent
            hops++
        }
        return node
    }

    internal fun dispatchTapGestureSynced(
        svc: AccessibilityService,
        cx: Float,
        cy: Float,
        durationMs: Long = 70L
    ): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper() || cancelFlag.get() ||
            !cx.isFinite() || !cy.isFinite() || cx < 0f || cy < 0f || durationMs !in 1L..500L) return false
        if (cx >= ScreenMetricsCompat.realWidth(svc) || cy >= ScreenMetricsCompat.realHeight(svc)) return false
        return dispatchPath(svc, Path().apply { moveTo(cx, cy) }, durationMs, runGeneration.current())
    }

    private fun dispatchPath(svc: AccessibilityService, path: Path, durationMs: Long, generation: Long): Boolean {
        if (cancelFlag.get() || generation != runGeneration.current()) return false
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        TouchShieldOverlay.suppressOutsideTouchBriefly(1_200L)
        TouchShieldOverlay.setTemporarilyPassThrough(true)
        AiCursorOverlay.setTemporarilyHidden(true)
        return try {
            Thread.sleep(35L)
            if (cancelFlag.get() || generation != runGeneration.current()) return false
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val latch = java.util.concurrent.CountDownLatch(1)
            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            val accepted = svc.dispatchGesture(
                gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed.set(true)
                        latch.countDown()
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        latch.countDown()
                    }
                },
                null
            )
            if (!accepted) return false
            latch.await(durationMs + 600L, java.util.concurrent.TimeUnit.MILLISECONDS) &&
                completed.get() && !cancelFlag.get() && generation == runGeneration.current()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Throwable) {
            false
        } finally {
            AiCursorOverlay.setTemporarilyHidden(false)
            TouchShieldOverlay.setTemporarilyPassThrough(false)
        }
    }

    internal fun tapNodeCenterByGesture(
        svc: AccessibilityService,
        node: AccessibilityNodeInfo,
        labelOverride: String? = null,
        fast: Boolean = AiCursorOverlay.batchFastMode,
        skipCursorGlide: Boolean = false
    ): Boolean {
        return try {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return false
            val cx = rect.exactCenterX()
            val cy = rect.exactCenterY()
            if (!skipCursorGlide) {
                val lbl = labelOverride ?: (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
                AiCursorOverlay.moveToAndTap(cx, cy, lbl, fast = fast, awaitGlide = !cancelFlag.get())
                if (cancelFlag.get()) return false
            }
            dispatchTapGestureSynced(svc, cx, cy, 70L)
        } catch (_: Throwable) {
            false
        }
    }

    internal fun clickClickableParent(
        node: AccessibilityNodeInfo,
        labelOverride: String? = null,
        fast: Boolean = AiCursorOverlay.batchFastMode,
        svc: AccessibilityService? = serviceRef
    ): Boolean {
        var target: AccessibilityNodeInfo = node
        var foundClickable = false
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 10) {
            if (cur.isClickable) {
                target = cur
                foundClickable = true
                break
            }
            cur = cur.parent
            hops++
        }
        val rect = Rect()
        var glided = false
        try {
            target.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) {
                node.getBoundsInScreen(rect)
            }
            if (rect.width() > 0 && rect.height() > 0) {
                val lbl = labelOverride ?: (node.text?.toString() ?: node.contentDescription?.toString()
                    ?: target.text?.toString() ?: target.contentDescription?.toString()).orEmpty().trim()
                AiCursorOverlay.moveToAndTap(rect.exactCenterX(), rect.exactCenterY(), lbl, fast = fast, awaitGlide = !cancelFlag.get())
                glided = true
                if (cancelFlag.get()) return false
            }
        } catch (_: Throwable) {
        }
        if(cancelFlag.get() || !target.isEnabled || !target.isVisibleToUser)return false
        val pkg=target.packageName?.toString().orEmpty()
        val classes=mutableListOf<String>()
        var ancestor:AccessibilityNodeInfo?=target
        repeat(10){val n=ancestor?:return@repeat;classes+=n.className?.toString().orEmpty();ancestor=n.parent}
        if(svc!=null && rect.width()>0 && rect.height()>0 && HybridTapPolicy.preferGesture(pkg,classes)){
            val latest=Rect()
            if(!target.refresh())return false
            target.getBoundsInScreen(latest)
            if(latest!=rect)return false
            return dispatchTapGestureSynced(svc,rect.exactCenterX(),rect.exactCenterY(),75L)
        }
        // Acceptance is not an outcome check. Avoid a second tap after an accepted semantic action.
        if (foundClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        if (svc != null && rect.width() > 0 && rect.height() > 0) {
            return dispatchTapGestureSynced(svc, rect.exactCenterX(), rect.exactCenterY(), 75L)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    internal data class ScreenSignature(
        val pkg: String,
        val textHash: Int,
        val nodeCount: Int,
        val editablePresent: Boolean
    ) {
        fun changedFrom(before: ScreenSignature): Boolean =
            pkg.isNotBlank() && before.pkg.isNotBlank() && (pkg != before.pkg ||
                editablePresent != before.editablePresent ||
                textHash != before.textHash ||
                kotlin.math.abs(nodeCount - before.nodeCount) >= 3)
    }

    internal enum class TapStrategy { SEMANTIC_CLICK, GESTURE_BOUNDS, GESTURE_BOUNDS_PCT, FAIL }

    internal fun nextTapStrategy(
        semanticClickAccepted: Boolean,
        uiChangedAfterSemantic: Boolean,
        hasValidBounds: Boolean,
        hasBoundsPct: Boolean
    ): TapStrategy = when {
        semanticClickAccepted && uiChangedAfterSemantic -> TapStrategy.SEMANTIC_CLICK
        hasValidBounds -> TapStrategy.GESTURE_BOUNDS
        hasBoundsPct -> TapStrategy.GESTURE_BOUNDS_PCT
        else -> TapStrategy.FAIL
    }

    internal fun boundsPctToScreenPoint(boundsPct: List<Int>, screenW: Int, screenH: Int): Pair<Float, Float>? {
        return V3InteractionGeometry.center(boundsPct, screenW, screenH)
    }

    private fun captureScreenSignature(svc: AccessibilityService): ScreenSignature {
        val root = resolveExternalRoot(svc) ?: safeRoot(svc) ?: return ScreenSignature("", 0, 0, false)
        return try {
            val pkg = root.packageName?.toString().orEmpty()
            var hash = 17
            var count = 0
            var hasEdit = false
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.addLast(root)
            while (q.isNotEmpty() && count < 180) {
                val n = q.removeFirst()
                count++
                try {
                    if (n.isVisibleToUser) {
                        if (n.isEditable) hasEdit = true
                        hash = 31 * hash + (n.text?.toString()?.hashCode() ?: 0)
                        hash = 31 * hash + (n.contentDescription?.toString()?.hashCode() ?: 0)
                        hash = 31 * hash + n.isSelected.hashCode()
                        if (n.isCheckable) hash = 31 * hash + n.isChecked.hashCode()
                    }
                    val budget = 180 - count - q.size
                    for (i in 0 until minOf(n.childCount, budget)) n.getChild(i)?.let { q.addLast(it) }
                } finally {
                    if (n !== root) recycleSafe(n)
                }
            }
            ScreenSignature(pkg, hash, count, hasEdit)
        } catch (_: Throwable) {
            ScreenSignature("", 0, 0, false)
        } finally {
            recycleSafe(root)
        }
    }

    private fun parseJsonStringList(raw: String): List<String> {
        val out = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    internal fun recycleSafe(node: AccessibilityNodeInfo?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        try {
            @Suppress("DEPRECATION")
            node?.recycle()
        } catch (_: Throwable) {
        }
    }

    private fun findNodesMatchingPrefix(svc: AccessibilityService, prefix: String): List<AccessibilityNodeInfo> {
        val root = safeRoot(svc) ?: return emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val t = n.text?.toString()?.trim().orEmpty()
            val d = n.contentDescription?.toString()?.trim().orEmpty()
            if (t.startsWith(prefix, ignoreCase = true) || d.startsWith(prefix, ignoreCase = true)) {
                out.add(n)
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return out
    }


    fun captureVisibleScreenText(maxChars: Int = 1800): String {
        if (VaultPrivacyGuard.isVaultScreenActive) return ""
        val svc = serviceRef ?: return getFreshExternalSnapshot(maxChars)
        var targetRoot: AccessibilityNodeInfo? = null
        try {
            val wins = try { svc.windows } catch (_: Throwable) { null }
            if (wins != null) {
                val appWindows = wins
                    .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .sortedByDescending { it.layer }
                for (w in appWindows) {
                    val r = try { w.root } catch (_: Throwable) { null } ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    if (isExternalPackage(svc.packageName, pkg)) {
                        targetRoot = r
                        break
                    } else {
                        recycleSafe(r)
                    }
                }
            }
            if (targetRoot == null) {
                val active = safeRoot(svc)
                if (active != null && isExternalPackage(svc.packageName, active.packageName?.toString())) {
                    targetRoot = active
                } else {
                    recycleSafe(active)
                }
            }
            val root = targetRoot
            if (root != null) {
                val live = extractTextFromNodeTree(root, maxChars)
                if (live.isNotBlank()) {
                    val pkg = root.packageName?.toString().orEmpty()
                    if (isExternalPackage(svc.packageName, pkg)) {
                        lastExternalScreenText = live
                        lastExternalPackage = pkg
                        lastExternalCaptureMs = System.currentTimeMillis()
                    }
                    return live
                }
            }
        } catch (_: Throwable) {
        } finally {
            recycleSafe(targetRoot)
        }
        return getFreshExternalSnapshot(maxChars)
    }

    // ─── v1.4.0 Skydive Co-Pilot Primitives ───
    data class ForegroundContext(
        val packageName: String,
        val hasEditableField: Boolean,
        val hasSearchIcon: Boolean,
        val hasLoadingSpinner: Boolean
    )

    fun getForegroundContext(context: Context): ForegroundContext {
        val svc = serviceRef ?: return ForegroundContext("", false, false, false)
        var pkg = ""
        var hasEdit = false
        var hasSearch = false
        var hasSpinner = false
        val root = safeRoot(svc)
        if (root != null) {
            try {
                pkg = root.packageName?.toString().orEmpty()
                val stack = ArrayDeque<AccessibilityNodeInfo>()
                stack.addLast(root)
                var visited = 0
                while (stack.isNotEmpty() && visited < 220) {
                    val n = stack.removeLast()
                    visited++
                    if (n.isEditable) hasEdit = true
                    val cls = n.className?.toString()?.lowercase().orEmpty()
                    if (cls.contains("progressbar")) hasSpinner = true
                    val vid = n.viewIdResourceName?.lowercase().orEmpty()
                    val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
                    if (vid.contains("search") || vid.contains("url_bar") || t.contains("search") || t.contains("بحث")) {
                        hasSearch = true
                    }
                    for (i in 0 until n.childCount) {
                        n.getChild(i)?.let { stack.addLast(it) }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                recycleSafe(root)
            }
        }
        return ForegroundContext(pkg, hasEdit, hasSearch, hasSpinner)
    }

    fun waitForScreenSettle(timeoutMs: Long = 5_000L) {
        val svc = serviceRef ?: return
        val end = System.currentTimeMillis() + timeoutMs
        while (!cancelFlag.get() && System.currentTimeMillis() < end) {
            val root = safeRoot(svc)
            val loading = if (root != null) {
                val res = hasLoadingSpinner(root)
                recycleSafe(root)
                res
            } else false
            if (!loading) break
            Thread.sleep(350)
        }
    }

    /**
     * 3-Tier Smart Search:
     * 1) Find editable field OR tap search icon/bar and wait 450ms
     * 2) Inject text via ACTION_SET_TEXT (fallback: temporary clipboard ACTION_PASTE for WebView/Flutter)
     * 3) Submit via ACTION_IME_ENTER (API 30+) or visible Search/Go button
     */
    /**
     * Replays a sequence of AppSkillStore.SkillStep actions inside an external app,
     * with live AiCursorOverlay guidance, single-pass {{placeholder}} resolution,
     * and PolicyGate protection.
     */
    fun replaySkillSteps(
        context: Context,
        expectedPkg: String,
        steps: List<AppSkillStore.SkillStep>,
        params: Map<String, String> = emptyMap(),
        allowConfirmedGate: Boolean = false,
        autoSubmit: Boolean = true
    ): Pair<Boolean, String> {
        val svc = serviceRef ?: return false to "خدمة الحماية (Accessibility) غير مفعّلة."
        if (steps.isEmpty()) return false to "المهارة لا تحتوي على خطوات."
        if (cancelFlag.get()) return false to "تم إيقاف التنفيذ."
        if (!waitForExternalForeground(svc, 5_000L, expectedPkg)) {
            return false to "التطبيق المستهدف غير مفتوح في الواجهة."
        }
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)
        for ((idx, step) in steps.withIndex()) {
            if (cancelFlag.get()) return false to "تم إيقاف التنفيذ."
            when (step.action) {
                AppSkillStore.StepAction.WAIT -> {
                    Thread.sleep(step.waitMs.coerceIn(150L, 10_000L))
                }
                AppSkillStore.StepAction.SCROLL_DOWN -> {
                    if (!scrollCurrentScreen(ScrollDirection.DOWN, expectedPkg = expectedPkg)) return false to "تعذر التمرير في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.SCROLL_UP -> {
                    if (!scrollCurrentScreen(ScrollDirection.UP, expectedPkg = expectedPkg)) return false to "تعذر التمرير في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.SWIPE_LEFT -> {
                    if (!scrollCurrentScreen(ScrollDirection.LEFT, expectedPkg = expectedPkg)) return false to "تعذر التمرير في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.SWIPE_RIGHT -> {
                    if (!scrollCurrentScreen(ScrollDirection.RIGHT, expectedPkg = expectedPkg)) return false to "تعذر التمرير في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.SUBMIT_IME -> {
                    val edit = findEditableInExternalWindow(svc, expectedPkg)
                    val sent = if (edit != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    } else false
                    if (!sent) tapImeSearchKeyOrFallback(svc, screenW, screenH)
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.TAP_SLOT -> {
                    val target = findSkillTargetNode(svc, step, expectedPkg)
                    if (target != null) {
                        clickClickableParent(target, labelOverride = step.hintAr.ifBlank { step.slotKey }, fast = false, svc = svc)
                    } else {
                        val pt = boundsPctToScreenPoint(step.boundsPct, screenW, screenH)
                            ?: return false to "لم أجد العنصر للخانة «${step.slotKey}» على الشاشة."
                        dispatchTapGestureSynced(svc, pt.first, pt.second, 75L)
                    }
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.CONFIRM_GATE -> {
                    if (!allowConfirmedGate) {
                        return false to "⚠️ توقف أمان (CONFIRM_GATE): الخطوة ${idx + 1} تتطلب موافقتك اليدوية قبل التنفيذ."
                    }
                    val target = findSkillTargetNode(svc, step, expectedPkg)
                        ?: return false to "لم أجد العنصر في الخطوة ${idx + 1} (${step.hintAr.ifBlank { step.viewId }})"
                    val label = step.hintAr.ifBlank { step.text }.ifBlank { step.contentDesc }.take(18)
                    val clicked = clickClickableParent(target, labelOverride = label, fast = false, svc = svc)
                    recycleSafe(target)
                    if (!clicked) return false to "تعذر الضغط في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.CLICK -> {
                    val target = findSkillTargetNode(svc, step, expectedPkg)
                        ?: return false to "لم أجد العنصر في الخطوة ${idx + 1} (${step.hintAr.ifBlank { step.viewId }})"
                    val label = step.hintAr.ifBlank { step.text }.ifBlank { step.contentDesc }.take(18)
                    val clicked = clickClickableParent(target, labelOverride = label, fast = false, svc = svc)
                    recycleSafe(target)
                    if (!clicked) return false to "تعذر الضغط في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(300L, 4_000L))
                }
                AppSkillStore.StepAction.INPUT_TEXT -> {
                    val resolved = AppSkillStore.resolveTemplate(step.inputTemplate, params)
                        ?: return false to "قيمة الإدخال ناقصة للخطوة ${idx + 1}."
                    val field = findSkillTargetNode(svc, step, expectedPkg)
                        ?: findEditableInExternalWindow(svc, expectedPkg)
                        ?: findFirstEditable(svc, expectedPkg)
                        ?: return false to "لم أجد خانة الكتابة في الخطوة ${idx + 1}."
                    try {
                        val rect = Rect()
                        field.getBoundsInScreen(rect)
                        if (rect.width() > 0 && rect.height() > 0) {
                            AiCursorOverlay.moveToAndType(rect.exactCenterX(), rect.exactCenterY(), label = "كتابة", fast = false)
                        }
                    } catch (_: Throwable) {
                    }
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Thread.sleep(200L)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, resolved)
                    }
                    val typed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    if (typed && autoSubmit) {
                        Thread.sleep(260L)
                        val entered = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        } else false
                        if (!entered) {
                            tapImeSearchKeyOrFallback(svc, screenW, screenH)
                        }
                    }
                    recycleSafe(field)
                    if (!typed) return false to "تعذرت الكتابة في الخطوة ${idx + 1}."
                    Thread.sleep(step.waitMs.coerceIn(350L, 4_000L))
                }
            }
        }
        return true to "تم تنفيذ المهارة (${steps.size} خطوات) بنجاح ✅"
    }

    private fun findSkillTargetNode(svc: AccessibilityService, step: AppSkillStore.SkillStep, expectedPkg: String = ""): AccessibilityNodeInfo? {
        if (step.viewId.isNotBlank()) {
            findNodeByViewId(svc, step.viewId, expectedPkg)?.let { return it }
        }
        val labels = listOf(step.text, step.contentDesc).filter { it.isNotBlank() }
        if (labels.isNotEmpty()) {
            findNodeByExactOrDesc(svc, labels, expectedPkg)?.let { return it }
        }
        return null
    }

    fun smartSearchAndSubmit(
        context: Context,
        query: String,
        expectedPkg: String = "",
        foregroundTimeoutMs: Long = 3_500L
    ): Pair<Boolean, String> {
        val svc = serviceRef ?: return false to "خدمة الحماية (Accessibility) غير مفعّلة."
        val clean = query.trim()
        if (clean.isEmpty()) return false to "نص البحث فارغ."

        if (!waitForExternalForeground(svc, foregroundTimeoutMs, expectedPkg)) {
            return false to "النافذة الحالية تابعة لجارفيس — افتح التطبيق المطلوب أولاً ثم أعد أمر البحث."
        }

        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)

        // v2.7.0 Layer 2: Auto-dismiss blocking splash/promo popup before search
        PopupDismisser.dismissBlockingPopupIfPresent(svc, expectedPkg) { x, y ->
            dispatchTapGestureSynced(svc, x, y, 70L)
        }
        AppPageMapEngine.scanCurrentScreenAndRecord(context, svc)

        // 2-Stage Search Discovery (Instagram / X / Play Store / TikTok / YouTube / Alibaba / Temu / Shein)
        var edit = findEditableInExternalWindow(svc, expectedPkg)
        val tappedSigs = HashSet<String>()
        var triedBackDismiss = false
        var hop = 0
        while (edit == null && hop < 2 && !cancelFlag.get()) {
            val triggerPair = findBestSearchTriggerWithSig(svc, screenW, screenH, expectedPkg, tappedSigs)
            if (triggerPair == null) {
                if (!triedBackDismiss && hop == 0) {
                    triedBackDismiss = true
                    svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    Thread.sleep(550)
                    continue
                }
                break
            }
            val (sig, searchBtn) = triggerPair
            tappedSigs.add(sig)
            if (!clickClickableParent(searchBtn, labelOverride = "بحث", fast = false)) {
                tapNodeCenterByGesture(svc, searchBtn, labelOverride = "بحث", fast = false)
            }
            val pollStart = System.currentTimeMillis()
            val pollBudget = if (hop == 0) 2_200L else 2_000L
            while (System.currentTimeMillis() - pollStart < pollBudget && !cancelFlag.get()) {
                Thread.sleep(180)
                edit = findEditableInExternalWindow(svc, expectedPkg)
                if (edit != null) break
                if (System.currentTimeMillis() - pollStart >= 650L) {
                    val nextPair = findBestSearchTriggerWithSig(svc, screenW, screenH, expectedPkg, tappedSigs)
                    if (nextPair != null && nextPair.first != sig) break
                }
            }
            hop++
        }

        if (edit == null) {
            // v2.7.0 Layer 3: Vision Grounding fallback for hybrid Weex/Flutter search bars
            val (visionOk, _) = VisualScreenLocator.locateAndTap(
                context = context,
                svc = svc,
                targetLabel = "Search bar or search icon",
                activePkg = expectedPkg,
                screenW = screenW,
                screenH = screenH,
                dispatchTap = { cx, cy -> dispatchTapGestureSynced(svc, cx, cy, 70L) }
            )
            if (visionOk) {
                Thread.sleep(650)
                edit = findEditableInExternalWindow(svc, expectedPkg)
            }
        }
        if (edit == null) {
            return false to "لم أجد خانة بحث ظاهرة (قد توجد نافذة إعلان أو قائمة تغطي الشاشة)."
        }

        // Visual AI Cursor glides to EditText before typing
        try {
            val rect = Rect()
            edit.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                AiCursorOverlay.moveToAndType(rect.exactCenterX(), rect.exactCenterY(), label = null, fast = false, awaitGlide = !cancelFlag.get())
            }
        } catch (_: Throwable) {
        }
        if (cancelFlag.get()) return false to "تم الإيقاف."

        // Stage 2b: Focus + Click + ACTION_SET_TEXT + read-back verification + Clipboard ACTION_PASTE fallback
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(150)
        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clean)
        }
        var typed = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
        Thread.sleep(180)
        val expectedNorm = TextNorm.key(clean)
        val readBack = findEditableInExternalWindow(svc, expectedPkg)?.text?.toString()?.trim().orEmpty()
        if (!typed || (expectedNorm.isNotEmpty() && TextNorm.key(readBack) != expectedNorm)) {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                if (cm != null) {
                    val savedClip = try { cm.primaryClip } catch (_: Throwable) { null }
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("jarvis_search", clean))
                    val liveEdit = findEditableInExternalWindow(svc, expectedPkg) ?: edit
                    liveEdit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    liveEdit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    Thread.sleep(120)
                    val existingLen = liveEdit.text?.length ?: 0
                    if (existingLen > 0) {
                        val selArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                        }
                        liveEdit.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    }
                    typed = liveEdit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    Thread.sleep(450)
                    try {
                        if (savedClip != null) cm.setPrimaryClip(savedClip)
                        else cm.setPrimaryClip(android.content.ClipData.newPlainText("", ""))
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (!typed) {
            return false to "وجدت خانة البحث لكن التطبيق رفض إدخال النص برمجياً."
        }

        Thread.sleep(280)
        // Stage 2c: 3-Tier Submit (ACTION_IME_ENTER -> In-App Go Button -> IME Window Search Key / Safe Gesture)
        var submitted = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val liveEdit = findEditableInExternalWindow(svc, expectedPkg) ?: edit
            submitted = liveEdit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            if (submitted) Thread.sleep(420)
        }
        if (!submitted || resolveImeRoot(svc) != null) {
            val goBtn = findNodeByViewId(svc, "search_go_btn", expectedPkg)
                ?: findNodeByExactOrDesc(svc, listOf("Search", "Go", "بحث", "انتقال"), expectedPkg)
            if (goBtn != null && !SkydiveEngine.isDangerousLabel(goBtn.text?.toString().orEmpty())) {
                submitted = clickClickableParent(goBtn, labelOverride = "بحث", fast = false, svc = svc)
                if (submitted) Thread.sleep(420)
            }
        }
        if (!submitted || resolveImeRoot(svc) != null) {
            if (tapImeSearchKeyOrFallback(svc, screenW, screenH)) {
                submitted = true
            }
        }
        return if (submitted) {
            true to "تم البحث عن «$clean»."
        } else {
            true to "كتبت «$clean» في خانة البحث — اضغط زر البحث بلوحة المفاتيح إن لم يبدأ تلقائياً."
        }
    }

    enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

    internal data class ScrollableCandidate(
        val className: String,
        val viewId: String,
        val width: Int,
        val height: Int,
        val isVisible: Boolean,
        val supportsScrollDown: Boolean,
        val supportsScrollUp: Boolean,
        val supportsScrollForward: Boolean,
        val supportsScrollBackward: Boolean,
        val supportsScrollLeft: Boolean,
        val supportsScrollRight: Boolean
    )

    internal fun isHorizontalScrollClass(className: String): Boolean {
        val c = className.lowercase()
        return c.contains("viewpager") || c.contains("horizontalscrollview") || c.contains("tablayout")
    }

    internal fun scoreVerticalScrollCandidate(
        c: ScrollableCandidate,
        screenW: Int,
        screenH: Int,
        direction: ScrollDirection
    ): Int {
        if (!c.isVisible || c.width <= 0 || c.height <= 0) return -1
        if (isHorizontalScrollClass(c.className)) return -1
        if (screenH > 0 && c.height < (screenH * 0.30f)) return -1
        if ((c.supportsScrollLeft || c.supportsScrollRight) && !c.supportsScrollDown && !c.supportsScrollUp) return -1

        var score = 0
        val wantsDown = direction == ScrollDirection.DOWN
        if (wantsDown && c.supportsScrollDown) score += 80
        if (!wantsDown && c.supportsScrollUp) score += 80
        if (wantsDown && c.supportsScrollForward) score += 20
        if (!wantsDown && c.supportsScrollBackward) score += 20

        val cls = c.className.lowercase()
        if (cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview") || cls.contains("webview")) {
            score += 30
        }
        val shortId = c.viewId.substringAfterLast('/').lowercase()
        if (shortId == "list" || shortId.contains("recycler") || shortId.contains("feed") || shortId.contains("scroll")) {
            score += 25
        }
        if (screenH > 0) {
            score += ((c.height.toFloat() / screenH.toFloat()).coerceIn(0f, 1f) * 20f).toInt()
        }
        return if (score > 0) score else -1
    }

    /** Explicit user request. Selects only a unique string in the active focused editable field. */
    fun selectionGeneration():Long=runGeneration.current()
    fun selectExactFocusedText(expectedPkg:String, needle:String, requestedGeneration:Long): Pair<Boolean,String> {
        val svc=serviceRef?:return false to "Accessibility unavailable"
        if(expectedPkg.isBlank() || Looper.myLooper()==Looper.getMainLooper() || requestedGeneration!=runGeneration.current())return false to "Target required or cancelled"
        val root=safeRoot(svc)?:return false to "No active window"
        try {
            if(root.packageName?.toString()!=expectedPkg || expectedPkg==svc.packageName)return false to "Target window changed"
            val focused=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?:return false to "No focused field"
            try {
                if(!focused.isEditable || focused.isPassword || !focused.isEnabled || !focused.isVisibleToUser ||
                    focused.windowId!=root.windowId)return false to "Field unavailable or protected"
                val generation=requestedGeneration
                val content=focused.text?.toString().orEmpty()
                val range=SelectionPolicy.range(content,needle)?:return false to "Unique exact text not found"
                if(!focused.refresh() || !focused.isFocused || !focused.isEditable || focused.isPassword || focused.text?.toString()!=content || generation!=runGeneration.current() || cancelFlag.get())return false to "Field changed"
                val latest=safeRoot(svc)?:return false to "Active window lost"
                try { if(latest.windowId!=root.windowId || latest.packageName?.toString()!=expectedPkg)return false to "Target changed" }
                finally{recycleSafe(latest)}
                val args=android.os.Bundle().apply{
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,range.first)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,range.second)
                }
                if(generation!=runGeneration.current() || cancelFlag.get() || !focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION,args))return false to "Selection rejected"
                Thread.sleep(100L)
                val verified = generation == runGeneration.current() && !cancelFlag.get() &&
                    focused.refresh() && focused.isFocused && !focused.isPassword &&
                    focused.text?.toString() == content && focused.textSelectionStart==range.first && focused.textSelectionEnd==range.second
                val active = safeRoot(svc)
                val sameWindow = active?.windowId == root.windowId && active.packageName?.toString() == expectedPkg
                if (active !== root) recycleSafe(active)
                if (!sameWindow) return false to "Target changed"
                return verified to if(verified)"Selected / تم التحديد" else "Selection unconfirmed / لم يتأكد التحديد"
            } finally{recycleSafe(focused)}
        }catch(_:InterruptedException){Thread.currentThread().interrupt();return false to "Interrupted"}
        catch(_:Throwable){return false to "Selection failed"}
        finally{recycleSafe(root)}
    }

    fun scrollCurrentScreen(forward: Boolean, expectedPkg: String = ""): Boolean =
        scrollCurrentScreen(if (forward) ScrollDirection.DOWN else ScrollDirection.UP, expectedPkg)

    fun scrollCurrentScreen(direction: ScrollDirection, expectedPkg: String = ""): Boolean {
        val svc = serviceRef ?: return false
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)

        val generation = runGeneration.current()
        val root = resolveExternalRoot(svc, expectedPkg) ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        val windowId = root.windowId
        val originalBounds = Rect().also { root.getBoundsInScreen(it) }
        fun sameWindow(): Boolean {
            if (cancelFlag.get() || generation != runGeneration.current()) return false
            val latest = resolveExternalRoot(svc, pkg) ?: return false
            return try {
                val latestBounds = Rect().also { latest.getBoundsInScreen(it) }
                latest.windowId == windowId && latest.packageName?.toString() == pkg && latestBounds == originalBounds
            }
            finally { if (latest !== root) recycleSafe(latest) }
        }
        fun swipe(area: Rect, horizontal: Boolean): Boolean {
            if (!sameWindow()) return false
            val points = WorkspacePolicy.swipe(area.left,area.top,area.right,area.bottom,horizontal,
                direction == ScrollDirection.UP || direction == ScrollDirection.RIGHT) ?: return false
            AiCursorOverlay.animateScroll(area.exactCenterX(), area.exactCenterY(), direction, fast = false, awaitDrag = false)
            if (!sameWindow()) return false
            return dispatchPath(svc, Path().apply {
                moveTo(points[0], points[1])
                lineTo(points[2], points[3])
            }, 280L, generation)
        }
        val directionalAction = if (direction == ScrollDirection.DOWN) {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
        } else {
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
        }
        val fallbackAction = if (direction == ScrollDirection.DOWN) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return try {
            if (pkg.isBlank() || cancelFlag.get() || (expectedPkg.isNotBlank() && root.packageName?.toString() != expectedPkg)) return false
            val bounds = Rect().also { root.getBoundsInScreen(it) }
            if (!bounds.intersect(0,0,screenW,screenH)) return false
            if (direction == ScrollDirection.LEFT || direction == ScrollDirection.RIGHT) return swipe(bounds,true)
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.addLast(root)
            var visited = 0
            var bestNode: AccessibilityNodeInfo? = null
            var bestScore = -1
            var bestRect = Rect()
            var web = HybridTapPolicy.preferGesture(pkg, emptyList())
            while (queue.isNotEmpty() && visited < 300) {
                val n = queue.removeFirst()
                visited++
                if (n.isVisibleToUser && HybridTapPolicy.preferGesture(pkg, listOf(n.className?.toString().orEmpty()))) web = true
                if (n.isScrollable && n.isVisibleToUser) {
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    if (rect.intersect(bounds)) {
                        val actionIds = n.actionList?.map { it.id }?.toSet().orEmpty()
                        val cand = ScrollableCandidate(
                            className = n.className?.toString().orEmpty(),
                            viewId = n.viewIdResourceName.orEmpty(),
                            width = rect.width(),
                            height = rect.height(),
                            isVisible = n.isVisibleToUser,
                            supportsScrollDown = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id in actionIds,
                            supportsScrollUp = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id in actionIds,
                            supportsScrollForward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actionIds,
                            supportsScrollBackward = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actionIds,
                            supportsScrollLeft = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id in actionIds,
                            supportsScrollRight = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id in actionIds
                        )
                        val s = scoreVerticalScrollCandidate(cand, bounds.width(), bounds.height(), direction)
                        if (s > bestScore) {
                            if (bestNode !== root && bestNode !== n) recycleSafe(bestNode)
                            bestScore = s
                            bestNode = n
                            bestRect = rect
                        }
                    }
                }
                for (i in 0 until minOf(n.childCount, 300 - visited - queue.size)) {
                    n.getChild(i)?.let { queue.addLast(it) }
                }
                if (n !== root && n !== bestNode) recycleSafe(n)
            }
            queue.forEach { if (it !== root && it !== bestNode) recycleSafe(it) }
            try {
                if (!sameWindow()) return false
                if (bestNode != null && bestRect.intersect(bounds)) {
                    if (!bestNode.refresh() || !bestNode.isVisibleToUser) return false
                    val latest = Rect().also { bestNode.getBoundsInScreen(it) }
                    if (!latest.intersect(bounds) || latest != bestRect) return false
                    if (web) return swipe(bestRect, false)
                    val cx = if (bestRect.width() > 0) bestRect.exactCenterX() else screenW / 2f
                    val cy = if (bestRect.height() > 0) bestRect.exactCenterY() else screenH / 2f
                    AiCursorOverlay.animateScroll(cx, cy, direction, fast = false, awaitDrag = false)
                    if (!sameWindow()) return false
                    if (bestNode.performAction(directionalAction) || bestNode.performAction(fallbackAction)) {
                        return true
                    }
                    return swipe(bestRect,false)
                }
                swipe(bounds,false)
            } finally { if (bestNode !== root) recycleSafe(bestNode) }
        } catch (_: Throwable) {
            false
        } finally {
            recycleSafe(root)
        }
    }

    internal fun uiLabelAliases(targetNorm: String): List<String> {
        val groups = listOf(
            listOf("ماي ستيتس", "حالتي", "قصتك", "ستوري", "يور ستوري", "your story", "story", "my status", "add status"),
            listOf("نيكست", "التالي", "next"),
            listOf("ابديتس", "المستجدات", "التحديثات", "الحالات", "updates", "status"),
            listOf("شاتس", "الدردشات", "المحادثات", "الرسائل", "الدايركت", "الخاص", "chats", "messages", "direct", "messenger", "inbox"),
            listOf("كولز", "المكالمات", "calls"),
            listOf("سند", "ارسال", "إرسال", "send"),
            listOf("دون", "تم", "done"),
            listOf("سيرش", "بحث", "البحث", "search", "explore", "search and explore"),
            listOf("كونفيرم", "تاكيد", "تأكيد", "confirm")
        ).map { g -> g.map { TextNorm.key(it) } }
        val result = linkedSetOf(targetNorm)
        for (g in groups) {
            if (g.any { it == targetNorm || (targetNorm.length >= 3 && it.contains(targetNorm)) }) {
                result.addAll(g)
            }
        }
        return result.toList()
    }

    @Volatile
    private var lastIndexedMapAtMs: Long = 0L

    fun captureIndexedScreenPrompt(maxChars: Int = 2600): String {
        val svc = serviceRef ?: return ""
        val root = resolveExternalRoot(svc, "") ?: safeRoot(svc) ?: return ""
        return try {
            val map = UniversalCardParser.parse(svc, root)
            lastIndexedMapAtMs = System.currentTimeMillis()
            map.toPromptText(maxChars)
        } catch (_: Throwable) {
            ""
        } finally {
            recycleSafe(root)
        }
    }

    fun tapIndexedElement(index: Int, snapshotId: Long? = null): Pair<Boolean, String> {
        val svc = serviceRef ?: return false to "خدمة الحماية (Accessibility) غير مفعّلة."
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)
        val now = System.currentTimeMillis()
        var map = UniversalCardParser.getCachedMap()
        if (map == null || (lastIndexedMapAtMs > 0L && now - lastIndexedMapAtMs > 12_000L)) {
            val root = resolveExternalRoot(svc, "") ?: safeRoot(svc)
                ?: return false to "تعذر قراءة الشاشة الحالية — أعد المحاولة."
            map = try {
                UniversalCardParser.parse(svc, root).also {
                    lastIndexedMapAtMs = System.currentTimeMillis()
                }
            } catch (_: Throwable) {
                return false to "تعذر تحليل عناصر الشاشة الحالية."
            } finally {
                recycleSafe(root)
            }
        }
        val resolvedMap = map ?: return false to "تعذر قراءة الشاشة الحالية — أعد المحاولة."
        if (snapshotId != null && snapshotId != resolvedMap.snapshotId) {
            return false to "الخريطة قديمة (snapshot #$snapshotId != #${resolvedMap.snapshotId}) — أعد قراءة الشاشة."
        }
        val el = resolvedMap.elements.firstOrNull { it.index == index }
        if (el == null || el.isOffscreen) {
            return false to "العنصر #$index غير ظاهر حالياً — أعد قراءة الشاشة."
        }
        val isWaMap = WaPackageAuthority.isWhatsAppPackage(resolvedMap.packageName)
        if (isWaMap && el.role == SemanticRole.AVATAR_PREVIEW && !PHOTO_INTENT_REGEX.containsMatchIn(el.label)) {
            return false to "⚠️ حماية واتساب: العنصر #$index صورة بروفايل (AVATAR_PREVIEW) ولن أضغطه بدلاً من المحادثة."
        }
        if (SkydiveEngine.isDangerousLabel(el.label)) {
            return false to "⚠️ توقف أمان (PolicyGate): العنصر «${el.label.take(36)}» حساس ولن أضغطه تلقائياً."
        }
        val targetRect = if (el.clickableBounds.width() > 0 && el.clickableBounds.height() > 0) {
            el.clickableBounds
        } else {
            el.bounds
        }
        if (targetRect.width() <= 0 || targetRect.height() <= 0) {
            return false to "العنصر #$index لا يملك إحداثيات صالحة للضغط."
        }
        val cx = targetRect.exactCenterX()
        val cy = targetRect.exactCenterY()
        val cxPct = ((cx / screenW.toFloat()) * 100f).toInt().coerceIn(0, 100)
        val cyPct = ((cy / screenH.toFloat()) * 100f).toInt().coerceIn(0, 100)
        val restrictedCheck = AppCalibrationStore.isRestrictedElement(
            resolvedMap.packageName,
            el.viewIdShort,
            "",
            el.label,
            cxPct,
            cyPct
        )
        if (restrictedCheck.restricted) {
            return false to "🛑 منطقة محظورة تحتاج موافقتك: ${restrictedCheck.reasonAr}"
        }
        AiCursorOverlay.moveToAndTap(cx, cy, el.label.take(16), fast = false, awaitGlide = !cancelFlag.get())
        if (cancelFlag.get()) return false to "تم إيقاف التنفيذ."
        return if (dispatchTapGestureSynced(svc, cx, cy, 70L)) {
            true to "ضغطت على العنصر #$index «${el.label.take(36)}» باللمس المباشر."
        } else {
            false to "تعذر إرسال اللمسة إلى العنصر #$index «${el.label.take(36)}»."
        }
    }

    private fun stripLeadingChatPrefixes(raw: String): String {
        val prefixes = listOf(
            "افتح محادثة", "افتح دردشة", "محادثة", "دردشة",
            "اضغط على", "افتح", "chat"
        )
        var s = raw.trim()
        var changed = true
        while (changed && s.isNotEmpty()) {
            changed = false
            for (p in prefixes) {
                if (s.startsWith(p, ignoreCase = true)) {
                    val rest = s.substring(p.length).trim()
                    if (rest != s) {
                        s = rest
                        changed = true
                        break
                    }
                }
            }
        }
        return s.trim()
    }

    private val PHOTO_INTENT_REGEX = Regex(
        "(?<![\\p{L}\\p{N}_])(?:صورة|صوره|photo|avatar|افاتار|بروفايل|picture|image)(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE
    )
    private val WA_AVATAR_SKIP_IDS = listOf(
        "contact_photo", "contact_selector", "photo_container", "avatar"
    )
    private val ARABIC_CHAR_REGEX = Regex("[\\u0600-\\u06FF]")

    private fun stripPhotoIntentWords(raw: String): String {
        val words = listOf(
            "الملف الشخصي", "البروفايل", "افاتار", "بروفايل",
            "صورة", "صوره", "picture", "profile", "avatar", "photo", "image",
            "افتح", "اضغط", "على", "حق", "تبع"
        )
        var s = raw.trim()
        for (w in words) {
            s = s.replace(w, " ", ignoreCase = true)
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun findContactPhotoInRowSubtree(
        container: AccessibilityNodeInfo,
        screenW: Int,
        screenH: Int
    ): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.addLast(container)
        var visited = 0
        var match: AccessibilityNodeInfo? = null
        try {
            while (q.isNotEmpty() && visited < 48) {
                val n = q.removeFirst()
                visited++
                val vid = n.viewIdResourceName.orEmpty()
                if (n.isVisibleToUser && !n.isPassword && vid.contains("contact_photo", ignoreCase = true)) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    val onScreen = r.width() > 0 && r.height() > 0 &&
                        r.right > 0 && r.left < screenW &&
                        r.bottom > 0 && r.top < screenH
                    if (onScreen) {
                        match = n
                        break
                    }
                }
                for (i in 0 until n.childCount) {
                    val child = try { n.getChild(i) } catch (_: Throwable) { null } ?: continue
                    if (visited + q.size >= 48) {
                        recycleSafe(child)
                        break
                    }
                    q.addLast(child)
                }
                if (n !== container) recycleSafe(n)
            }
        } finally {
            while (q.isNotEmpty()) {
                val leftover = q.removeFirst()
                if (leftover !== container && leftover !== match) recycleSafe(leftover)
            }
        }
        return match
    }

    private fun findWhatsAppContactPhoto(
        root: AccessibilityNodeInfo,
        personQuery: String,
        screenW: Int,
        screenH: Int
    ): Pair<AccessibilityNodeInfo, String>? {
        val maxRowHeight = (screenH * 0.22f).toInt().coerceAtLeast(1)
        val personNorm = TextNorm.key(personQuery)
        if (personNorm.isNotEmpty()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.addLast(root)
            var visited = 0
            var bestPhoto: AccessibilityNodeInfo? = null
            var bestLabel = ""
            var bestScore = -1
            try {
                while (queue.isNotEmpty() && visited < 650) {
                    val n = queue.removeFirst()
                    visited++
                    try {
                        if (n.isVisibleToUser && !n.isPassword) {
                            val t = n.text?.toString()?.trim().orEmpty()
                            val d = n.contentDescription?.toString()?.trim().orEmpty()
                            if (t.isNotEmpty() || d.isNotEmpty()) {
                                val tn = TextNorm.key(t)
                                val dn = TextNorm.key(d)
                                val minPartialLen = if (ARABIC_CHAR_REGEX.containsMatchIn(personNorm)) 4 else 3
                                var score = when {
                                    tn == personNorm || dn == personNorm -> 100
                                    personNorm.length >= minPartialLen && (tn.contains(personNorm) || dn.contains(personNorm)) -> 60
                                    else -> 0
                                }
                                if (score > 0) {
                                    val vid = n.viewIdResourceName.orEmpty()
                                    if (vid.contains("conversations_row_contact_name", ignoreCase = true) ||
                                        vid.contains("contact_name", ignoreCase = true)
                                    ) {
                                        score += 25
                                    }
                                    if (score > bestScore) {
                                        var ancestor: AccessibilityNodeInfo? = try { n.parent } catch (_: Throwable) { null }
                                        var level = 1
                                        var foundPhoto: AccessibilityNodeInfo? = null
                                        while (ancestor != null && level <= 3) {
                                            val rowRect = Rect()
                                            try { ancestor.getBoundsInScreen(rowRect) } catch (_: Throwable) {}
                                            if (rowRect.height() > maxRowHeight) {
                                                recycleSafe(ancestor)
                                                ancestor = null
                                                break
                                            }
                                            foundPhoto = findContactPhotoInRowSubtree(ancestor, screenW, screenH)
                                            if (foundPhoto != null) {
                                                recycleSafe(ancestor)
                                                ancestor = null
                                                break
                                            }
                                            val next = try { ancestor.parent } catch (_: Throwable) { null }
                                            recycleSafe(ancestor)
                                            ancestor = next
                                            level++
                                        }
                                        if (ancestor != null) recycleSafe(ancestor)
                                        if (foundPhoto != null) {
                                            if (bestPhoto != null && bestPhoto !== foundPhoto && bestPhoto !== root) {
                                                recycleSafe(bestPhoto)
                                            }
                                            bestScore = score
                                            bestPhoto = foundPhoto
                                            bestLabel = t.ifEmpty { d }
                                        }
                                    }
                                }
                            }
                        }
                        for (i in 0 until n.childCount) {
                            val child = try { n.getChild(i) } catch (_: Throwable) { null } ?: continue
                            if (visited + queue.size >= 650) {
                                recycleSafe(child)
                                break
                            }
                            queue.addLast(child)
                        }
                    } finally {
                        if (n !== root && n !== bestPhoto) recycleSafe(n)
                    }
                }
            } finally {
                while (queue.isNotEmpty()) {
                    val leftover = queue.removeFirst()
                    if (leftover !== root && leftover !== bestPhoto) recycleSafe(leftover)
                }
            }
            if (bestPhoto != null) return bestPhoto to bestLabel
            return null
        }

        // personQuery blank: pick the first visible on-screen contact_photo node
        val firstPhoto = findContactPhotoInRowSubtree(root, screenW, screenH)
        if (firstPhoto != null) return firstPhoto to "صورة الملف الشخصي"
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.addLast(root)
        var visited = 0
        var fallbackMatch: AccessibilityNodeInfo? = null
        try {
            while (q.isNotEmpty() && visited < 650) {
                val n = q.removeFirst()
                visited++
                val vid = n.viewIdResourceName.orEmpty()
                if (n.isVisibleToUser && !n.isPassword && vid.contains("contact_photo", ignoreCase = true)) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    val onScreen = r.width() > 0 && r.height() > 0 &&
                        r.right > 0 && r.left < screenW &&
                        r.bottom > 0 && r.top < screenH
                    if (onScreen) {
                        fallbackMatch = n
                        break
                    }
                }
                for (i in 0 until n.childCount) {
                    val child = try { n.getChild(i) } catch (_: Throwable) { null } ?: continue
                    if (visited + q.size >= 650) {
                        recycleSafe(child)
                        break
                    }
                    q.addLast(child)
                }
                if (n !== root) recycleSafe(n)
            }
        } finally {
            while (q.isNotEmpty()) {
                val leftover = q.removeFirst()
                if (leftover !== root && leftover !== fallbackMatch) recycleSafe(leftover)
            }
        }
        return fallbackMatch?.let { it to "صورة الملف الشخصي" }
    }

    fun clickVisibleItemByText(targetText: String, expectedPkg: String = ""): Pair<Boolean, String> {
        val svc = serviceRef ?: return false to "خدمة الحماية (Accessibility) غير مفعّلة."
        val targetNorm = TextNorm.key(targetText)
        if (targetNorm.isEmpty()) return false to "النص المطلوب فارغ."
        val root = resolveExternalRoot(svc, expectedPkg) ?: return false to "تعذر قراءة نافذة التطبيق الحالية — تأكد أن التطبيق مفتوح في الواجهة."
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)
        val activePkg = root.packageName?.toString().orEmpty().ifBlank { expectedPkg }
        val isWhatsApp = WaPackageAuthority.isWhatsAppPackage(activePkg)
        val wantsPhotoOrAvatar = PHOTO_INTENT_REGEX.containsMatchIn(targetText)

        return try {
            val generation = runGeneration.current()
            val window = Rect().also { root.getBoundsInScreen(it) }
            if (cancelFlag.get() || activePkg.isBlank() ||
                (expectedPkg.isNotBlank() && activePkg != expectedPkg) ||
                !window.intersect(0,0,screenW,screenH)) return false to "تعذر تأكيد نافذة التطبيق."
            if (SkydiveEngine.isDangerousLabel(targetText)) return false to "يتطلب هذا الإجراء مراجعة يدوية."
            fun sameWindow():Boolean {
                if (generation != runGeneration.current() || cancelFlag.get()) return false
                val current = resolveExternalRoot(svc,activePkg) ?: return false
                try {
                    val now = Rect().also { current.getBoundsInScreen(it) }
                    if (current.windowId != root.windowId || current.packageName?.toString() != activePkg ||
                        !now.intersect(0,0,screenW,screenH) || now != window) return false
                } finally { recycleSafe(current) }
                return true
            }
            fun guardedTap(x:Float,y:Float):Boolean {
                if(!x.isFinite() || !y.isFinite() || !window.contains(x.toInt(),y.toInt()) || !sameWindow())return false
                if(AppCalibrationStore.isRestrictedElement(activePkg,"","",targetText,(x*100/screenW).toInt(),(y*100/screenH).toInt()).restricted)return false
                return dispatchPath(svc,Path().apply{moveTo(x,y)},70L,generation)
            }
            val fullFrame = window.width() >= screenW * .90f && window.height() >= screenH * .85f
            // Case A: WhatsApp Profile Photo / Avatar Precision Lookup
            if (wantsPhotoOrAvatar && isWhatsApp) {
                val personQuery = stripPhotoIntentWords(targetText)
                val photoHit = findWhatsAppContactPhoto(root, personQuery, screenW, screenH)
                if (photoHit != null) {
                    val (photoNode, matchedName) = photoHit
                    val photoRect = Rect()
                    photoNode.getBoundsInScreen(photoRect)
                    val cxPct = ((photoRect.exactCenterX() / screenW.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    val cyPct = ((photoRect.exactCenterY() / screenH.toFloat()) * 100f).toInt().coerceIn(0, 100)
                    val restrictedCheck = AppCalibrationStore.isRestrictedElement(
                        activePkg,
                        photoNode.viewIdResourceName.orEmpty(),
                        photoNode.contentDescription?.toString().orEmpty(),
                        matchedName,
                        cxPct,
                        cyPct
                    )
                    if (restrictedCheck.restricted) {
                        if (photoNode !== root) recycleSafe(photoNode)
                        return false to "🛑 منطقة محظورة تحتاج موافقتك: ${restrictedCheck.reasonAr}"
                    }
                    val tapped = tapNodeCenterByGesture(svc, photoNode, labelOverride = matchedName.take(16), fast = false)
                    if (photoNode !== root) recycleSafe(photoNode)
                    if (tapped) {
                        return true to "ضغطت على صورة «${matchedName.take(36)}» باللمس المباشر."
                    }
                    return false to "وجدت صورة «${matchedName.take(36)}» لكن تعذر الضغط عليها."
                }
            }

            // Step A: Calibrated Target Priority (still guarded by Restricted Zone & PolicyGate)
            val calibrated = AppCalibrationStore.findCalibratedTarget(activePkg, targetText)
            if (fullFrame && calibrated.found) {
                val calTarget = calibrated.target
                if (calTarget != null && V3InteractionGeometry.valid(calTarget.boundsPct)) {
                    val b = calTarget.boundsPct
                    val cxPct = ((b[0] + b[2]) / 2).coerceIn(0, 100)
                    val cyPct = ((b[1] + b[3]) / 2).coerceIn(0, 100)
                    val calRestricted = AppCalibrationStore.isRestrictedElement(
                        activePkg,
                        calTarget.viewId,
                        calTarget.contentDesc,
                        calTarget.text.ifBlank { calTarget.labelAr },
                        cxPct,
                        cyPct
                    )
                    if (calRestricted.restricted) {
                        return false to "🛑 منطقة محظورة تحتاج موافقتك: ${calRestricted.reasonAr}"
                    }
                    val calLabel = calTarget.labelAr.ifBlank { targetText }
                    if (SkydiveEngine.isDangerousLabel(calLabel)) {
                        return false to "⚠️ توقف أمان (PolicyGate): العنصر «$calLabel» حساس ولن أضغطه تلقائياً."
                    }
                    val cx = (((b[0] + b[2]) / 2f) / 100f) * screenW
                    val cy = (((b[1] + b[3]) / 2f) / 100f) * screenH
                    AiCursorOverlay.moveToAndTap(cx, cy, targetText.take(16), fast = false, awaitGlide = !cancelFlag.get())
                    return if (guardedTap(cx,cy)) true to "اكتملت إيماءة اللمس. لم أتأكد من تغيّر الصفحة."
                                else false to "لم تتأكد اللمسة، لن أكررها تلقائيًا."
                }
            }

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.addLast(root)
            var visited = 0
            var bestNode: AccessibilityNodeInfo? = null
            var bestScore = -1
            var bestShown = ""
            val aliasesSet = linkedSetOf<String>()
            aliasesSet.addAll(uiLabelAliases(targetNorm))
            if (!wantsPhotoOrAvatar) {
                val cleanedChatQuery = stripLeadingChatPrefixes(targetText)
                val cleanedNorm = TextNorm.key(cleanedChatQuery)
                if (cleanedNorm.isNotEmpty() && cleanedNorm != targetNorm) {
                    aliasesSet.add(cleanedNorm)
                    aliasesSet.addAll(uiLabelAliases(cleanedNorm))
                }
            }
            val aliases = aliasesSet.toList()
            try {
                while (queue.isNotEmpty() && visited < 650) {
                    val n = queue.removeFirst()
                    visited++
                    try {
                        val t = n.text?.toString()?.trim().orEmpty()
                        val d = n.contentDescription?.toString()?.trim().orEmpty()
                        val viewId = n.viewIdResourceName.orEmpty()
                        if ((t.isNotEmpty() || d.isNotEmpty()) && n.isVisibleToUser && !n.isPassword) {
                            val rect = Rect()
                            n.getBoundsInScreen(rect)
                            val onScreen = rect.width() > 0 && rect.height() > 0 &&
                                rect.right > 0 && rect.left < screenW &&
                                rect.bottom > 0 && rect.top < screenH
                            if (onScreen) {
                                val tn = TextNorm.key(t)
                                val dn = TextNorm.key(d)
                                var score = 0
                                if (aliases.any { tn == it || dn == it }) {
                                    score = 100
                                } else if (aliases.any { a ->
                                        val minLen = if (ARABIC_CHAR_REGEX.containsMatchIn(a)) 4 else 3
                                        a.length >= minLen && (tn.contains(a) || dn.contains(a))
                                    }
                                ) {
                                    score = 60
                                }
                                if (score > 0) {
                                    if (n.isClickable) score += 15
                                    // Step B: WhatsApp Chat vs Profile Photo Fix (hard skip avoided viewIds & avatar wrappers)
                                    val isWaAvatarId = WA_AVATAR_SKIP_IDS.any { viewId.contains(it, ignoreCase = true) }
                                    if (AppCalibrationStore.shouldAvoidViewId(activePkg, targetText, viewId)) {
                                        score = -1
                                    } else if (isWhatsApp && !wantsPhotoOrAvatar && isWaAvatarId) {
                                        score = -1
                                    } else if (!wantsPhotoOrAvatar && viewId.contains("contact_photo", ignoreCase = true)) {
                                        score = -1
                                    } else if (wantsPhotoOrAvatar && viewId.contains("contact_photo", ignoreCase = true)) {
                                        score += 40
                                    } else if (isWhatsApp && !wantsPhotoOrAvatar &&
                                        (viewId.contains("conversations_row_contact_name", ignoreCase = true) ||
                                            viewId.contains("contact_name", ignoreCase = true))
                                    ) {
                                        score += 30
                                    }
                                    if (score > bestScore && score > 0) {
                                        if (bestNode != null && bestNode !== n && bestNode !== root) {
                                            recycleSafe(bestNode)
                                        }
                                        bestScore = score
                                        bestNode = n
                                        bestShown = t.ifEmpty { d }
                                    }
                                }
                            }
                        }
                        for (i in 0 until n.childCount) {
                            val child = try { n.getChild(i) } catch (_: Throwable) { null } ?: continue
                            if (visited + queue.size >= 650) {
                                recycleSafe(child)
                                break
                            }
                            queue.addLast(child)
                        }
                    } finally {
                        if (n !== root && n !== bestNode) recycleSafe(n)
                    }
                }
            } finally {
                while (queue.isNotEmpty()) {
                    val leftover = queue.removeFirst()
                    if (leftover !== root && leftover !== bestNode) recycleSafe(leftover)
                }
            }

            // Step D: Alibaba Search & Instagram Messages / Story Slot Fallback
            if (bestNode == null && activePkg.isNotBlank()) {
                val fallbackSlot = when {
                    aliases.any { it == TextNorm.key("search") || it == TextNorm.key("بحث") || it == TextNorm.key("البحث") } ->
                        AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER
                    aliases.any {
                        it == TextNorm.key("messages") || it == TextNorm.key("direct") ||
                            it == TextNorm.key("messenger") || it == TextNorm.key("الماسنجر") || it == TextNorm.key("ماسنجر") ||
                            it == TextNorm.key("chats") || it == TextNorm.key("المحادثات") || it == TextNorm.key("الرسائل") ||
                            it == TextNorm.key("الدردشات")
                    } -> AppSelectorRegistry.SelectorSlot.CHAT_LIST
                    aliases.any {
                        it == TextNorm.key("your story") || it == TextNorm.key("my status") ||
                            it == TextNorm.key("قصتك") || it == TextNorm.key("حالتي")
                    } -> AppSelectorRegistry.SelectorSlot.MY_STATUS
                    else -> null
                }
                if (fallbackSlot != null) {
                    val profile = AppSelectorRegistry.getProfile(svc, activePkg)
                    val matcher = profile?.slots?.get(fallbackSlot)
                    if (matcher != null) {
                        val slotQueue = ArrayDeque<AccessibilityNodeInfo>()
                        slotQueue.addLast(root)
                        var slotVisited = 0
                        while (slotQueue.isNotEmpty() && slotVisited < 500 && bestNode == null) {
                            val n = slotQueue.removeFirst()
                            slotVisited++
                            if (n.isVisibleToUser && !n.isPassword) {
                                val vid = n.viewIdResourceName.orEmpty()
                                val cd = n.contentDescription?.toString()?.trim().orEmpty()
                                val tx = n.text?.toString()?.trim().orEmpty()
                                val idMatch = matcher.viewIds.any { id -> id.isNotBlank() && vid.contains(id, ignoreCase = true) }
                                val cdMatch = matcher.contentDescs.any { c -> c.isNotBlank() && cd.equals(c, ignoreCase = true) }
                                val txMatch = matcher.texts.any { t -> t.isNotBlank() && tx.equals(t, ignoreCase = true) }
                                if (idMatch || cdMatch || txMatch) {
                                    bestNode = n
                                    bestShown = tx.ifEmpty { cd.ifEmpty { targetText } }
                                }
                            }
                            for (i in 0 until n.childCount) {
                                n.getChild(i)?.let { slotQueue.addLast(it) }
                            }
                        }
                        if (bestNode == null && fullFrame && V3InteractionGeometry.valid(matcher.boundsPct)) {
                            val b = matcher.boundsPct
                            val cxPct = ((b[0] + b[2]) / 2).coerceIn(0, 100)
                            val cyPct = ((b[1] + b[3]) / 2).coerceIn(0, 100)
                            val check = AppCalibrationStore.isRestrictedElement(activePkg, "", "", targetText, cxPct, cyPct)
                            if (check.restricted) {
                                return false to "🛑 منطقة محظورة تحتاج موافقتك: ${check.reasonAr}"
                            }
                            val cx = (cxPct / 100f) * screenW
                            val cy = (cyPct / 100f) * screenH
                            AiCursorOverlay.moveToAndTap(cx, cy, targetText.take(16), fast = false, awaitGlide = !cancelFlag.get())
                            return if (guardedTap(cx,cy)) true to "اكتملت إيماءة اللمس. لم أتأكد من تغيّر الصفحة."
                                else false to "لم تتأكد اللمسة، لن أكررها تلقائيًا."
                        }
                    }
                }
            }

            val chosen = bestNode ?: run {
                // v2.7.0 Layer 2+3: Dismiss blocking popup and try Vision Grounding before giving up
                PopupDismisser.dismissBlockingPopupIfPresent(svc, activePkg) { x, y ->
                    guardedTap(x,y)
                }
                val (vOk, vMsg) = VisualScreenLocator.locateAndTap(
                    context = svc,
                    svc = svc,
                    targetLabel = targetText,
                    activePkg = activePkg,
                    screenW = screenW,
                    screenH = screenH,
                    dispatchTap = { cx, cy -> guardedTap(cx,cy) }
                )
                return if (vOk) true to vMsg else false to "لم أجد «$targetText» ظاهراً على الشاشة الآن."
            }
            if (SkydiveEngine.isDangerousLabel(bestShown)) {
                return false to "⚠️ توقف أمان (PolicyGate): العنصر «$bestShown» حساس ولن أضغطه تلقائياً."
            }

            // Step C: Red-Circle Restricted Zone Gate
            val chosenRect = Rect()
            chosen.getBoundsInScreen(chosenRect)
            val chosenViewId = chosen.viewIdResourceName.orEmpty()
            val cxPct = ((chosenRect.exactCenterX() / screenW.toFloat()) * 100f).toInt().coerceIn(0, 100)
            val cyPct = ((chosenRect.exactCenterY() / screenH.toFloat()) * 100f).toInt().coerceIn(0, 100)
            val restrictedCheck = AppCalibrationStore.isRestrictedElement(
                activePkg,
                chosenViewId,
                chosen.contentDescription?.toString().orEmpty(),
                chosen.text?.toString().orEmpty(),
                cxPct,
                cyPct
            )
            if (restrictedCheck.restricted) {
                return false to "🛑 منطقة محظورة تحتاج موافقتك: ${restrictedCheck.reasonAr}"
            }

            // Step E: WhatsApp contact name -> direct gesture tap on name center FIRST (avoids swallowed parent ACTION_CLICK on Android 15)
            val isWaContactName = isWhatsApp && (
                chosenViewId.contains("conversations_row_contact_name", ignoreCase = true) ||
                    chosenViewId.contains("contact_name", ignoreCase = true) ||
                    chosenViewId.contains("row_contact", ignoreCase = true)
                )
            if (!chosen.isEnabled || !chosen.isVisibleToUser || !window.contains(chosenRect) ||
                chosenRect.isEmpty || chosen.windowId != root.windowId ||
                generation != runGeneration.current() || cancelFlag.get()) {
                return false to "العنصر خارج النافذة أو لم يعد متاحًا. أعد قراءة الشاشة."
            }
            // A WebView may acknowledge ACTION_CLICK without acting. Choose one path before dispatch.
            var ancestor: AccessibilityNodeInfo? = chosen
            var web = HybridTapPolicy.preferGesture(activePkg,emptyList())
            for (depth in 0 until 12) {
                val n = ancestor ?: break
                if (HybridTapPolicy.preferGesture(activePkg,listOf(n.className?.toString().orEmpty()))) { web = true; break }
                ancestor = n.parent
            }
            val x = chosenRect.exactCenterX()
            val y = chosenRect.exactCenterY()
            AiCursorOverlay.moveToAndTap(x,y,bestShown.take(16),fast=false,awaitGlide=true)
            val latest = Rect()
            if (!chosen.refresh() || !chosen.isVisibleToUser || !chosen.isEnabled ||
                cancelFlag.get() || generation != runGeneration.current()) return false to "تغيّر الهدف."
            chosen.getBoundsInScreen(latest)
            if (latest != chosenRect) return false to "تحرّك الهدف، أعد قراءة الشاشة."
            if(!sameWindow())return false to "تغيّرت النافذة."
            val before = captureScreenSignature(svc)
            val accepted = if (web || isWaContactName || !chosen.isClickable) guardedTap(x,y)
                else chosen.performAction(AccessibilityNodeInfo.ACTION_CLICK) || guardedTap(x,y)
            if (!accepted) return false to "تعذر تأكيد اللمسة. توقفت دون تكرار."
            val worker = Looper.myLooper() != Looper.getMainLooper()
            val samples = if (worker && web) 5 else 1
            repeat(samples) { sample ->
                if (worker) Thread.sleep(if (sample == 0) 320L else 220L)
                if (generation != runGeneration.current() || cancelFlag.get()) return false to "توقف التنفيذ."
                if (captureScreenSignature(svc).changedFrom(before)) {
                    return true to "تغيّرت الشاشة بعد الضغط على «${bestShown.take(40)}»."
                }
            }
            false to "تم إرسال اللمسة. لم يظهر تغيّر يمكن تأكيده؛ راجع الصفحة قبل تكرارها."
        } catch (_: Throwable) {
            false to "تعذر البحث عن العنصر على الشاشة."
        } finally {
            recycleSafe(root)
        }
    }

    fun clickFirstSearchResult(expectedPkg: String = ""): Pair<Boolean, String> {
        val svc = serviceRef ?: return false to "خدمة الحماية (Accessibility) غير مفعّلة."
        val root = resolveExternalRoot(svc, expectedPkg) ?: safeRoot(svc) ?: return false to "تعذر قراءة الشاشة الحالية."
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)
        val minY = (screenH * 0.17f).toInt()
        val maxY = (screenH * 0.85f).toInt()
        return try {
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(root)
            var visited = 0
            var bestNode: AccessibilityNodeInfo? = null
            var bestTop = Int.MAX_VALUE
            var bestLabel = ""
            while (stack.isNotEmpty() && visited < 320) {
                val n = stack.removeLast()
                visited++
                if (n.isVisibleToUser && !n.isEditable && !n.isPassword) {
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    val t = n.text?.toString()?.trim().orEmpty()
                    val d = n.contentDescription?.toString()?.trim().orEmpty()
                    val shown = t.ifEmpty { d }
                    if (rect.top in minY..maxY && rect.width() >= (screenW * 0.25f).toInt() &&
                        rect.height() >= 36 && shown.length >= 3 && !SkydiveEngine.isDangerousLabel(shown)
                    ) {
                        if (rect.top < bestTop) {
                            bestTop = rect.top
                            bestNode = n
                            bestLabel = shown
                        }
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { stack.addLast(it) }
                }
            }
            if (bestNode != null && clickClickableParent(bestNode, labelOverride = bestLabel.take(16), fast = false)) {
                true to "فتحت أول نتيجة: «${bestLabel.take(40)}»."
            } else {
                false to "لم أجد نتيجة قابلة للنقر في أعلى القائمة الحالية."
            }
        } catch (_: Throwable) {
            false to "تعذر فتح أول نتيجة."
        } finally {
            recycleSafe(root)
        }
    }

    fun performGlobalBack(): Boolean {
        val svc = serviceRef ?: return false
        return try {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasAnyKeywordInTree(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 120) {
            val n = stack.removeLast()
            visited++
            val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
            if (t.isNotBlank() && keywords.any { t.contains(it.lowercase()) }) return true
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return false
    }

    // =========================================================================
    // Universal Multi-Window & 2-Stage Search Discovery (Instagram / TikTok / YouTube / Alibaba)
    // =========================================================================
    internal data class WindowEntry(
        val packageName: String,
        val type: Int,
        val layer: Int,
        val isFocused: Boolean,
        val isActive: Boolean
    )

    internal fun selectPreferredAppWindowIndex(
        windows: List<WindowEntry>,
        myPkg: String,
        expectedPkg: String = ""
    ): Int {
        val candidates = windows.withIndex().filter { (_, w) ->
            w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                isExternalPackage(myPkg, w.packageName)
        }
        if (candidates.isEmpty()) return -1
        val pool = if (expectedPkg.isNotBlank()) {
            candidates.filter { (_, w) -> w.packageName == expectedPkg }
        } else {
            candidates
        }
        return pool.maxWithOrNull(
            compareBy<IndexedValue<WindowEntry>>({ it.value.isFocused }, { it.value.isActive }, { it.value.layer })
        )?.index ?: -1
    }

    internal fun resolveExternalRoot(svc: AccessibilityService, expectedPkg: String = ""): AccessibilityNodeInfo? {
        val wins = try { svc.windows } catch (_: Throwable) { null }
        if (!wins.isNullOrEmpty()) {
            val entries = wins.map { w ->
                val pkg = try { w.root?.packageName?.toString().orEmpty() } catch (_: Throwable) { "" }
                WindowEntry(pkg, w.type, w.layer, w.isFocused, w.isActive)
            }
            val bestIdx = selectPreferredAppWindowIndex(entries, svc.packageName, expectedPkg)
            if (bestIdx >= 0) {
                try { wins[bestIdx].root?.let { return it } } catch (_: Throwable) {}
            }
        }
        val active = safeRoot(svc)
        if (active != null && isExternalPackage(svc.packageName, active.packageName?.toString()) &&
            (expectedPkg.isBlank() || active.packageName?.toString() == expectedPkg)) {
            return active
        }
        recycleSafe(active)
        return null
    }

    private fun resolveImeRoot(svc: AccessibilityService): AccessibilityNodeInfo? {
        val wins = try { svc.windows } catch (_: Throwable) { null } ?: return null
        return wins
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .maxByOrNull { it.layer }
            ?.let { try { it.root } catch (_: Throwable) { null } }
    }

    private fun waitForExternalForeground(svc: AccessibilityService, timeoutMs: Long, expectedPkg: String = ""): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cancelFlag.get() && System.currentTimeMillis() < deadline) {
            val root = resolveExternalRoot(svc, expectedPkg)
            val pkg = root?.packageName?.toString().orEmpty()
            recycleSafe(root)
            if (expectedPkg.isNotBlank()) {
                if (pkg == expectedPkg) return true
            } else if (isExternalPackage(svc.packageName, pkg)) {
                return true
            }
            Thread.sleep(150)
        }
        return false
    }

    private fun findEditableInExternalWindow(svc: AccessibilityService, expectedPkg: String = ""): AccessibilityNodeInfo? {
        val root = resolveExternalRoot(svc, expectedPkg) ?: return null
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 350) {
            val n = stack.removeLast()
            visited++
            if (n.isEditable && n.isVisibleToUser && !n.isPassword) return n
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return null
    }

    private fun tapImeSearchKeyOrFallback(svc: AccessibilityService, screenW: Int, screenH: Int): Boolean {
        val imeRoot = resolveImeRoot(svc) ?: return false
        try {
            val labels = listOf("search", "go", "done", "enter", "بحث", "انتقال", "تم")
            val stack = ArrayDeque<AccessibilityNodeInfo>()
            stack.addLast(imeRoot)
            var visited = 0
            while (stack.isNotEmpty() && visited < 200) {
                val n = stack.removeLast()
                visited++
                val t = n.text?.toString()?.trim()?.lowercase().orEmpty()
                val d = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if (n.isClickable && labels.any { t == it || d == it || d.contains(it) }) {
                    return tapNodeCenterByGesture(svc, n, labelOverride = "بحث", fast = true)
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { stack.addLast(it) }
                }
            }
            // Safe coordinate fallback derived from live IME bounds
            val imeRect = Rect()
            imeRoot.getBoundsInScreen(imeRect)
            val gx = if (imeRect.width() > 0) imeRect.left + imeRect.width() * 0.90f else screenW * 0.90f
            val gy = if (imeRect.height() > 0) imeRect.top + imeRect.height() * 0.85f else screenH * 0.92f
            AiCursorOverlay.moveToAndTap(gx, gy, "بحث", fast = true, awaitGlide = false)
            return dispatchTapGestureSynced(svc, gx, gy, 65L)
        } catch (_: Throwable) {
            return false
        } finally {
            recycleSafe(imeRoot)
        }
    }

    data class SearchCandidateInfo(
        val id: String,
        val viewId: String,
        val text: String,
        val contentDesc: String,
        val isEditable: Boolean,
        val isClickable: Boolean,
        val isVisible: Boolean,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val isPassword: Boolean = false,
        val hintText: String = ""
    )

    private val searchExcludedKeywords = listOf(
        "camera", "lens", "voice", "mic", "microphone", "qr", "scan", "barcode",
        "clear", "close", "dismiss", "cancel", "cart", "basket", "bag", "back",
        "menu", "filter", "sort", "share", "like", "comment", "visual", "image search",
        "كاميرا", "عدسة", "مايك", "صوت", "ميكروفون", "باركود", "مسح", "امسح",
        "إغلاق", "اغلاق", "إلغاء", "الغاء", "رجوع", "سلة", "فلتر", "مشاركة", "تعليق"
    )
    private val navSearchTabIds = listOf("search_tab", "explore_tab", "tab_search", "nav_search", "search_and_explore")
    private val navSearchTabLabels = listOf(
        "search and explore", "search & explore", "explore",
        "بحث واستكشاف", "البحث والاستكشاف", "استكشاف"
    )
    private val searchIdHits = listOf(
        "search_src_text", "action_bar_search_edit_text", "search_edit_text",
        "search_bar_real_field", "et_search_kw", "search_btn", "menu_item_search",
        "search_button", "query_view", "home_search", "tv_search_hint",
        "et_search", "search_input", "search_box_text", "search_field",
        "search_bar_hint", "search_box_idle_text", "menuitem_search",
        "search", "url_bar", "omnibox", "query", "keyword", "find_box"
    )
    private val searchLabelHits = listOf("search", "find", "ask meta ai or search", "بحث", "ابحث", "البحث")

    internal fun classifySearchCandidate(c: SearchCandidateInfo, screenW: Int, screenH: Int): Int {
        if (!c.isVisible || c.isPassword || screenW <= 0 || screenH <= 0) return 0
        val vid = c.viewId.substringAfterLast("/").lowercase()
        val txt = c.text.trim().lowercase()
        val desc = c.contentDesc.trim().lowercase()
        val hint = c.hintText.trim().lowercase()
        val w = (c.right - c.left).coerceAtLeast(0)
        val h = (c.bottom - c.top).coerceAtLeast(0)
        val widthRatio = w.toFloat() / screenW.toFloat()
        val combined = "$vid $desc $hint"
        // Only exclude camera/QR/mic/scan when it's a small icon button (< 28% width),
        // NEVER reject wide Alibaba/Temu/Shein search bars whose hint says "Search or scan QR"
        val isWideBar = widthRatio >= 0.35f
        if (!isWideBar && searchExcludedKeywords.any { combined.contains(it) }) return 0
        if (!isWideBar && txt.length <= 16 && searchExcludedKeywords.any { txt == it }) return 0
        val heightRatio = h.toFloat() / screenH.toFloat()
        val topRatio = c.top.toFloat() / screenH.toFloat()
        val rightRatio = c.right.toFloat() / screenW.toFloat()
        val leftRatio = c.left.toFloat() / screenW.toFloat()

        if (c.isEditable) return if (topRatio <= 0.65f) 100 else 60
        if (vid.contains("search_src_text") || vid.contains("search_edit_text") || vid.contains("action_bar_search")) return 90
        if (navSearchTabIds.any { vid == it || vid.contains(it) }) return 75
        if (searchIdHits.any { vid.contains(it) }) return if (c.isClickable || widthRatio >= 0.35f) 85 else 65
        if (navSearchTabLabels.any { desc.contains(it) || (txt.length <= 28 && txt.contains(it)) }) return 75
        if (searchLabelHits.any { desc.contains(it) || hint.contains(it) } || (txt.length <= 28 && searchLabelHits.any { txt.contains(it) })) {
            val isTopCorner = topRatio in 0.02f..0.16f && (rightRatio >= 0.72f || leftRatio <= 0.28f)
            return if (isTopCorner && c.isClickable) 74 else 70
        }
        if (c.isClickable && topRatio in 0.02f..0.22f && widthRatio in 0.40f..0.96f && heightRatio in 0.03f..0.11f) {
            return 55
        }
        return 0
    }

    internal fun pickBestSearchCandidate(candidates: List<SearchCandidateInfo>, screenW: Int, screenH: Int): SearchCandidateInfo? {
        return candidates
            .map { it to classifySearchCandidate(it, screenW, screenH) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun findBestSearchTriggerWithSig(
        svc: AccessibilityService,
        screenW: Int,
        screenH: Int,
        expectedPkg: String,
        alreadyTappedSigs: Set<String>
    ): Pair<String, AccessibilityNodeInfo>? {
        val root = resolveExternalRoot(svc, expectedPkg) ?: return null
        val nodesById = HashMap<String, Pair<String, AccessibilityNodeInfo>>()
        val candidates = ArrayList<SearchCandidateInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var idx = 0
        var visited = 0
        while (stack.isNotEmpty() && visited < 420) {
            val n = stack.removeLast()
            visited++
            val rect = Rect()
            n.getBoundsInScreen(rect)
            val sig = "${n.viewIdResourceName.orEmpty()}|${rect.left},${rect.top},${rect.right},${rect.bottom}"
            if (sig !in alreadyTappedSigs) {
                val key = "n_${idx++}"
                val info = SearchCandidateInfo(
                    id = key,
                    viewId = n.viewIdResourceName.orEmpty(),
                    text = n.text?.toString().orEmpty(),
                    contentDesc = n.contentDescription?.toString().orEmpty(),
                    isEditable = n.isEditable,
                    isClickable = n.isClickable,
                    isVisible = n.isVisibleToUser,
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    isPassword = n.isPassword,
                    hintText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString().orEmpty() else ""
                )
                if (!info.isEditable && classifySearchCandidate(info, screenW, screenH) > 0) {
                    candidates.add(info)
                    nodesById[key] = sig to n
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { stack.addLast(it) }
            }
        }
        val best = pickBestSearchCandidate(candidates, screenW, screenH)
        return best?.let { nodesById[it.id] }
    }
}
