package com.jarvis.os

import android.content.Context
import jarvis.core.TextNorm
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hands-Free Co-Pilot Loop (Skydive Mode) for JARVIS OS v2.1.0.
 * Strictly obeys: Act ONE step -> Inspect WhereAmI -> Report via Voice + Floating Pill -> WAIT for user!
 * Never clicks dangerous actions (buy/pay/delete/send) without explicit confirmation.
 */
object SkydiveEngine {

    enum class State { IDLE, ACTING, WAITING_USER, PAUSED_CONFIRM }

    private val worker = Executors.newSingleThreadExecutor()
    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var watchdogFuture: java.util.concurrent.ScheduledFuture<*>? = null
    private val cancelFlag = AtomicBoolean(false)

    @Volatile var state: State = State.IDLE
        private set
    @Volatile var currentAppPackage: String = ""
        private set
    @Volatile var lastReport: String = "وضع Skydive جاهز."
        private set
    @Volatile private var lastActivityMs: Long = 0L

    private const val SILENCE_TIMEOUT_MS = 45_000L

    private val dangerousKeywords = listOf(
        "شراء", "دفع", "تأكيد الطلب", "اتمام الطلب", "إتمام الطلب", "تحويل",
        "حذف", "إزالة", "مسح الكل", "إرسال", "ارسال",
        "buy now", "pay", "checkout", "confirm order", "place order",
        "delete", "remove account", "send message", "transfer"
    )

    fun isDangerousLabel(label: String): Boolean {
        val norm = TextNorm.key(label)
        val lower = label.lowercase()
        return dangerousKeywords.any { kw ->
            norm.contains(TextNorm.key(kw)) || lower.contains(kw.lowercase())
        }
    }

    fun isSessionActive(): Boolean = state != State.IDLE

    fun needsExternalForeground(step: ParsedStep): Boolean = when (step) {
        is ParsedStep.Search,
        is ParsedStep.TapText,
        is ParsedStep.TapFirstResult,
        is ParsedStep.Scroll,
        is ParsedStep.GoBack,
        is ParsedStep.ReadScreen -> true
        is ParsedStep.OpenApp,
        is ParsedStep.OpenAndSearch,
        is ParsedStep.WhereAmI,
        is ParsedStep.Stop,
        is ParsedStep.Unknown -> false
    }

    fun stopSession(context: Context? = null, reason: String = "تم إيقاف وضع Skydive.") {
        cancelFlag.set(true)
        watchdogFuture?.cancel(false)
        watchdogFuture = null
        state = State.IDLE
        currentAppPackage = ""
        lastReport = reason
        SkydiveOverlayPill.hide()
        AiCursorOverlay.hideNow()
        AutomationSupervisor.release("SKYDIVE")
        if (context != null) {
            JarvisTileService.requestSync(context)
            VoiceOutputManager.speakAlways(context, reason)
        }
    }

    sealed class ParsedStep {
        data class OpenApp(val appName: String) : ParsedStep()
        data class Search(val query: String, val openFirstResult: Boolean = false) : ParsedStep()
        data class OpenAndSearch(val appName: String, val query: String, val openFirstResult: Boolean = false) : ParsedStep()
        data class TapText(val targetText: String) : ParsedStep()
        object TapFirstResult : ParsedStep()
        data class Scroll(val direction: ActionEngine.ScrollDirection) : ParsedStep() {
            constructor(forward: Boolean) : this(
                if (forward) ActionEngine.ScrollDirection.DOWN else ActionEngine.ScrollDirection.UP
            )
            val forward: Boolean
                get() = direction == ActionEngine.ScrollDirection.DOWN || direction == ActionEngine.ScrollDirection.LEFT
        }
        object ReadScreen : ParsedStep()
        object GoBack : ParsedStep()
        object WhereAmI : ParsedStep()
        object Stop : ParsedStep()
        data class Unknown(val raw: String) : ParsedStep()
    }

