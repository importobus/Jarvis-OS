package com.jarvis.os

import android.content.Context
import android.content.Intent
import android.net.Uri
import jarvis.core.AliasResolver
import jarvis.core.Approval
import jarvis.core.Contact
import jarvis.core.Decision
import jarvis.core.DeviceState
import jarvis.core.Origin
import jarvis.core.PolicyGate
import jarvis.core.Request
import jarvis.core.Resolution
import jarvis.core.TextNorm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PendingApproval(
    val request: Request,
    val approval: Approval,
    val promptText: String
)

data class CommandResponse(
    val message: String,
    val pending: PendingApproval? = null,
    val uiAction: String? = null
)

object CommandGrammar {
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("hh:mm a", Locale("ar")) }
    private fun formatTime(d: Date): String = timeFmt.get()?.format(d).orEmpty()
    private const val PENDING_ALIAS_TTL_MS = 60_000L
    @Volatile private var pendingAliasQuery: String? = null
    @Volatile private var pendingAliasExpiresAtMs: Long = 0L
    @Volatile private var pendingCallSimSlot: Int? = null
    @Volatile private var pendingCallCarrierHint: String? = null
    private val consumedApprovalTokens = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Clears interactive pending state without replaying or consuming approval tokens. */
    fun cancelPendingApprovals() {
        pendingAliasQuery = null
        pendingAliasExpiresAtMs = 0L
        pendingCallSimSlot = null
        pendingCallCarrierHint = null
    }

    private fun pruneConsumedApprovals(nowMs: Long) {
        val it = consumedApprovalTokens.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value <= nowMs) it.remove()
        }
        while (consumedApprovalTokens.size > 256) {
            val firstKey = consumedApprovalTokens.keys.firstOrNull() ?: break
            consumedApprovalTokens.remove(firstKey)
        }
    }

    private fun hasAnyNormKeyword(normInput: String, keywords: List<String>): Boolean {
        return keywords.any { kw -> normInput.contains(TextNorm.key(kw)) }
    }

    /**
     * Extracts payload after a normalized prefix while preserving the user's original text casing/characters.
     */
    private fun extractAfterNormalizedPrefix(raw: String, normPrefixes: List<String>): String? {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        val normCmd = PhoneContactsHelper.normalizeForCmd(cleaned)
        for (p in normPrefixes) {
            if (normCmd.startsWith(p)) {
                val wordsToDrop = p.trim().split(" ").size
                val rawWords = cleaned.split(" ")
                if (rawWords.size >= wordsToDrop) {
                    return rawWords.drop(wordsToDrop).joinToString(" ").trim()
                }
            }
        }
        return null
    }

    fun showUnhandledInbox(context: Context, senderFilter: String? = null): CommandResponse {
        val db = JarvisDb.getInstance(context)
        val msgs = db.getUnhandledInbox(senderFilter, limit = 20)
        db.logAudit("USER", "SEARCH_MEMORY", senderFilter ?: "INBOX_ALL", "READ", "EXECUTE", "count=${msgs.size}")
        if (msgs.isEmpty()) {
            return CommandResponse(
                "لا توجد رسائل غير متعامل معها${if (!senderFilter.isNullOrBlank()) " من «$senderFilter»" else ""} في ذاكرة جارفيس (بدون فتح واتساب)."
            )
        }
        val lines = msgs.joinToString("\n") { m ->
            val space = if (JarvisNotificationService.isTwinHandle(m.userHandle)) "Twin" else "أساسي"
            "• [${formatTime(Date(m.timestampMs))} | $space] ${m.senderRaw}: ${m.text.take(110)}"
        }
        return CommandResponse("الرسائل غير المتعامل معها (${msgs.size}) — قراءة صامتة بدون صحّين زرقاء:\n$lines")
    }

    /** Returns null when the input doesn't match a local grammar command (so Gemini can handle it if configured). */
    fun handleLocalOnly(context: Context, rawInput: String): CommandResponse? {
        val text = rawInput.trim()
        if (text.isEmpty()) {
            return CommandResponse("اكتب أمرًا أولًا (مثال: رسائل، غير مقروءة، تذكر ..., ابحث عن ..., افتح ..., حالة الجوال).")
        }
        InstantCommandRuntime.handle(context, text)?.let { return it }
        val norm = TextNorm.key(text)
        val cmdNorm = PhoneContactsHelper.normalizeForCmd(text)
        val db = JarvisDb.getInstance(context)

        // 0.1) PRO-02: Emergency Stop ALWAYS wins before pending alias
        val routeLayer = CommandGrammarPrecedence.classifyRoute(text)
        if (routeLayer == CommandGrammarPrecedence.RouteLayer.EMERGENCY_STOP) {
            pendingAliasQuery = null
            pendingAliasExpiresAtMs = 0L
            pendingCallSimSlot = null
            pendingCallCarrierHint = null
            LocalRecipeRuntime.cancelAll()
            GlobalAiConsentGate.instance.revoke()
            GeminiLiveClient.stop()
            ActionEngine.stopAll("إيقاف طارئ بأمر المستخدم (PRO-02).")
            val h = SystemHealthGuard.check(context, isUserInitiated = true)
            val vStr = if (h.voltageMv in 2500..4600) "${"%.2f".format(java.util.Locale.US, h.voltageMv / 1000.0f)}V" else "غير متاح"
            return CommandResponse("🚨 وضع الطوارئ مفعّل:\n• تم إيقاف كل الأتمتة فوراً.\n• البطارية: ${h.batteryPct}% ($vStr • ${"%.1f".format(java.util.Locale.US, h.tempC)}°C)\n• الحالة: ${h.reason}")
        }

        // Explicit local prompts must never enter executable grammar.
        if (OfflineLlmPolicy.extractExplicitLocalPrompt(text) != null) return null
        when (val recipe = LocalRecipePolicy.parse(text)) {
            is LocalRecipePolicy.Parsed.Valid -> return LocalRecipeRuntime.handle(context, recipe.command)
            is LocalRecipePolicy.Parsed.Invalid -> return CommandResponse(recipe.message)
            LocalRecipePolicy.Parsed.Other -> Unit
        }

        // 0) Interactive Alias Learning completion (60s TTL so later invoice numbers never auto-dial!)
        val waitingAlias = pendingAliasQuery
        if (waitingAlias != null) {
            val expired = System.currentTimeMillis() > pendingAliasExpiresAtMs
            val digits = PhoneContactsHelper.toAsciiDigits(text).filter { it.isDigit() || it == '+' }
            if (!expired && digits.length >= 7 && text.length <= 24) {
                val sim = pendingCallSimSlot
                val carrier = pendingCallCarrierHint
                pendingAliasQuery = null
                pendingAliasExpiresAtMs = 0L
                pendingCallSimSlot = null
                pendingCallCarrierHint = null
                db.upsertContactAndAlias(waitingAlias, waitingAlias, digits)
                db.logAudit("USER", "LEARN_ALIAS", waitingAlias, "LOCAL", "EXECUTE", digits)
                val callMsg = DualSimCallManager.placeCall(context, digits, sim, carrier)
                return CommandResponse("تم حفظ «$waitingAlias» ($digits) في الألقاب ✅\n$callMsg")
            } else {
                pendingAliasQuery = null
                pendingAliasExpiresAtMs = 0L
                pendingCallSimSlot = null
                pendingCallCarrierHint = null
            }
        }

        // 0.11) Layer-0 Driving Mode voice commands (0 API tokens, strictly below EMERGENCY_STOP)
        val drivingCmd = DrivingModePolicy.parseLayer0ArabicCommand(text)
        if (drivingCmd != DrivingVoiceCommand.NONE) {
            return when (drivingCmd) {
                DrivingVoiceCommand.ACTIVATE_CAR -> {
                    DrivingModeController.start(context, DrivingProfile.CAR)
                    CommandResponse("🚗 تم تفعيل وضع السيارة الذكي (أزرار كبيرة + قراءة صوتية آمنة).")
                }
                DrivingVoiceCommand.ACTIVATE_BIKE -> {
                    DrivingModeController.start(context, DrivingProfile.BIKE)
                    CommandResponse("🚲 تم تفعيل وضع السيكل/الدراجة (صوتي فقط بدون نوافذ عائمة حفاظاً على سلامتك).")
                }
                DrivingVoiceCommand.DEACTIVATE -> {
                    DrivingModeController.stop(context, reason = "voice_cmd")
                    CommandResponse("✅ تم إيقاف وضع القيادة والعودة للوضع العادي.")
                }
                DrivingVoiceCommand.BIKE_QUICK_STATUS -> {
                    CommandResponse("🚲 رسالة الحالة السريعة جاهزة: «${DrivingModePolicy.DEFAULT_BIKE_QUICK_STATUS}»")
                }
                DrivingVoiceCommand.READ_UNREAD -> {
                    showUnhandledInbox(context, null)
                }
                DrivingVoiceCommand.NONE -> CommandResponse("")
            }
        }

        // 0.14) P4 Group Categories
        if (routeLayer == CommandGrammarPrecedence.RouteLayer.P4_GROUP_CATEGORIES) {
            return CommandResponse("تصنيفات القروبات جاهزة (الافتراضي: ${GroupCategoryEngine.DEFAULT_CATEGORY}). يمكنك الفلترة أثناء إعداد الحملة.")
        }

        // 0.16) P1 WorkVault & AI Consent Gate (ZERO logUserTrajectory for private/vault commands!)
        if (routeLayer == CommandGrammarPrecedence.RouteLayer.P1_WORK_VAULT) {
            if (hasAnyNormKeyword(norm, listOf("اغلق اذن الذكاء", "الغ اذن الذكاء", "revoke ai consent"))) {
                GlobalAiConsentGate.instance.revoke()
                return CommandResponse("🔒 تم إغلاق إذن الذكاء الاصطناعي فوراً. لن تُرسل أي بيانات سحابية.")
            }
            return CommandResponse("🔐 خزنة العمل محمية محلياً ولا تُسجَّل أوامرها في سجل التعلم أو الذكاء السحابي.")
        }

        // 0.2) Layer-0 Live Voice & AI Cursor Controls
        val isInterrogative = norm.startsWith("كيف ") || norm.startsWith("ليش ") || norm.startsWith("لماذا ") ||
            norm.startsWith("ايش ") || norm.startsWith("وش ") || norm.startsWith("ما هو ") || norm.startsWith("هل ") ||
            norm.split(" ").count { it.isNotBlank() } > 7
        if (!isInterrogative && hasAnyNormKeyword(norm, listOf("شغل البث الحي", "افتح البث الحي", "ابدا البث الحي", "ابدأ البث الحي", "start live"))) {
            return CommandResponse("🔴 جاري تشغيل البث الحي...", uiAction = "START_LIVE")
        }
        if (hasAnyNormKeyword(norm, listOf("اقفل البث الحي", "اوقف البث الحي", "وقف البث الحي", "stop live"))) {
            return CommandResponse("تم إيقاف البث الحي.", uiAction = "STOP_LIVE")
        }
        if (hasAnyNormKeyword(norm, listOf("اخف المؤشر", "اخفاء المؤشر", "عطل المؤشر", "اوقف المؤشر", "hide cursor"))) {
            SecureVault.setCursorOverlayEnabled(context, false)
            AiCursorOverlay.syncFromVault(context)
            return CommandResponse("تم إخفاء المؤشر العائم ✅")
        }
        if (hasAnyNormKeyword(norm, listOf("اظهر المؤشر", "اظهار المؤشر", "فعل المؤشر", "شغل المؤشر", "show cursor"))) {
            SecureVault.setCursorOverlayEnabled(context, true)
            AiCursorOverlay.syncFromVault(context)
            return CommandResponse("تم تفعيل المؤشر العائم ✅")
        }
        if (hasAnyNormKeyword(norm, listOf("مؤشر سريع", "المؤشر السريع", "fast cursor"))) {
            SecureVault.setCursorFastMode(context, true)
            AiCursorOverlay.syncFromVault(context)
            return CommandResponse("تم تفعيل الوضع السريع للمؤشر العائم (120ms) ⚡")
        }
        if (hasAnyNormKeyword(norm, listOf("مؤشر عادي", "المؤشر العادي", "normal cursor"))) {
            SecureVault.setCursorFastMode(context, false)
            AiCursorOverlay.syncFromVault(context)
            return CommandResponse("تم إعادة المؤشر العائم للسرعة الطبيعية السلسة ✅")
        }
        if (hasAnyNormKeyword(norm, listOf("حول عاداتي لمهارات", "حول انماطي لمهارات", "ترقية العادات", "promote patterns"))) {
            return CommandResponse(PatternEngine.promoteTopPatternsToPlaybooks(context))
        }

        // 0.4) Per-App JSON Skill Recorder & Store ("علم جارفيس ...", "جرب ملف مهارة", "مهارات التطبيقات", "احفظ المهارة")
        if (hasAnyNormKeyword(norm, listOf("مهارات التطبيقات", "قائمة المهارات", "app skills"))) {
            val skills = AppSkillStore.listAllSkills(context)
            if (skills.isEmpty()) {
                return CommandResponse("لا توجد مهارات تطبيقات محفوظة بعد. قل: «علّم جارفيس علي بابا» للبدء.")
            }
            val lines = skills.joinToString("\n") { sk ->
                val badge = when (sk.state) {
                    AppSkillStore.SkillState.VERIFIED -> "✅ معتمدة"
                    AppSkillStore.SkillState.DRY_RUN -> "🧪 مجرّبة"
                    AppSkillStore.SkillState.DRAFT -> "📝 مسودة"
                }
                "• ${sk.displayNameAr} [$badge] (${sk.steps.size} خطوات)"
            }
            return CommandResponse("مهارات التطبيقات (${skills.size}):\n$lines")
        }
        val latestDraftOrDisk = AppTeachRecorder.getLastDraft() ?: AppSkillStore.findLatestSkillByIdOrName(context, "")
        val isApproveAfterDryRun = latestDraftOrDisk?.state == AppSkillStore.SkillState.DRY_RUN &&
            norm in listOf(TextNorm.key("موافق"), TextNorm.key("احفظ"), TextNorm.key("احفظها"), TextNorm.key("اعتماد"))
        if (isApproveAfterDryRun || hasAnyNormKeyword(norm, listOf("احفظ المهاره", "احفظ المهارة", "تثبيت المهاره", "save skill"))) {
            val draft = latestDraftOrDisk
                ?: return CommandResponse("لا توجد مهارة قيد التجربة حالياً. ابدأ بقول: «علّم جارفيس <اسم التطبيق>».")
            val promoted = AppSkillStore.promoteToVerified(context, draft.packageName, draft.id)
                ?: return CommandResponse("يجب تجربة المهارة (Dry-Run) أولاً قبل الحفظ النهائي. اضغط «تجربة» أو قل «جرّبها».")
            return CommandResponse("تم اعتماد وحفظ مهارة «${promoted.displayNameAr}» نهائياً ✅")
        }
        if (hasAnyNormKeyword(
                norm,
                listOf(
                    "جرب ملف مهاره", "جرب ملف مهارة", "تجربة هذا الملف", "تجربه هذا الملف",
                    "تجربة المهارة", "تجربه المهاره", "جربها", "جرب المهاره", "جرب المهارة",
                    "شغل التجربه", "شغل التجربة", "test skill"
                )
            )
        ) {
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
                ?: return CommandResponse("فعّل إذن الحماية (Accessibility) أولاً لتجربة المهارة على الشاشة.")
            val jsonIdx = text.indexOf('{')
            val skill = if (jsonIdx >= 0) {
                AppSkillStore.importSkillJson(context, text.substring(jsonIdx))
                    ?: return CommandResponse("ملف JSON غير صالح أو ناقص (تأكد من packageName و intentKey و steps).")
            } else {
                AppTeachRecorder.getLastDraft() ?: AppSkillStore.findLatestSkillByIdOrName(context, "")
                    ?: return CommandResponse("لا يوجد ملف مهارة محفوظ للتجربة. الصق JSON بعد «تجربة هذا الملف» أو سجّل مهارة بـ «علّم جارفيس».")
            }
            AppTeachRecorder.runGuidedDryRun(context, svc, skill)
            return CommandResponse("🧪 بدأت التجربة المرئية لـ «${skill.displayNameAr}» (${skill.steps.size} خطوات) — تابع الشريط العائم ووافق للحفظ النهائي.")
        }
        if (norm == TextNorm.key("علم جارفيس") || norm == TextNorm.key("درب جارفيس")) {
            return CommandResponse("حدد اسم التطبيق بعد الأمر، مثال: «علّم جارفيس علي بابا» أو «علّم جارفيس واتساب».")
        }
        extractAfterNormalizedPrefix(text, listOf("علم جارفيس ", "علّم جارفيس ", "درب جارفيس ", "teach jarvis "))?.let { target ->
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
                ?: return CommandResponse("فعّل إذن الحماية (Accessibility) أولاً لبدء وضع التعليم.")
            val cleanTarget = target.trim()
            val match = if (cleanTarget.isNotEmpty()) AppLauncherHelper.resolveApp(context, cleanTarget) else null
            val pkg = match?.packageName ?: ActionEngine.getForegroundContext(context).packageName
            val label = match?.displayLabel ?: cleanTarget.ifEmpty { AppLauncherHelper.labelForPackage(context, pkg) }
            if (pkg.isBlank() || pkg == context.packageName) {
                return CommandResponse("حدد اسم التطبيق بعد الأمر، مثال: «علّم جارفيس علي بابا» أو «علّم جارفيس واتساب».")
            }
            val intentKey = if (pkg.contains("whatsapp")) "wa_status" else "search"
            return CommandResponse(AppTeachRecorder.startTeaching(context, svc, pkg, label, intentKey))
        }

        // 0.44) Selector Profile Diff Approval ("اعتمد الخريطة", "ارفض الخريطة", "استيراد خريطة {...}")
        if (AppSelectorRegistry.hasPendingProposal() &&
            hasAnyNormKeyword(norm, listOf("اعتمد الخريطه", "اعتمد الخريطة", "موافق على الخريطه", "approve map"))
        ) {
            val approved = AppSelectorRegistry.approveProposal(context)
                ?: return CommandResponse("لا توجد خريطة معرّفات بانتظار الاعتماد.")
            return CommandResponse("✅ تم اعتماد وحفظ معرّفات «${approved.appLabel}» (${approved.slots.size} خانات، الإصدار v${approved.version}) نهائياً.")
        }
        if (AppSelectorRegistry.hasPendingProposal() &&
            hasAnyNormKeyword(norm, listOf("ارفض الخريطه", "ارفض الخريطة", "الغاء الخريطه", "reject map"))
        ) {
            AppSelectorRegistry.rejectProposal(context)
            return CommandResponse("تم رفض التحديث المقترح والإبقاء على المعرّفات السابقة دون تغيير.")
        }
        if (hasAnyNormKeyword(norm, listOf("استيراد خريطه", "استيراد خريطة", "import map")) && text.contains('{')) {
            val jsonStr = text.substring(text.indexOf('{'))
            val existing = runCatching {
                val pkg = org.json.JSONObject(jsonStr).optString("packageName", "").trim()
                if (pkg.isNotEmpty()) AppSelectorRegistry.getProfile(context, pkg) else null
            }.getOrNull()
            val prop = AppSelectorRegistry.proposeProfileFromUiMap(jsonStr, existing)
                ?: return CommandResponse("ملف خريطة التطبيق غير صالح (تأكد من schema = jarvis_app_ui_map_v1).")
            AppSelectorRegistry.stageProposal(context, prop)
            val changed = prop.diffs.count { it.changeType != "UNCHANGED" }
            return CommandResponse(
                "🔍 تم تحليل خريطة «${prop.appLabel}» (${prop.sourceScreenCount} شاشات): اكتشفنا ${prop.diffs.size} خانة ($changed جديدة/معدّلة، حُجبت ${prop.blockedCount} أزرار حساسة). قل «اعتمد الخريطة» للحفظ أو «ارفض الخريطة» للإلغاء."
            )
        }

        // 0.45) Guided App UI Mapper ("امسح تطبيق ...", "التقط الشاشة", "تصدير خريطة التطبيق", "اوقف المسح")
        if (hasAnyNormKeyword(norm, listOf("اوقف المسح", "أوقف المسح", "اغلق المسح", "stop map"))) {
            return CommandResponse(AppUiMapper.stopSession(context))
        }
        if (hasAnyNormKeyword(norm, listOf("تصدير خريطه", "تصدير خريطة", "صدر الخريطه", "export map"))) {
            val (_, msg) = AppUiMapper.exportSession(context)
            return CommandResponse(msg)
        }
        if (hasAnyNormKeyword(norm, listOf("التقط الشاشه", "التقط الشاشة", "مسح الشاشه", "مسح الشاشة", "capture screen"))) {
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
                ?: return CommandResponse("فعّل إذن الحماية (Accessibility) أولاً لالتقاط الشاشة.")
            val (_, msg) = AppUiMapper.captureCurrentScreen(context, svc)
            return CommandResponse(msg)
        }
        extractAfterNormalizedPrefix(text, listOf("امسح تطبيق ", "مسح تطبيق ", "افحص تطبيق ", "map app "))?.let { target ->
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
                ?: return CommandResponse("فعّل إذن الحماية (Accessibility) أولاً لبدء جلسة المسح.")
            val cleanTarget = target.trim()
            val match = if (cleanTarget.isNotEmpty()) AppLauncherHelper.resolveApp(context, cleanTarget) else null
            val pkg = match?.packageName ?: ActionEngine.getForegroundContext(context).packageName
            val label = match?.displayLabel ?: cleanTarget.ifEmpty { AppLauncherHelper.labelForPackage(context, pkg) }
            if (pkg.isBlank() || pkg == context.packageName) {
                return CommandResponse("حدد اسم التطبيق بعد الأمر، مثال: «امسح تطبيق واتساب» أو «امسح تطبيق علي بابا».")
            }
            return CommandResponse(AppUiMapper.startSession(context, svc, pkg, label))
        }

        // 0.46) Dynamic Page-by-Page App Reset & Manual Page Labeling (v2.7.0)
        AppPageMapEngine.parseResetCommand(text)?.let { resetCmd ->
            return when (resetCmd) {
                is AppPageMapEngine.ResetCommand.ResetAll ->
                    CommandResponse(AppPageMapEngine.resetAllApps(context))
                is AppPageMapEngine.ResetCommand.ResetSingle -> {
                    val match = AppLauncherHelper.resolveApp(context, resetCmd.appQuery)
                    val pkg = match?.packageName ?: AppLauncherHelper.resolveKnownPackage(resetCmd.appQuery).orEmpty()
                    val label = match?.displayLabel ?: resetCmd.appQuery
                    if (pkg.isBlank()) {
                        CommandResponse("لم أتعرف على تطبيق «${resetCmd.appQuery}» لتصفيره. مثال: «صفر تطبيق علي بابا» أو «صفر جميع التطبيقات».")
                    } else {
                        CommandResponse(AppPageMapEngine.resetApp(context, pkg, label))
                    }
                }
            }
        }
        AppPageMapEngine.parseManualPageLabelCommand(text)?.let { manualKind ->
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
            val (pkg, cls) = AppPageMapEngine.scanCurrentScreenAndRecord(context, svc, manualOverride = manualKind)
            val appLabel = if (pkg.isBlank()) "التطبيق الحالي" else AppLauncherHelper.labelForPackage(context, pkg)
            return if (cls != null) {
                CommandResponse("تم حفظ الصفحة الحالية في «$appLabel» كـ «${manualKind.labelAr}» ✅ (توقيع: ${cls.signatureKey}).")
            } else {
                CommandResponse("تأكد أن التطبيق مفتوح في الواجهة أو افتح تبويب الأدوات -> «تحديد الصفحة» لحفظ «${manualKind.labelAr}».")
            }
        }
        if (AppPageMapEngine.isCalibratePageTrigger(text)) {
            val svc = ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService
            val (pkg, cls) = AppPageMapEngine.scanCurrentScreenAndRecord(context, svc)
            return if (cls != null && cls.kind != AppPageMapEngine.AppPageKind.UNKNOWN) {
                CommandResponse("تعرّفت على الصفحة الحالية: «${cls.kind.labelAr}» ✅ وتم حفظ خريطتها (${cls.detectedSlots.size} عنصر).")
            } else {
                val appLabel = if (pkg.isBlank()) "هذا التطبيق" else AppLauncherHelper.labelForPackage(context, pkg)
                CommandResponse(AppPageMapEngine.buildUnknownPromptAr(appLabel))
            }
        }

        // 0.5) JSON Playbooks trigger match
        PlaybookEngine.tryRunMatchingPlaybook(context, norm)?.let { return it }
        if (hasAnyNormKeyword(norm, listOf("البلاي بوكس", "playbooks", "قائمة الروتين"))) {
            PlaybookEngine.seedDefaultPlaybooksIfEmpty(context)
            val list = db.getAllPlaybooks()
            return CommandResponse(
                if (list.isEmpty()) "لا توجد Playbooks بعد."
                else "قائمة Playbooks (${list.size}):\n" + list.joinToString("\n") { "• «${it.name}» — قل: «${it.triggerPhrase}»" }
            )
        }

        val startsWithExplicitAction = listOf(
            "اتصل", "دق ", "رن ", "تواصل ", "ارسل", "راسل", "قول ", "بلغ ", "خبر ", "افتح", "open ", "call ", "send "
        ).any { norm.startsWith(TextNorm.key(it)) }

        // 1) Status / Battery / Thermal (skipped when user starts with an explicit action verb)
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("حرارة", "بطارية", "حالة الجوال", "حالته", "status"))) {
            val h = SystemHealthGuard.check(context)
            db.logUserTrajectory(text, "DEVICE_STATUS", "{}", true)
            return CommandResponse(
                "البطارية: ${h.batteryPct}% (شحن=${h.charging}) • الحرارة: ${"%.1f".format(Locale.US, h.tempC)}°C • Thermal: ${h.thermalStatus}\n" +
                    "الحماية: ${h.reason}\n" +
                    "الذاكرة: ${db.memoryCount()} سجل • غير متعامل معها: ${db.unhandledCount()} رسالة."
            )
        }

        // 2) Save memory: "تذكر ..." / "احفظ ..." / "أحفظ ..."
        extractAfterNormalizedPrefix(text, listOf("تذكر ", "احفظ ", "remember ", "save "))?.let { payload ->
            val cleanPayload = payload.trim()
            if (cleanPayload.isEmpty()) return CommandResponse("اكتب النص الذي تريد حفظه بعد الأمر.")
            if (cleanPayload.length > 8000) return CommandResponse("النص طويل جدًا؛ الحد الأقصى 8000 حرف للحفظ المحلي.")
            val id = try {
                db.addMemory(cleanPayload)
            } catch (_: Throwable) {
                return CommandResponse("تعذّر حفظ القرار في الذاكرة المحلية؛ لم أتمكن من تأكيد الحفظ.")
            }
            val verified = runCatching { id > 0L && db.memoryById(id)?.content == cleanPayload }.getOrDefault(false)
            if (!verified) return CommandResponse("لم أتمكن من تأكيد الحفظ في الذاكرة المحلية؛ راجع الذاكرة قبل تكرار الأمر.")
            runCatching { db.logAudit("USER", "SAVE_MEMORY", "memories", "LOCAL", "EXECUTE", "id=$id") }
            runCatching { db.logUserTrajectory(text, "SAVE_MEMORY", "{}", true) }
            return CommandResponse("تم الحفظ في الذاكرة المحلية ✅ (#$id)\n«$cleanPayload»")
        }

        // 3) Search memory: "ابحث في الذاكرة عن ..." or "ابحث عن ..."
        extractAfterNormalizedPrefix(text, listOf("ابحث في الذاكره عن ", "ابحث بالذاكره عن ", "فتش في الذاكره عن "))?.let { q ->
            if (q.isBlank()) return CommandResponse("اكتب الكلمة التي تريد البحث عنها في الذاكرة.")
            return CommandResponse(db.searchMemoriesAndInbox(q))
        }
        extractAfterNormalizedPrefix(text, listOf("ابحث عن ", "ابحث ", "search "))?.let { q ->
            if (q.isEmpty()) return CommandResponse("اكتب الكلمة التي تريد البحث عنها في الذاكرة.")
            val hits = try {
                db.searchMemories(q)
            } catch (_: Throwable) {
                return CommandResponse("تعذّر البحث في الذاكرة المحلية حاليًا.")
            }
            runCatching { db.logUserTrajectory(text, "SEARCH_MEMORY", "{}", true) }
            if (hits.isEmpty()) return CommandResponse("ما لقيت نتائج في الذاكرة عن «$q».")
            val lines = hits.take(8).joinToString("\n") { "• ${it.content}" }
            return CommandResponse("نتائج البحث (${hits.size}):\n$lines")
        }

        // 3.3) WhatsApp Group Exclusion & Whitelist Commands
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("القروبات المستبعدة", "المجموعات المستبعدة", "المستبعدة"))) {
            val disabled = db.getDisabledWaGroups(null)
            if (disabled.isEmpty()) {
                return CommandResponse("لا توجد قروبات مستبعدة حالياً (جميع القروبات المسحوبة مفعّلة).")
            }
            val lines = disabled.take(35).joinToString("\n") { "• [${it.accountProfile}] ${it.groupName}" }
            val extra = if (disabled.size > 35) "\n... و${disabled.size - 35} قروب آخر." else ""
            return CommandResponse("القروبات المستبعدة حالياً (${disabled.size}):\n$lines$extra")
        }
        extractAfterNormalizedPrefix(text, listOf("استبعد اي قروب فيه كلمه ", "استبعد اي قروب فيه ", "استبعد قروبات ", "استبعد قروب ", "استبعد "))?.let { kw ->
            if (kw.length >= 2) {
                db.addExcludeKeyword(kw)
                val (count, names) = db.setWaGroupsEnabledByKeyword(kw, false, null)
                val preview = names.take(8).joinToString("، ")
                val extra = if (names.size > 8) " ..." else ""
                return CommandResponse("تم حفظ قاعدة الاستبعاد الدائمة «$kw» ✅\nاستُبعد فوراً: $count قروب${if (count > 0) " ($preview$extra)" else ""}.")
            }
        }
        extractAfterNormalizedPrefix(text, listOf("فعل قروب ", "تفعيل قروب ", "ارجع قروب "))?.let { kw ->
            if (kw.length >= 2) {
                val (count, names) = db.setWaGroupsEnabledByKeyword(kw, true, null)
                return CommandResponse(
                    if (count > 0) "تم إعادة تفعيل $count قروب مطابق لـ «$kw» ✅ (${names.take(6).joinToString("، ")})"
                    else "لا توجد قروبات مستبعدة تطابق «$kw»."
                )
            }
        }

        // 3.4) Mark single sender's inbox messages as handled: "تصفير رسائل [اسم]"
        extractAfterNormalizedPrefix(text, listOf("تصفير رسائل ", "تصفير رسايل ", "تعليم رسائل "))?.let { sender ->
            if (sender.isNotEmpty()) {
                val cleared = db.markInboxHandledBySender(sender)
                db.logAudit("USER", "MARK_SENDER_HANDLED", sender, "LOCAL", "EXECUTE", "count=$cleared")
                return CommandResponse(
                    if (cleared > 0) "تم تعليم $cleared رسالة من «$sender» كمُعالَجة داخل جارفيس ✅"
                    else "لا توجد رسائل غير متعامل معها باسم «$sender»."
                )
            }
        }

        // 3.7) Quick Reminders, Pending Replies, Daily Digest, Quiet Hours
        SchedulerManager.parseQuickReminder(text)?.let { (atMs, title) ->
            val scheduled = runCatching {
                SchedulerManager.scheduleReminderWithResult(context, title, atMs, text)
            }.getOrElse {
                return CommandResponse("تعذر تأكيد جدولة التذكير. راجع قائمة التذكيرات قبل إعادة المحاولة.")
            }
            runCatching { db.logUserTrajectory(text, "SCHEDULE_REMINDER", "{}", true) }
            return CommandResponse("تم جدولة التذكير ✅ (#${scheduled.id})\n«$title»\nالموعد: ${SchedulerManager.formatTriggerTime(scheduled.triggerAtMs)}")
        }
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("من ينتظر ردي", "الردود المعلقة", "ينتظر ردي", "pending replies"))) {
            val items = db.getPendingReplies(limit = 12)
            db.logUserTrajectory(text, "PENDING_REPLIES", "{}", true)
            if (items.isEmpty()) {
                return CommandResponse("لا توجد محادثات شخصية تنتظر ردك حالياً (تم استبعاد قنوات ~ الإعلانية) ✅")
            }
            val lines = items.joinToString("\n") { item ->
                val space = if (JarvisNotificationService.isTwinHandle(item.userHandle)) "Twin" else "أساسي"
                "• [${formatTime(Date(item.oldestMs))} | $space] ${item.senderRaw} (${item.count}): ${item.lastText.take(80)}"
            }
            return CommandResponse("الأقدم انتظاراً لردك (${items.size}):\n$lines")
        }
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("ملخص اليوم", "الملخص اليومي", "daily digest"))) {
            db.logUserTrajectory(text, "DAILY_DIGEST", "{}", true)
            return CommandResponse(DailyDigest.buildReport(context))
        }
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("التذكيرات", "مواعيدي", "المهام المجدولة", "reminders"))) {
            val tasks = db.getPendingScheduledTasks()
            return CommandResponse(
                if (tasks.isEmpty()) "لا توجد تذكيرات مجدولة حالياً."
                else "التذكيرات المجدولة (${tasks.size}):\n" + tasks.joinToString("\n") { t ->
                    "• #${t.id} [${SchedulerManager.formatTriggerTime(t.triggerAtMs)}] ${t.title}"
                }
            )
        }
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("ساعات الهدوء", "quiet hours"))) {
            return CommandResponse("حالة ساعات الهدوء: ${QuietHours.describe(context)}")
        }

        // 3.6) Audit log viewer, auto-prune, and clear short-term Gemini chat memory
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("سجل القرارات", "audit"))) {
            val logs = db.getRecentAuditLogs(20)
            return CommandResponse(
                if (logs.isEmpty()) "سجل القرارات فارغ حالياً."
                else "آخر القرارات (${logs.size}):\n" + logs.joinToString("\n") { "• $it" }
            )
        }
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("تنظيف الصندوق", "clean inbox"))) {
            val removed = db.pruneOldHandledInbox(30)
            return CommandResponse("تم تنظيف الرسائل المُعالَجة الأقدم من 30 يوماً ✅ (محذوفة: $removed)")
        }
        if (!startsWithExplicitAction && !isInterrogative && hasAnyNormKeyword(norm, listOf("امسح المحادثة", "clear chat"))) {
            GeminiClient.clearChatHistory()
            return CommandResponse("تم مسح ذاكرة المحادثة المؤقتة لـ Gemini ✅")
        }

        // 3.5) Adaptive Learning PatternEngine suggestions
        if (!startsWithExplicitAction && hasAnyNormKeyword(norm, listOf("اقتراحاتي", "قواعدي", "انماطي", "patterns"))) {
            db.logUserTrajectory(text, "VIEW_PATTERNS", "{}", true)
            return CommandResponse(PatternEngine.formatSuggestionsReport(context))
        }

        // 4) Silent WhatsApp Inbox raw dump ONLY for explicit short commands.
        val exactRawInboxCmds = setOf(
            "رسائل", "الرسائل", "رسائل غير مقروءة", "الرسائل غير المقروءة",
            "غير مقروءة", "عرض الرسائل", "inbox", "unread"
        ).map { TextNorm.key(it) }.toSet()
        val isExplicitInboxDump = norm in exactRawInboxCmds ||
            (norm.startsWith(TextNorm.key("رسائل من ")) || norm.startsWith(TextNorm.key("الرسائل من ")))
        if (isExplicitInboxDump) {
            val senderFilter = extractSenderFilter(text)
            db.logUserTrajectory(text, "INBOX_READ", "{}", true)
            return showUnhandledInbox(context, senderFilter)
        }

        // 5) Layer-0 App Launcher (0 tokens) for "افتح <app>" unless explicitly chat/محادثة
        val isExplicitChatCmd = norm.startsWith(TextNorm.key("افتح محادثه ")) || norm.startsWith(TextNorm.key("افتح شات "))
        if (!isExplicitChatCmd) {
            extractAfterNormalizedPrefix(text, listOf("افتح لي تطبيق ", "افتح تطبيق ", "افتح لي ", "افتح ", "open "))?.let { appQuery ->
                val appMatch = AppLauncherHelper.resolveApp(context, appQuery)
                if (appMatch != null && AppLauncherHelper.launchApp(context, appMatch)) {
                    db.logAudit("USER", "OPEN_APP", appMatch.packageName, "LOCAL", "EXECUTE", appMatch.displayLabel)
                    db.logUserTrajectory(text, "OPEN_APP", "{}", true)
                    return CommandResponse("تم فتح ${appMatch.displayLabel} ✅")
                }
            }
        }

        // 5b) Open chat by alias OR VIP OR Phone Contacts
        extractAfterNormalizedPrefix(text, listOf("افتح محادثه ", "افتح شات ", "افتح ", "open "))?.let { query ->
            val lookup = PhoneContactsHelper.resolvePhone(context, query)
            if (lookup is ContactLookupResult.Found) {
                val opened = tryOpenWhatsApp(context, lookup.phone)
                db.logAudit("USER", "OPEN_CHAT", lookup.displayName, "LOCAL", "EXECUTE", "src=${lookup.source},opened=$opened")
                db.logUserTrajectory(text, "OPEN_CHAT", "{}", true)
                return if (opened) {
                    CommandResponse("تم فتح محادثة «${lookup.displayName}» (${lookup.source}) ✅")
                } else {
                    CommandResponse("تعذّر فتح واتساب للرقم ${lookup.phone}.")
                }
            }
            if (lookup is ContactLookupResult.Ambiguous) {
                val opts = lookup.candidates.joinToString("\n") { "• ${it.first} (${it.second})" }
                return CommandResponse("فيه أكثر من جهة تطابق «$query» — حدد الاسم بدقة:\n$opts")
            }

            val resolver = AliasResolver(db.getAllJarvisContacts(), db.getAllAliasMap())
            val resolution = resolver.resolve(query)
            val req = Request(
                action = "OPEN_CHAT",
                origin = Origin.USER,
                target = resolution,
                payload = query,
                modelConfidence = 1.0
            )
            val health = SystemHealthGuard.check(context)
            val decision = PolicyGate.decide(req, DeviceState(healthOk = health.ok, killSwitch = false), null, System.currentTimeMillis())
            return when (decision) {
                is Decision.Execute -> {
                    val contact = (resolution as Resolution.Unique).contact
                    val phone = db.getContactPhone(contact.id)
                    val opened = tryOpenWhatsApp(context, phone)
                    db.logAudit("USER", "OPEN_CHAT", contact.displayName, "LOCAL", "EXECUTE", "opened=$opened")
                    db.logUserTrajectory(text, "OPEN_CHAT", "{}", true)
                    if (opened) CommandResponse("تم فتح محادثة «${contact.displayName}» ✅")
                    else CommandResponse("تم التعرف على «${contact.displayName}» لكن بدون رقم هاتف محفوظ.")
                }
                is Decision.AskWho -> {
                    if (decision.candidates.isEmpty()) {
                        val hint = if (!PhoneContactsHelper.hasReadContactsPermission(context)) "\n(فعّل إذن جهات الاتصال من تبويب المهارات للبحث في سجل الهاتف تلقائياً)." else ""
                        CommandResponse("ما لقيت جهة مطابقة لـ «$query».$hint")
                    } else {
                        val opts = decision.candidates.joinToString("\n") { "• ${it.displayName}" }
                        CommandResponse("فيه أكثر من جهة تطابق «$query» — حدد أي واحد تقصد:\n$opts")
                    }
                }
                is Decision.Confirm -> {
                    val approval = Approval(decision.token, System.currentTimeMillis() + 60_000L)
                    CommandResponse("يحتاج تأكيدًا قبل الفتح: «$query»", PendingApproval(req, approval, "تأكيد فتح: $query"))
                }
                is Decision.Refuse -> CommandResponse("تم إيقاف الأمر (${decision.reason}).")
            }
        }

        // 5.3) MEM-03: Forget entity ('انسَ <اسم>') & Explain ('ليش تعرف <اسم>')
        extractAfterNormalizedPrefix(text, listOf("انسي ", "انس ", "احذف ذاكره ", "forget "))?.let { target ->
            return CommandResponse(db.forgetEntityByName(target))
        }
        extractAfterNormalizedPrefix(text, listOf("ليش تعرف ", "ماذا تعرف عن ", "ايش تعرف عن "))?.let { target ->
            return CommandResponse(db.explainEntity(target))
        }

        // 5.5) Dual-SIM Smart Calling (SIM 1 / SIM 2 / Carrier Name) + Phone Contacts + Interactive Alias Learning
        extractAfterNormalizedPrefix(text, listOf("اتصل علي ", "اتصل ع ", "اتصل ب ", "اتصل ", "اتصال علي ", "اتصال ع ", "اتصال ب ", "اتصال ", "دق علي ", "دق ع ", "رن علي ", "رن ع ", "كلم ", "call "))?.let { rawTail ->
            val parsedCall = parseCallTargetAndSim(rawTail)
            val targetClean = parsedCall.targetName
            val simSlot = parsedCall.simSlot
            val carrierHint = parsedCall.carrierHint

            val directPhone = extractDirectPhoneNumber(targetClean)
            if (directPhone != null) {
                db.logUserTrajectory(text, "DUAL_SIM_CALL", "{}", true)
                return CommandResponse(DualSimCallManager.placeCall(context, directPhone, simSlot, carrierHint))
            }

            return when (val lookup = PhoneContactsHelper.resolvePhone(context, targetClean)) {
                is ContactLookupResult.Found -> {
                    db.logUserTrajectory(text, "DUAL_SIM_CALL", "{}", true)
                    val msg = DualSimCallManager.placeCall(context, lookup.phone, simSlot, carrierHint)
                    CommandResponse("تم العثور على «${lookup.displayName}» (${lookup.source})\n$msg")
                }
                is ContactLookupResult.Ambiguous -> {
                    val cands = lookup.candidates.joinToString("\n") { "• ${it.first} (${it.second})" }
                    CommandResponse("الاسم «$targetClean» يطابق أكثر من جهة — حدد الاسم بدقة:\n$cands")
                }
                is ContactLookupResult.NotFound -> {
                    pendingAliasQuery = targetClean
                    pendingAliasExpiresAtMs = System.currentTimeMillis() + PENDING_ALIAS_TTL_MS
                    pendingCallSimSlot = simSlot
                    pendingCallCarrierHint = carrierHint
                    val permHint = if (!PhoneContactsHelper.hasReadContactsPermission(context)) {
                        "\n(تلميح: اضغط «تفعيل إذن الهاتف وجهات الاتصال» في تبويب المهارات ليقرأ جارفيس أسماء هاتفك تلقائياً)."
                    } else ""
                    CommandResponse("ما لقيت «$targetClean» في الألقاب أو جهات الاتصال — اكتب رقمه خلال دقيقة (مثال: 771234567) لأحفظه تلقائياً وأتصل به:$permHint")
                }
            }
        }

        // 6) Explicit WhatsApp Send (PolicyGate + VIP Direct-Send + Hamza/Voice-proof parser)
        if (cmdNorm.startsWith("ارسل ") || cmdNorm.startsWith("راسل ") || cmdNorm.startsWith("رسل ") ||
            cmdNorm.startsWith("بلغ ") || cmdNorm.startsWith("خبر ") || cmdNorm.startsWith("send ")) {
            val parsed = parseSendCommand(text)
            val rawTarget = parsed?.first ?: ""
            val msgBody = parsed?.second ?: text

            val resolvedLookup = if (rawTarget.isNotEmpty()) PhoneContactsHelper.resolvePhone(context, rawTarget) else ContactLookupResult.NotFound
            val resolver = AliasResolver(db.getAllJarvisContacts(), db.getAllAliasMap())
            val resolvedAlias = if (rawTarget.isNotEmpty()) resolver.resolve(rawTarget) else Resolution.NotFound

            val finalContactName = when {
                resolvedLookup is ContactLookupResult.Found -> resolvedLookup.displayName
                resolvedAlias is Resolution.Unique -> resolvedAlias.contact.displayName
                else -> rawTarget.ifEmpty { "غير محدد" }
            }
            val policyTarget = when {
                resolvedLookup is ContactLookupResult.Ambiguous -> Resolution.Ambiguous(
                    resolvedLookup.candidates.map { Contact("phone", it.first) }
                )
                resolvedAlias is Resolution.Ambiguous && resolvedLookup !is ContactLookupResult.Found -> resolvedAlias
                else -> Resolution.Unique(Contact("wa", finalContactName))
            }

            val req = Request(
                action = "SEND_MESSAGE",
                origin = Origin.USER,
                target = policyTarget,
                payload = msgBody,
                modelConfidence = 1.0
            )
            val health = SystemHealthGuard.check(context, isUserInitiated = true)

            // VIP Direct-Send Whitelist: still gated by PolicyGate (killSwitch / health / origin) first!
            val preDecision = PolicyGate.decide(req, DeviceState(healthOk = health.ok, killSwitch = false), null, System.currentTimeMillis())
            if (preDecision is Decision.Confirm && req.origin == Origin.USER && policyTarget !is Resolution.Ambiguous && parsed != null &&
                (db.isVipTarget(finalContactName) || db.isVipTarget(rawTarget))
            ) {
                val remoteRes = JarvisNotificationService.replySilently(context, finalContactName, msgBody)
                if (remoteRes.ok) {
                    db.logAudit("USER", "VIP_SEND_MESSAGE", finalContactName, "EXTERNAL", "VIP_REMOTE_INPUT", msgBody.take(40))
                    db.logUserTrajectory(GeminiClient.redactIfNeeded(context, text), "SEND_MESSAGE", "{}", true)
                    return CommandResponse("إرسال VIP مباشر (Origin.USER) ✅\n${remoteRes.detail}")
                }
                return CommandResponse("لم يتم تأكيد إرسال VIP؛ لن أعيد المحاولة عبر مسار آخر تلقائيًا.\n${remoteRes.detail}")
            }

            val decision = preDecision
            return when (decision) {
                is Decision.Confirm -> {
                    val approval = Approval(decision.token, System.currentTimeMillis() + 60_000L)
                    db.logAudit("USER", "SEND_MESSAGE", finalContactName, "EXTERNAL", "CONFIRM", "awaiting SHA-256")
                    val shown = if (parsed != null) "المستلم: «$finalContactName»\nالنص: «$msgBody»"
                    else "الأمر: «$text»\n(استخدم الصيغة: «ارسل إلى الاسم: الرسالة» أو بالصوت: «ارسل لـ الاسم قوله ...»)"
                    CommandResponse(
                        message = "بوابة الأمان (PolicyGate) أوقفت الإرسال الخارجي حتى تؤكده يدويًا.\n$shown",
                        pending = PendingApproval(req, approval, "تأكيد إرسال إلى $finalContactName")
                    )
                }
                is Decision.AskWho -> {
                    val cands = decision.candidates.joinToString("، ") { it.displayName }
                    CommandResponse("الاسم «$rawTarget» يطابق أكثر من جهة: $cands. حدد الاسم بدقة.")
                }
                is Decision.Refuse -> CommandResponse("مرفوض بواسطة PolicyGate: ${decision.reason}")
                is Decision.Execute -> CommandResponse("جاهز للتنفيذ.")
            }
        }

        return null
    }

    fun handle(context: Context, rawInput: String): CommandResponse {
        return handleLocalOnly(context, rawInput)
            ?: CommandResponse("ما فهمت الأمر محليًا بعد. أضف مفتاح Gemini API بالأسفل للفهم الذكي، أو جرّب: «رسائل»، «تذكر ...»، «ابحث عن ...»، «افتح ...»، «حالة الجوال».")
    }

    fun confirmPending(context: Context, pending: PendingApproval): String {
        val db = JarvisDb.getInstance(context)
        val health = SystemHealthGuard.check(context, isUserInitiated = true)
        val nowMs = System.currentTimeMillis()
        pruneConsumedApprovals(nowMs)
        val decision = PolicyGate.decide(
            r = pending.request,
            d = DeviceState(healthOk = health.ok, killSwitch = false),
            approval = pending.approval,
            nowMs = nowMs,
            consumedTokens = consumedApprovalTokens.keys.toSet()
        )
        return when (decision) {
            is Decision.Execute -> {
                val prev = consumedApprovalTokens.putIfAbsent(pending.approval.token, pending.approval.expiresAtMs)
                if (prev != null && prev > nowMs) {
                    return "تم استخدام رمز التأكيد هذا مسبقاً — لن يُنفذ الأمر مرة أخرى."
                }
                val targetContact = (pending.request.target as? Resolution.Unique)?.contact
                val targetName = targetContact?.displayName.orEmpty()
                val msgBody = pending.request.payload
                when {
                    pending.request.action == "OPEN_CHAT" -> {
                        val lookupPhone = (PhoneContactsHelper.resolvePhone(context, targetName.ifBlank { msgBody }) as? ContactLookupResult.Found)?.phone
                        val dbPhone = targetContact?.id?.let { db.getContactPhone(it) }
                        val phone = lookupPhone?.takeIf { it.isNotBlank() } ?: dbPhone
                        val opened = tryOpenWhatsApp(context, phone)
                        db.logAudit("USER", "OPEN_CHAT", targetName.ifBlank { msgBody }, "EXTERNAL", "CONFIRMED_EXECUTE", "opened=$opened")
                        if (opened) "تم التحقق من بصمة SHA-256 ✅\nتم فتح محادثة «${targetName.ifBlank { msgBody }}»."
                        else "تم التحقق من بصمة SHA-256 ✅\nلكن لم أجد رقم هاتف محفوظاً لـ «${targetName.ifBlank { msgBody }}»."
                    }
                    pending.request.action == "SEND_MESSAGE" && targetName.isNotBlank() && targetName != "غير محدد" -> {
                        val res = JarvisNotificationService.replySilently(context, targetName, msgBody)
                        if (res.ok) {
                            db.logAudit("USER", "SEND_MESSAGE", targetName, "EXTERNAL", "SENT_REMOTE_INPUT", res.detail.take(120))
                            db.logUserTrajectory(GeminiClient.redactIfNeeded(context, "ارسل إلى $targetName: $msgBody"), "SEND_MESSAGE", "{}", true)
                            "تم التحقق من بصمة SHA-256 ✅\n${res.detail}"
                        } else {
                            db.logAudit("USER", "SEND_MESSAGE", targetName, "EXTERNAL", "REMOTE_INPUT_NOT_CONFIRMED", res.detail.take(120))
                            "لم يتم تأكيد الإرسال. لن أكرر الإرسال عبر مسار آخر تلقائيًا.\n${res.detail}"
                        }
                    }
                    else -> {
                        db.logAudit("USER", pending.request.action ?: "UNKNOWN", "confirmed", "EXTERNAL", "CONFIRMED_EXECUTE", "SHA-256 valid")
                        db.logUserTrajectory(pending.request.payload, pending.request.action ?: "UNKNOWN", "{}", true)
                        "تم التحقق من بصمة SHA-256 والموافقة ✅\n(استخدم الصيغة: «ارسل إلى الاسم: نص الرسالة» أو بالصوت: «ارسل لـ الاسم قوله ...»)."
                    }
                }
            }
            is Decision.Refuse -> {
                db.logAudit("USER", pending.request.action ?: "UNKNOWN", "confirmed", "EXTERNAL", "REFUSE", decision.reason)
                "تم الرفض: ${decision.reason}"
            }
            is Decision.Confirm -> "انتهت صلاحية التأكيد أو تغيّر النص — أعد المحاولة."
            is Decision.AskWho -> "الجهة غير واضحة — أعد تحديد المستلم."
        }
    }

    internal fun extractDirectPhoneNumber(raw: String): String? {
        val ascii = PhoneContactsHelper.toAsciiDigits(raw)
        val rx = Regex("(?:\\+|00)?\\d[\\d\\s\\-]{6,18}\\d")
        val m = rx.find(ascii) ?: return null
        val cleaned = m.value.filter { it.isDigit() || it == '+' }
        val digitsOnly = cleaned.filter { it.isDigit() }
        if (digitsOnly.length == 8 && (digitsOnly.startsWith("20") || digitsOnly.startsWith("19"))) return null
        return if (digitsOnly.length in 7..15) cleaned else null
    }

    internal data class ParsedCall(val targetName: String, val simSlot: Int?, val carrierHint: String?)

    internal fun parseCallForTest(rawTail: String): ParsedCall = parseCallTargetAndSim(rawTail)

    private fun parseCallTargetAndSim(rawTail: String): ParsedCall {
        val norm = PhoneContactsHelper.normalizeForCmd(rawTail)
        var working = norm
        var simSlot: Int? = null
        var carrierHint: String? = null

        val sim1Regex = Regex("(?:(?:من|علي|عبر|ب)\\s*)?(?:ب)?(?:ال)?(?:شريحه|خط|sim)\\s*(?:رقم\\s*)?(?:1|واحد|واحده|الاولي|الاول)(?:\\s|$)")
        val sim2Regex = Regex("(?:(?:من|علي|عبر|ب)\\s*)?(?:ب)?(?:ال)?(?:شريحه|خط|sim)\\s*(?:رقم\\s*)?(?:2|اثنين|اثنتين|اتنين|الثانيه|الثاني)(?:\\s|$)")
        val carrierRegex = Regex("(?:(?:من|علي|عبر|ب)\\s*)?(?:ب)?(?:ال)?(?:شريحه|خط)?\\s*(يمن موبايل|سبافون|yemen mobile|sabafon)(?:\\s|$)|(?:من|علي|عبر|ب|شريحه|خط)\\s+(you|يو|واي)(?:\\s|$)")

        sim1Regex.find(working)?.let { m ->
            simSlot = 1
            working = working.replace(m.value, " ").trim()
        }
        if (simSlot == null) {
            sim2Regex.find(working)?.let { m ->
                simSlot = 2
                working = working.replace(m.value, " ").trim()
            }
        }
        carrierRegex.find(working)?.let { m ->
            carrierHint = m.groupValues[1].ifBlank { m.groupValues.getOrNull(2).orEmpty() }.trim()
            working = working.replace(m.value, " ").trim()
        }

        val cleanedTarget = working
            .replace(Regex("\\s+"), " ")
            .removePrefix("ب ")
            .removePrefix("علي ")
            .trim()
        return ParsedCall(cleanedTarget.ifEmpty { rawTail.trim() }, simSlot, carrierHint)
    }

    /**
     * Hamza-proof & voice-friendly WhatsApp send parser:
     * - "ارسل إلى خيو: كيفك ي خيو"
     * - "ارسل لـ خيو قوله كيفك"
     * - "أرسل رسالة على احمد نصها السلام عليكم"
     */
    private fun parseSendCommand(raw: String): Pair<String, String>? {
        val tail = extractAfterNormalizedPrefix(
            raw,
            listOf(
                "ارسل رساله الي ", "ارسل رساله علي ", "ارسل رساله ل ",
                "ارسل الي ", "ارسل علي ", "ارسل ل ", "راسل ", "رسل ", "بلغ ", "خبر ", "send to "
            )
        )?.trim() ?: return null

        // 1) Explicit colon separator (: or ：)
        val colonIdx = tail.indexOf(':').takeIf { it >= 0 } ?: tail.indexOf('：')
        if (colonIdx > 0 && colonIdx < tail.length - 1) {
            val target = tail.substring(0, colonIdx).trim()
            val body = tail.substring(colonIdx + 1).trim()
            if (target.isNotEmpty() && body.isNotEmpty()) return target to body
        }

        // 2) Natural voice dictation separators (no colon needed!)
        val voiceSeps = listOf(" قوله ", " قل له ", " قل لها ", " قولها ", " نصها ", " رساله ", " ان ")
        val tailWords = tail.split(Regex("\\s+"))
        val normWords = tailWords.map { PhoneContactsHelper.normalizeForCmd(it) }
        for (sep in voiceSeps) {
            val sepTokens = sep.trim().split(" ")
            for (i in 1..(normWords.size - sepTokens.size - 1)) {
                var matched = true
                for (j in sepTokens.indices) {
                    if (normWords[i + j] != sepTokens[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) {
                    val target = tailWords.subList(0, i).joinToString(" ").trim()
                    val body = tailWords.subList(i + sepTokens.size, tailWords.size).joinToString(" ").trim()
                    if (target.isNotEmpty() && body.isNotEmpty()) return target to body
                }
            }
        }
        return null
    }

    private fun extractSenderFilter(raw: String): String? {
        val marker = "من "
        val idx = raw.indexOf(marker)
        if (idx < 0) return null
        val tail = raw.substring(idx + marker.length).trim()
        return if (tail.length >= 2) tail else null
    }

    private fun tryOpenWhatsApp(context: Context, phone: String?): Boolean {
        if (phone.isNullOrBlank()) return false
        val digits = PhoneContactsHelper.formatYemenWhatsAppDigits(phone)
        if (digits.length < 7) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