    fun parseStep(rawInput: String): ParsedStep {
        val raw = rawInput.trim().replace(Regex("\\s+"), " ")
        val norm = PhoneContactsHelper.normalizeForCmd(raw)
        val words = norm.split(" ").filter { it.isNotEmpty() }

        // Never hijack JSON skill imports or teach/skill commands even if payload contains scroll/screen words
        val reservedSkillPhrases = listOf(
            "علم جارفيس", "درب جارفيس", "جرب ملف", "تجربه هذا الملف",
            "تجربه المهاره", "احفظ المهاره", "مهارات التطبيقات", "قائمه المهارات",
            "امسح تطبيق", "مسح الشاشه", "التقط الشاشه", "تصدير خريطه", "اوقف المسح"
        )
        if (raw.contains('{') || reservedSkillPhrases.any { norm.contains(it) }) {
            return ParsedStep.Unknown(raw)
        }

        if (norm in listOf("خلاص", "وقف", "اوقف", "توقف", "شكرا", "اقفل", "سكر", "طارئ", "طاري", "stop", "exit", "cancel")) {
            return ParsedStep.Stop
        }
        if (norm.contains("وين انت") || norm.contains("فين انت") || norm.contains("ايش قدامك") || norm.contains("ماهي الشاشه") || norm.contains("where am i")) {
            return ParsedStep.WhereAmI
        }
        if (norm.contains("اقرا الشاشه") || norm.contains("اقرأ الشاشة") || norm.contains("ايش مكتوب") ||
            norm.contains("ايش في الشاشه") || norm.contains("لخص الشاشه") || norm.contains("اعطني تفصيل") ||
            norm.contains("read screen")
        ) {
            return ParsedStep.ReadScreen
        }
        val explicitActionLead = listOf(
            "اضغط ", "انقر ", "دوس ", "اكبس ", "كبس ", "اختر ", "اختار ",
            "افتح ", "ابحث ", "دور ", "click ", "tap ", "open ", "search "
        ).any { norm.startsWith(PhoneContactsHelper.normalizeForCmd(it)) }
        if (!explicitActionLead && (
                norm.contains("swipe right") || norm.contains("سوايب يمين") || norm.contains("اسحب يمين") ||
                    norm.contains("مرر يمين") || norm.contains("لليمين") ||
                    ((words.size <= 3 || isSessionActive()) && norm == "يمين")
                )
        ) {
            return ParsedStep.Scroll(ActionEngine.ScrollDirection.RIGHT)
        }
        if (!explicitActionLead && (
                norm.contains("swipe left") || norm.contains("سوايب يسار") || norm.contains("اسحب يسار") ||
                    norm.contains("مرر يسار") || norm.contains("لليسار") ||
                    ((words.size <= 3 || isSessionActive()) && norm == "يسار")
                )
        ) {
            return ParsedStep.Scroll(ActionEngine.ScrollDirection.LEFT)
        }
        if (!explicitActionLead && (
                norm.contains("scroll down") || norm.contains("مرر للاسفل") || norm.contains("اسفل") ||
                    ((words.size <= 3 || isSessionActive()) && (norm.contains("انزل") || norm.contains("تحت")))
                )
        ) {
            return ParsedStep.Scroll(ActionEngine.ScrollDirection.DOWN)
        }
        if (!explicitActionLead && (
                norm.contains("scroll up") || norm.contains("مرر للاعلي") || norm.contains("اعلي") ||
                    ((words.size <= 3 || isSessionActive()) && (norm.contains("اطلع") || norm.contains("فوق")))
                )
        ) {
            return ParsedStep.Scroll(ActionEngine.ScrollDirection.UP)
        }
        if (norm in listOf("ارجع", "رجوع", "ارجع خطوه", "ارجع للخلف", "back", "go back")) {
            return ParsedStep.GoBack
        }

        val openFirstTrailRx = Regex("\\s*(?:و\\s*)?(?:افتح|ادخل|اضغط)(?:\\s+(?:على|علي))?\\s+(?:أول|اول)\\s+نتيج[ةه]\\s*$")
        val hasSearchVerb = norm.contains("ابحث") || norm.contains("دور") || norm.contains("search")
        // Tap first search result BEFORE openPrefixes when NOT part of a compound search command
        if (!hasSearchVerb && (
                norm.contains("اول نتيجه") || norm.contains("أول نتيجة") || norm.contains("النتيجه الاولي") ||
                    norm.contains("افتح اول") || norm.contains("first result")
                )
        ) {
            return ParsedStep.TapFirstResult
        }

        // Do not hijack local memory/chat/live/cursor commands belonging to CommandGrammar FIRST
        val reservedForGrammar = listOf("الذاكره", "بالذاكره", "محادثه", "شات", "البث الحي", "المؤشر", "روتين ")
        if (reservedForGrammar.any { norm.contains(it) }) {
            return ParsedStep.Unknown(raw)
        }

        // Combined: "روح لكروم وابحث عن ..." / "ادخل على علي بابا وابحث عن ..."
        val openAndSearchRx = Regex(
            "(?:روح|ادخل|افتح|اذهب)(?:\\s+(?:على|علي|الي|إلى|لـ|ل|لما))?\\s+(.+?)\\s+(?:و\\s*)?(?:ابحث|دور|search)(?:\\s+(?:لي\\s+)?(?:عن|في|عن\\s+))?\\s+(.+)"
        )
        openAndSearchRx.find(raw)?.let { m ->
            val appPart = m.groupValues[1].trim()
            val rawQ = m.groupValues[2].trim().removePrefix("عن ").removePrefix("في ").trim()
            val wantsFirst = openFirstTrailRx.containsMatchIn(rawQ)
            val qPart = rawQ.replace(openFirstTrailRx, "").trim()
            if (appPart.isNotEmpty() && qPart.isNotEmpty()) {
                return ParsedStep.OpenAndSearch(appPart, qPart, openFirstResult = wantsFirst)
            }
        }

        // Contextual in-app search: "ابحث في تطبيق علي بابا اللي هو مفتوح الان عن شوز"
        val searchInAppClauseRx = Regex("^(?:ابحث|دور)(?:\\s+لي)?\\s+في\\s+.+\\s+(?:عن|على|علي)\\s+(.+)$")
        searchInAppClauseRx.find(raw)?.let { m ->
            val rawQ = m.groupValues[1].trim()
            val wantsFirst = openFirstTrailRx.containsMatchIn(rawQ)
            val q = rawQ.replace(openFirstTrailRx, "").trim()
            if (q.isNotEmpty()) return ParsedStep.Search(q, openFirstResult = wantsFirst)
        }

        // Search in current app: "ابحث عن اسلاك انترنت"
        val searchPrefixes = listOf("ابحث لي عن ", "ابحث عن ", "ابحث في ", "دور لي على ", "دور على ", "دور عن ", "search for ", "search ")
        for (p in searchPrefixes) {
            val pn = PhoneContactsHelper.normalizeForCmd(p)
            if (norm.startsWith(pn)) {
                val wordsToDrop = pn.trim().split(" ").size
                val q = raw.split(" ").drop(wordsToDrop).joinToString(" ").trim()
                if (q.isNotEmpty()) return ParsedStep.Search(q)
            }
        }

        // Open app: "ادخل على علي بابا" / "افتح كروم"
        val openPrefixes = listOf("روح لما ", "روح على ", "روح الى ", "ادخل على ", "ادخل إلى ", "افتح لي تطبيق ", "افتح لي ", "افتح تطبيق ", "شغل تطبيق ", "شغل ", "افتح ", "روح ", "ادخل ", "open ")
        for (p in openPrefixes) {
            val pn = PhoneContactsHelper.normalizeForCmd(p)
            if (norm.startsWith(pn)) {
                val wordsToDrop = pn.trim().split(" ").size
                val app = raw.split(" ").drop(wordsToDrop).joinToString(" ").trim()
                if (app.isNotEmpty()) return ParsedStep.OpenApp(app)
            }
        }

        // Bare tap verb while session is active -> tap primary/first visible result
        if (isSessionActive() && norm in setOf("انقر", "اضغط", "دوس", "كبس", "اكبس", "اختر", "اختار", "click", "tap")) {
            return ParsedStep.TapFirstResult
        }

        // Tap item: "اضغط على ..." / "انقر ..." / "دوس ..."
        val tapPrefixes = listOf(
            "اضغط على ", "اضغط ", "انقر على ", "انقر ",
            "دوس على ", "دوس ", "اكبس على ", "اكبس ",
            "كبس على ", "كبس ", "اختار ", "اختر ",
            "click ", "tap "
        )
        for (p in tapPrefixes) {
            val pn = PhoneContactsHelper.normalizeForCmd(p)
            if (norm.startsWith(pn)) {
                val wordsToDrop = pn.trim().split(" ").size
                val target = raw.split(" ").drop(wordsToDrop).joinToString(" ").trim()
                if (target.isNotEmpty()) return ParsedStep.TapText(target)
            }
        }

        return ParsedStep.Unknown(raw)
    }

    /**
     * Executes ONE Co-Pilot command asynchronously, updates the floating pill,
     * speaks the result (Read-or-Announce), and pauses in WAITING_USER.
     */
    fun runStep(
        context: Context,
        rawCommand: String,
        preLaunchedPkg: String? = null,
        onStatus: (String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val step = parseStep(rawCommand)

        if (step is ParsedStep.Stop) {
            stopSession(appCtx, "تمام، أوقفت وضع Skydive.")
            onStatus("تم إيقاف وضع Skydive ✅")
            return
        }

        // Opening an installed app does NOT require AccessibilityService!
        if (step is ParsedStep.OpenApp && !ActionEngine.hasService()) {
            worker.execute {
                val match = AppLauncherHelper.resolveApp(appCtx, step.appName)
                if (match == null) {
                    val msg = "تطبيق «${step.appName}» غير مثبّت. هل أفتحه لك في كروم؟"
                    VoiceOutputManager.speakAlways(appCtx, msg)
                    onStatus(msg)
                } else if (AppLauncherHelper.launchApp(appCtx, match)) {
                    val msg = "تم فتح ${match.displayLabel} ✅"
                    VoiceOutputManager.speakAlways(appCtx, "أبشر، فتحت ${match.displayLabel}")
                    onStatus(msg)
                } else {
                    val msg = "تعذر فتح «${match.displayLabel}»."
                    VoiceOutputManager.speakAlways(appCtx, msg)
                    onStatus(msg)
                }
            }
            return
        }

        if (!ActionEngine.hasService()) {
            val msg = "فعّل إذن الحماية (Accessibility) أولاً لقراءة أو التحكم داخل الشاشة."
            onStatus(msg)
            VoiceOutputManager.speakAlways(appCtx, msg)
            return
        }

        val health = SystemHealthGuard.check(appCtx, isUserInitiated = true)
        if (!health.ok) {
            val msg = "حماية البطارية أوقفت Skydive مؤقتاً: ${health.reason}"
            stopSession(appCtx, msg)
            onStatus(msg)
            return
        }

        if (state == State.IDLE) {
            if (!AutomationSupervisor.tryAcquire("SKYDIVE")) {
                val busyMsg = "الأتمتة مشغولة حالياً (${AutomationSupervisor.summary()}). أوقفها أولاً."
                onStatus(busyMsg)
                VoiceOutputManager.speakAlways(appCtx, busyMsg)
                return
            }
            cancelFlag.set(false)
            val pillCtx = ActionEngine.getServiceContext() ?: appCtx
            SkydiveOverlayPill.show(pillCtx, "🛫 Skydive جاهز") {
                stopSession(appCtx, "تم الإيقاف بلمس الشارة العائمة.")
            }
            JarvisTileService.requestSync(appCtx)
        }

        if (state == State.ACTING) {
            onStatus("لحظة، ما زلت أنفّذ الخطوة السابقة...")
            return
        }

        state = State.ACTING
        lastActivityMs = System.currentTimeMillis()
        scheduleSilenceWatchdog(appCtx)

        worker.execute {
            try {
                if (cancelFlag.get()) return@execute

                // Mid-loop hardware/thermal safety check
                val midHealth = SystemHealthGuard.check(appCtx, isUserInitiated = true)
                if (!midHealth.ok && midHealth.hardStop) {
                    val msg = "حماية الحرارة/البطارية أوقفت Skydive فوراً: ${midHealth.reason}"
                    stopSession(appCtx, msg)
                    onStatus(msg)
                    return@execute
                }

                // Check keyguard first (Android 15 blocks UI control over lockscreen)
                val km = appCtx.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                if (km?.isKeyguardLocked == true) {
                    val msg = "الجوال مقفل — افتح الشاشة أولاً ثم اطلب مني الإكمال."
                    finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    return@execute
                }

                when (step) {
                    is ParsedStep.WhereAmI -> {
                        val ctx = ActionEngine.getForegroundContext(appCtx)
                        currentAppPackage = ctx.packageName
                        val appLabel = AppLauncherHelper.labelForPackage(appCtx, ctx.packageName)
                        val msg = buildWhereAmIMessage(appLabel, ctx)
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.OpenApp -> {
                        val match = AppLauncherHelper.resolveApp(appCtx, step.appName)
                        if (match == null) {
                            val msg = "تطبيق «${step.appName}» غير مثبّت. هل أفتحه لك في كروم؟"
                            stopSession(appCtx, msg)
                            onStatus(msg)
                            return@execute
                        }
                        SkydiveOverlayPill.update("🚀 بفتح ${match.displayLabel}...")
                        VoiceOutputManager.speakAlways(appCtx, "أبشر، رايح لـ ${match.displayLabel}")
                        val opened = if (preLaunchedPkg == match.packageName) true else AppLauncherHelper.launchApp(appCtx, match)
                        if (!opened) {
                            val msg = "تعذر فتح «${match.displayLabel}»."
                            stopSession(appCtx, msg)
                            onStatus(msg)
                            return@execute
                        }
                        currentAppPackage = match.packageName
                        Thread.sleep(1_400)
                        ActionEngine.waitForScreenSettle(5_000L)
                        val ctx = ActionEngine.getForegroundContext(appCtx)
                        val msg = buildWhereAmIMessage(match.displayLabel, ctx)
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.Search -> {
                        SkydiveOverlayPill.update("🔎 جاري البحث عن: ${step.query.take(24)}")
                        VoiceOutputManager.speakAlways(appCtx, "جاري البحث عن ${step.query}")
                        val fgNow = ActionEngine.getForegroundContext(appCtx)
                        if (fgNow.packageName.isNotBlank() && fgNow.packageName != appCtx.packageName) {
                            currentAppPackage = fgNow.packageName
                        }
                        val (ok, detail) = runSearchWithSkillFallback(appCtx, step.query, currentAppPackage, foregroundTimeoutMs = 3_500L)
                        if (!ok) {
                            val guideMsg = "$detail — قل «علّم جارفيس» وخلّينا نسويها سوا أول مرة!"
                            stopSession(appCtx, guideMsg)
                            onStatus(guideMsg)
                            return@execute
                        }
                        AiCursorOverlay.flashDone(label = step.query.take(12))
                        ActionEngine.waitForScreenSettle(7_000L)
                        val report = readAndSummarizeScreen(appCtx, step.query)
                        finishStep(appCtx, report, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.OpenAndSearch -> {
                        val match = AppLauncherHelper.resolveApp(appCtx, step.appName)
                        if (match == null) {
                            val msg = "تطبيق «${step.appName}» غير مثبّت حالياً."
                            stopSession(appCtx, msg)
                            onStatus(msg)
                            return@execute
                        }
                        SkydiveOverlayPill.update("🚀 رايح لـ ${match.displayLabel} وأبحث...")
                        VoiceOutputManager.speakAlways(appCtx, "أبشر، رايح لـ ${match.displayLabel} أبحث عن ${step.query}")
                        // v2.7.0: Alibaba Direct Search Deep-Link bypasses fragile Weex search bar completely
                        if (AppLauncherHelper.isAlibabaPackage(match.packageName) &&
                            AppLauncherHelper.launchAlibabaDirectSearch(appCtx, step.query, match.packageName)
                        ) {
                            currentAppPackage = match.packageName
                            Thread.sleep(2_200)
                            ActionEngine.waitForScreenSettle(6_000L)
                            (ActionEngine.getServiceContext() as? android.accessibilityservice.AccessibilityService)?.let { svc ->
                                PopupDismisser.dismissBlockingPopupIfPresent(svc, currentAppPackage)
                                AppPageMapEngine.scanCurrentScreenAndRecord(appCtx, svc)
                            }
                            AiCursorOverlay.flashDone(label = step.query.take(12))
                            val report = readAndSummarizeScreen(appCtx, step.query)
                            finishStep(appCtx, report, State.WAITING_USER, onStatus)
                            return@execute
                        }
                        val opened = if (preLaunchedPkg == match.packageName) true else AppLauncherHelper.launchApp(appCtx, match)
                        if (!opened) {
                            val msg = "تعذر فتح «${match.displayLabel}»."
                            stopSession(appCtx, msg)
                            onStatus(msg)
                            return@execute
                        }
                        currentAppPackage = match.packageName
                        Thread.sleep(1_600)
                        ActionEngine.waitForScreenSettle(6_000L)
                        val (ok, detail) = runSearchWithSkillFallback(appCtx, step.query, currentAppPackage, foregroundTimeoutMs = 6_000L)
                        if (!ok) {
                            val guideMsg = "فتحت ${match.displayLabel}، لكن $detail — قل «علّم جارفيس ${match.displayLabel}» وخلّينا نسويها سوا!"
                            stopSession(appCtx, guideMsg)
                            onStatus(guideMsg)
                            return@execute
                        }
                        AiCursorOverlay.flashDone(label = step.query.take(12))
                        ActionEngine.waitForScreenSettle(7_000L)
                        val report = readAndSummarizeScreen(appCtx, step.query)
                        finishStep(appCtx, report, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.TapText -> {
                        if (isDangerousLabel(step.targetText)) {
                            val msg = "⚠️ توقف أمان (PolicyGate): «${step.targetText}» إجراء حساس (شراء/دفع/حذف/إرسال). أكّده بيدك على الشاشة."
                            finishStep(appCtx, msg, State.PAUSED_CONFIRM, onStatus)
                            return@execute
                        }
                        val (ok, msg) = ActionEngine.clickVisibleItemByText(step.targetText, currentAppPackage)
                        if (ok) {
                            AiCursorOverlay.flashDone(label = step.targetText.take(12))
                            Thread.sleep(900)
                            ActionEngine.waitForScreenSettle(4_000L)
                        }
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.TapFirstResult -> {
                        SkydiveOverlayPill.update("🎯 فتح أول نتيجة...")
                        val (ok, msg) = ActionEngine.clickFirstSearchResult(currentAppPackage)
                        if (ok) {
                            AiCursorOverlay.flashDone(label = "أول نتيجة")
                            Thread.sleep(900)
                            ActionEngine.waitForScreenSettle(4_000L)
                        }
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.Scroll -> {
                        val ok = ActionEngine.scrollCurrentScreen(step.direction, currentAppPackage)
                        val msg = if (ok) {
                            when (step.direction) {
                                ActionEngine.ScrollDirection.DOWN -> "نزلت لتحت. تبغاني أقرأ النتائج؟"
                                ActionEngine.ScrollDirection.UP -> "طلعت لفوق."
                                ActionEngine.ScrollDirection.LEFT -> "سحبت لليسار."
                                ActionEngine.ScrollDirection.RIGHT -> "سحبت لليمين."
                            }
                        } else {
                            "ما قدرت أمرّر الشاشة في هذا التطبيق."
                        }
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.ReadScreen -> {
                        SkydiveOverlayPill.update("👁️ جاري قراءة الشاشة...")
                        val report = readAndSummarizeScreen(appCtx, null)
                        finishStep(appCtx, report, State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.GoBack -> {
                        AiCursorOverlay.showBackPill()
                        ActionEngine.performGlobalBack()
                        Thread.sleep(600)
                        val ctx = ActionEngine.getForegroundContext(appCtx)
                        currentAppPackage = ctx.packageName
                        val appLabel = AppLauncherHelper.labelForPackage(appCtx, ctx.packageName)
                        finishStep(appCtx, "رجعت للخلف. أنا الآن في $appLabel — إيش الخطوة الجاية؟", State.WAITING_USER, onStatus)
                    }

                    is ParsedStep.Stop -> {
                        stopSession(appCtx, "تمام، أوقفت وضع Skydive.")
                        onStatus("تم إيقاف وضع Skydive ✅")
                    }

                    is ParsedStep.Unknown -> {
                        val msg = "ما فهمت الخطوة كأمر تنقل. جرّب: «ادخل على علي بابا»، «ابحث عن أسلاك إنترنت»، «افتح أول نتيجة»، «اقرأ الشاشة»، «انزل تحت»، أو «خلاص»."
                        finishStep(appCtx, msg, State.WAITING_USER, onStatus)
                    }
                }
            } catch (t: Throwable) {
                JarvisDb.getInstance(appCtx).logCrash("Skydive", "${t.javaClass.simpleName}: ${t.message}")
                finishStep(appCtx, "توقفت الخطوة بسبب خطأ غير متوقع: ${t.javaClass.simpleName}", State.WAITING_USER, onStatus)
            }
        }
    }

    private fun runSearchWithSkillFallback(
        appCtx: Context,
        query: String,
        expectedPkg: String,
        foregroundTimeoutMs: Long
    ): Pair<Boolean, String> {
        if (expectedPkg.isNotBlank()) {
            val (ok, msg) = SkillComposer.composeAndExecute(
                appCtx,
                expectedPkg,
                "search_current_app",
                mapOf("query" to query)
            )
            if (ok) return true to msg
        }
        return ActionEngine.smartSearchAndSubmit(appCtx, query, expectedPkg = expectedPkg, foregroundTimeoutMs = foregroundTimeoutMs)
    }

    private fun buildWhereAmIMessage(appLabel: String, ctx: ActionEngine.ForegroundContext): String {
        val hint = when {
            ctx.hasEditableField -> "قدامي خانة كتابة جاهزة، إيش تبغاني أكتب أو أبحث؟"
            ctx.hasSearchIcon -> "قدامي أيقونة البحث، إيش تبغاني أبحث عنه؟"
            else -> "أنا جاهز، إيش تبغاني أسوي هنا؟"
        }
        return "أنا الآن في $appLabel. $hint"
    }

    private fun readAndSummarizeScreen(context: Context, queryHint: String?): String {
        val rawText = ActionEngine.captureVisibleScreenText(2200)
        if (rawText.isBlank()) {
            return if (!queryHint.isNullOrBlank()) {
                "وصلت لنتيجة البحث عن «$queryHint» على الشاشة، لكن ما قدرت أقرأ المحتوى مباشرة — تفضل شوفها."
            } else {
                "ما قدرت أقرأ نص هذه الشاشة (قد تكون محمية أو صوراً فقط)."
            }
        }
        if (SecureVault.hasApiKey(context)) {
            val safe = GeminiClient.redactIfNeeded(context, rawText).take(1800)
            val prompt = if (!queryHint.isNullOrBlank()) {
                "لخّص باختصار شديد (جملتين إلى 3 جمل بالعربية) أهم النتائج الظاهرة على الشاشة للبحث «$queryHint» مع ذكر أي أسعار أو أرقام بارزة إن وجدت:\n$safe"
            } else {
                "لخّص ما تراه على الشاشة الآن باختصار شديد (جملتين إلى 3 جمل بالعربية):\n$safe"
            }
            val summary = GeminiClient.askRawText(context, prompt)?.trim()
            if (!summary.isNullOrBlank()) {
                return "$summary\n(بانتظار أمرك التالي)"
            }
        }
        val lines = rawText.lines().map { it.trim() }.filter { it.length >= 4 }.take(4)
        val preview = lines.joinToString(" • ").take(240)
        return "وصلت للنتيجة! أبرز ما أراه: $preview\n(بانتظار أمرك التالي)"
    }

    private fun finishStep(
        context: Context,
        message: String,
        nextState: State,
        onStatus: (String) -> Unit,
        tone: SkydiveOverlayPill.PillTone = SkydiveOverlayPill.PillTone.WAITING
    ) {
        if (cancelFlag.get()) return
        state = nextState
        lastReport = message
        lastActivityMs = System.currentTimeMillis()
        val pillShort = message.lines().firstOrNull()?.take(42).orEmpty()
        SkydiveOverlayPill.update("📍 $pillShort", tone)
        VoiceOutputManager.speakAlways(context, message.take(260))
        scheduleSilenceWatchdog(context)
        onStatus(message)
    }

    private fun scheduleSilenceWatchdog(context: Context) {
        watchdogFuture?.cancel(false)
        val stamp = lastActivityMs
        val timeoutMs = if (state == State.ACTING) 25_000L else SILENCE_TIMEOUT_MS
        watchdogFuture = watchdogExecutor.schedule({
            if (state == State.ACTING && lastActivityMs == stamp) {
                stopSession(context, "انتهت مهلة التنفيذ (25 ثانية) — تم إغلاق Skydive تلقائياً.")
            } else if ((state == State.WAITING_USER || state == State.PAUSED_CONFIRM) && lastActivityMs == stamp) {
                stopSession(context, "انتهت مهلة الانتظار (45 ثانية) — تم إغلاق Skydive لحفظ البطارية.")
            }
        }, timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
}
