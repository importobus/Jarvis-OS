package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interactive "Teach -> Guided Dry-Run -> Confirm -> Save" Recorder for JARVIS OS (v2.2.5).
 * Zero idle overhead when isRecording == false.
 * Uses pure GradientDrawable floating capsules over TYPE_ACCESSIBILITY_OVERLAY (fallback TYPE_APPLICATION_OVERLAY).
 */
object AppTeachRecorder {

    @Volatile var isRecording: Boolean = false
        private set
    @Volatile var isDryRunning: Boolean = false
        private set

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JarvisTeachWorker").apply { isDaemon = true }
    }
    private val cancelDryRun = AtomicBoolean(false)

    private val recordedSteps = CopyOnWriteArrayList<AppSkillStore.SkillStep>()
    @Volatile private var targetPackage: String = ""
    @Volatile private var targetAppLabel: String = ""
    @Volatile private var targetIntentKey: String = "search"
    @Volatile private var targetDisplayNameAr: String = ""
    @Volatile private var savedEventTypes: Int = -1
    @Volatile private var lastSavedDraft: AppSkillStore.AppSkill? = null

    @Volatile private var capsuleView: LinearLayout? = null
    @Volatile private var wmRef: WindowManager? = null
    @Volatile private var lastCtx: Context? = null
    @Volatile private var confirmGateLatch: CountDownLatch? = null
    @Volatile private var confirmGateApproved: Boolean = false

    fun getLastDraft(): AppSkillStore.AppSkill? = lastSavedDraft

    fun startTeaching(
        context: Context,
        svc: AccessibilityService,
        packageName: String,
        appLabel: String,
        intentKey: String = "search"
    ): String {
        if (isRecording || isDryRunning) {
            stopAll("تم إنهاء جلسة التعليم السابقة.")
        }
        val acquired = ActionEngine.tryAcquireWithSkydiveHandoff("TEACH_RECORDER")
        if (!acquired) {
            return "الأتمتة مشغولة حالياً (${AutomationSupervisor.summary()}). أوقفها أولاً."
        }
        recordedSteps.clear()
        targetPackage = packageName
        targetAppLabel = appLabel.ifBlank { AppLauncherHelper.labelForPackage(context, packageName) }
        targetIntentKey = intentKey.ifBlank { "search" }
        targetDisplayNameAr = "مهارة $targetAppLabel ($targetIntentKey)"
        lastSavedDraft = null
        isRecording = true

        enableTextChangedEvents(svc)
        showRecordingCapsule(svc)

        if (packageName.isNotBlank()) {
            val fgPkg = ActionEngine.getForegroundContext(context).packageName
            if (fgPkg != packageName) {
                if (packageName == "com.whatsapp.w4b" || packageName == "com.whatsapp") {
                    ActionEngine.launchWhatsAppForProfile(context, svc, "PRIMARY", preferredPackage = packageName)
                } else {
                    AppLauncherHelper.launchApp(context, AppLauncherHelper.AppMatch(packageName, targetAppLabel))
                }
            }
        }
        VoiceOutputManager.speakAlways(context, "خلينا نسويها سوا! نفّذ الخطوات في $targetAppLabel وبعدها اضغط تجربة.")
        return "🔴 بدأ وضع التعليم لتطبيق «$targetAppLabel» — نفّذ الخطوات بيدك ثم اضغط «تجربة» في الشريط العائم."
    }

    fun onAccessibilityEvent(svc: AccessibilityService, event: AccessibilityEvent?) {
        if (!isRecording || event == null) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == svc.packageName || pkg == "com.android.systemui") return
        if (targetPackage.isNotBlank() && pkg != targetPackage) return

        val src = event.source ?: return
        try {
            if (src.isPassword) return
            val fullId = src.viewIdResourceName?.trim().orEmpty()
            val shortId = fullId.substringAfterLast('/')
            val text = src.text?.toString()?.trim().orEmpty()
            val desc = src.contentDescription?.toString()?.trim().orEmpty()

            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    val label = text.ifEmpty { desc }.ifEmpty { shortId }.ifEmpty { "عنصر" }
                    val dangerous = SkydiveEngine.isDangerousLabel(label) || WaSelectorConfig.isBlockedSafetyText(label)
                    val action = if (dangerous) AppSkillStore.StepAction.CONFIRM_GATE else AppSkillStore.StepAction.CLICK
                    val step = AppSkillStore.SkillStep(
                        action = action,
                        viewId = shortId,
                        text = text.take(40),
                        contentDesc = desc.take(40),
                        waitMs = 650L,
                        hintAr = if (dangerous) "تأكيد قبل «${label.take(20)}»" else "اضغط «${label.take(22)}»"
                    )
                    recordedSteps.add(step)
                    updateRecordingCapsule(svc)
                }

                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                    if (text.isBlank()) return
                    val placeholder = when (targetIntentKey) {
                        "wa_group", "group" -> "{{group}}"
                        "caption", "status" -> "{{caption}}"
                        else -> "{{query}}"
                    }
                    val step = AppSkillStore.SkillStep(
                        action = AppSkillStore.StepAction.INPUT_TEXT,
                        viewId = shortId,
                        text = "",
                        contentDesc = desc.take(40),
                        inputTemplate = placeholder,
                        waitMs = 600L,
                        hintAr = "اكتب النص في خانة الإدخال"
                    )
                    // Coalesce consecutive typing into the same EditText so we record 1 clean step
                    val last = recordedSteps.lastOrNull()
                    if (last != null && last.action == AppSkillStore.StepAction.INPUT_TEXT && last.viewId == shortId) {
                        recordedSteps[recordedSteps.size - 1] = step
                    } else {
                        recordedSteps.add(step)
                        updateRecordingCapsule(svc)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            ActionEngine.recycleSafe(src)
        }
    }

    fun buildAndSaveDraft(context: Context): AppSkillStore.AppSkill? {
        if (recordedSteps.isEmpty() || targetPackage.isBlank()) return null
        val skill = AppSkillStore.AppSkill(
            id = "${AppSkillStore.safePackageFilename(targetPackage)}_$targetIntentKey",
            packageName = targetPackage,
            appLabel = targetAppLabel,
            intentKey = targetIntentKey,
            displayNameAr = targetDisplayNameAr,
            state = AppSkillStore.SkillState.DRAFT,
            steps = recordedSteps.toList()
        )
        return if (AppSkillStore.saveSkill(context, skill)) {
            lastSavedDraft = skill
            skill
        } else null
    }

    /**
     * Runs a live guided Dry-Run of a DRAFT/imported skill in front of the user,
     * showing step progress + AiCursorOverlay + Confirm Gate pauses before sensitive clicks,
     * then offering a 1-tap "موافق — احفظ نهائياً" button to promote DRY_RUN -> VERIFIED.
     */
    fun runGuidedDryRun(
        context: Context,
        svc: AccessibilityService,
        skill: AppSkillStore.AppSkill,
        params: Map<String, String> = mapOf("query" to "تجربة", "group" to "تجربة", "caption" to "تجربة"),
        onComplete: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        if (isRecording) {
            isRecording = false
            restoreEventTypes(svc)
        }
        cancelDryRun.set(false)
        isDryRunning = true
        lastSavedDraft = skill
        val appCtx = context.applicationContext

        if (AutomationSupervisor.currentOwner() != "TEACH_RECORDER") {
            if (!ActionEngine.tryAcquireWithSkydiveHandoff("TEACH_RECORDER")) {
                isDryRunning = false
                onComplete(false, "هناك مهمة أتمتة أخرى قيد التشغيل حالياً.")
                return
            }
        }

        worker.execute {
            try {
                val alreadyForeground = ActionEngine.getForegroundContext(appCtx).packageName == skill.packageName
                if (!alreadyForeground) {
                    showDryRunCapsule(svc, "🚀 جاري فتح ${skill.appLabel} لتجربة المهارة...")
                    val launched = if (skill.packageName == "com.whatsapp.w4b" || skill.packageName == "com.whatsapp") {
                        ActionEngine.launchWhatsAppForProfile(appCtx, svc, "PRIMARY", preferredPackage = skill.packageName) != ActionEngine.LaunchResult.FAILED
                    } else {
                        AppLauncherHelper.launchApp(appCtx, AppLauncherHelper.AppMatch(skill.packageName, skill.appLabel))
                    }
                    if (!launched) {
                        isDryRunning = false
                        hideCapsule()
                        AutomationSupervisor.release("TEACH_RECORDER")
                        onComplete(false, "تعذر فتح «${skill.appLabel}» لتجربة المهارة.")
                        return@execute
                    }
                    Thread.sleep(1_400L)
                }

                val total = skill.steps.size
                for ((idx, step) in skill.steps.withIndex()) {
                    if (cancelDryRun.get()) {
                        isDryRunning = false
                        hideCapsule()
                        AutomationSupervisor.release("TEACH_RECORDER")
                        onComplete(false, "تم إيقاف التجربة.")
                        return@execute
                    }
                    val stepNum = idx + 1
                    val hint = step.hintAr.ifBlank { step.action.name }

                    if (step.action == AppSkillStore.StepAction.CONFIRM_GATE || AppSkillStore.requiresConfirmGate(step)) {
                        val approved = awaitConfirmGate(svc, "⚠️ خطوة $stepNum/$total: $hint — هل أتابع؟")
                        if (!approved || cancelDryRun.get()) {
                            isDryRunning = false
                            hideCapsule()
                            AutomationSupervisor.release("TEACH_RECORDER")
                            onComplete(false, "توقفت التجربة عند بوابة الأمان (الخطوة $stepNum).")
                            return@execute
                        }
                    } else {
                        showDryRunCapsule(svc, "خطوة $stepNum/$total: $hint")
                    }

                    val (ok, err) = ActionEngine.replaySkillSteps(appCtx, skill.packageName, listOf(step), params, allowConfirmedGate = true)
                    if (!ok) {
                        isDryRunning = false
                        showDryRunCapsule(svc, "⚠️ تعذر تنفيذ خطوة $stepNum/$total: ${err.take(28)}")
                        Thread.sleep(2_200L)
                        hideCapsule()
                        AutomationSupervisor.release("TEACH_RECORDER")
                        onComplete(false, "فشلت التجربة عند الخطوة $stepNum: $err")
                        return@execute
                    }
                }

                // Mark as DRY_RUN so 1-tap Confirm can promote to VERIFIED
                val dryMarked = AppSkillStore.markDryRun(appCtx, skill.packageName, skill.id) ?: skill.copy(state = AppSkillStore.SkillState.DRY_RUN)
                lastSavedDraft = dryMarked
                isDryRunning = false
                VoiceOutputManager.speakAlways(appCtx, "اكتملت التجربة بنجاح! اضغط موافق لحفظ المهارة نهائياً.")
                showCompletionCapsule(svc, appCtx, dryMarked)
                onComplete(true, "اكتملت التجربة (${skill.steps.size} خطوات) ✅ اضغط «موافق — احفظ نهائياً» للتثبيت.")
            } catch (t: Throwable) {
                isDryRunning = false
                hideCapsule()
                AutomationSupervisor.release("TEACH_RECORDER")
                onComplete(false, "خطأ أثناء التجربة: ${t.javaClass.simpleName}")
            }
        }
    }

    fun stopAll(reason: String = "تم إيقاف وضع التعليم.") {
        isRecording = false
        isDryRunning = false
        cancelDryRun.set(true)
        confirmGateApproved = false
        confirmGateLatch?.countDown()
        confirmGateLatch = null
        (ActionEngine.getServiceContext() as? AccessibilityService)?.let { restoreEventTypes(it) }
        hideCapsule()
        if (AutomationSupervisor.currentOwner() == "TEACH_RECORDER") {
            AutomationSupervisor.release("TEACH_RECORDER")
        }
    }

    private fun enableTextChangedEvents(svc: AccessibilityService) {
        try {
            val info: AccessibilityServiceInfo = svc.serviceInfo ?: return
            if (savedEventTypes == -1) savedEventTypes = info.eventTypes
            info.eventTypes = info.eventTypes or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            svc.serviceInfo = info
        } catch (_: Throwable) {
        }
    }

    private fun restoreEventTypes(svc: AccessibilityService) {
        try {
            if (savedEventTypes != -1) {
                val info = svc.serviceInfo ?: return
                info.eventTypes = savedEventTypes
                svc.serviceInfo = info
                savedEventTypes = -1
            }
        } catch (_: Throwable) {
        }
    }

    private fun awaitConfirmGate(svc: AccessibilityService, prompt: String): Boolean {
        val latch = CountDownLatch(1)
        confirmGateApproved = false
        confirmGateLatch = latch
        showConfirmGateCapsule(svc, prompt)
        return try {
            latch.await(45, TimeUnit.SECONDS) && confirmGateApproved
        } catch (_: InterruptedException) {
            false
        } finally {
            confirmGateLatch = null
        }
    }

    // ─── Lightweight Obsidian Floating Capsules (Pure GradientDrawable, 0 GPU drain) ───

    private fun dp(context: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics).toInt()

    private fun pillBg(ctx: Context, fillHex: String, strokeHex: String): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 20f).toFloat()
            setColor(Color.parseColor(fillHex))
            setStroke(dp(ctx, 1f).coerceAtLeast(1), Color.parseColor(strokeHex))
        }

    private fun btnView(ctx: Context, label: String, bgHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            text = label
            textSize = 11.5f
            setTextColor(Color.parseColor(textHex))
            background = pillBg(ctx, bgHex, "#334155")
            setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 6f))
            setOnClickListener { onClick() }
        }
    }

    private fun showCapsule(svc: AccessibilityService, buildContent: (LinearLayout, Context) -> Unit) {
        val overlayCtx: Context = svc
        lastCtx = overlayCtx
        mainHandler.post {
            try {
                hideCapsuleImmediate()
                val wm = overlayCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                val container = LinearLayout(overlayCtx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = pillBg(overlayCtx, "#E60F172A", "#38BDF8")
                    setPadding(dp(overlayCtx, 10f), dp(overlayCtx, 7f), dp(overlayCtx, 10f), dp(overlayCtx, 7f))
                }
                buildContent(container, overlayCtx)
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                } else if (Settings.canDrawOverlays(overlayCtx.applicationContext)) {
                    OverlayCoordinator.overlayWindowType()
                } else return@post

                val lp = OverlayCoordinator.applyStandardParams(
                    WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        y = dp(overlayCtx, 42f)
                    },
                    clampAlphaForTouchPassthrough = false
                )
                OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.TEACH_RECORDER) {
                    stopAll("إيقاف منسّق الطبقات.")
                }
                wm.addView(container, lp)
                wmRef = wm
                capsuleView = container
            } catch (_: Throwable) {
            }
        }
    }

    private fun showRecordingCapsule(svc: AccessibilityService) {
        showCapsule(svc) { row, ctx ->
            val title = TextView(ctx).apply {
                text = "● تسجيل (${recordedSteps.size} خطوات)  "
                textSize = 11.5f
                setTextColor(Color.parseColor("#F87171"))
            }
            val btnTest = btnView(ctx, "تجربة", "#1E293B", "#FFFFFF") {
                val draft = buildAndSaveDraft(ctx)
                if (draft != null) {
                    runGuidedDryRun(ctx, svc, draft)
                } else {
                    VoiceOutputManager.speakAlways(ctx, "سجّل خطوة واحدة على الأقل قبل التجربة.")
                }
            }
            val btnCancel = btnView(ctx, "إلغاء", "#334155", "#E2E8F0") {
                stopAll("تم إلغاء التسجيل.")
            }
            row.addView(title)
            row.addView(btnTest)
            row.addView(TextView(ctx).apply { text = " " })
            row.addView(btnCancel)
        }
    }

    private fun updateRecordingCapsule(svc: AccessibilityService) {
        showRecordingCapsule(svc)
    }

    private fun showDryRunCapsule(svc: AccessibilityService, status: String) {
        showCapsule(svc) { row, ctx ->
            val tv = TextView(ctx).apply {
                text = "$status  "
                textSize = 11.5f
                setTextColor(Color.parseColor("#38BDF8"))
            }
            val btnStop = btnView(ctx, "إيقاف ✕", "#2A1620", "#FECACA") {
                stopAll("تم إيقاف التجربة.")
            }
            row.addView(tv)
            row.addView(btnStop)
        }
    }

    private fun showConfirmGateCapsule(svc: AccessibilityService, prompt: String) {
        showCapsule(svc) { row, ctx ->
            val tv = TextView(ctx).apply {
                text = "$prompt  "
                textSize = 11.5f
                setTextColor(Color.parseColor("#FDE047"))
            }
            val btnGo = btnView(ctx, "متابعة", "#15803D", "#FFFFFF") {
                confirmGateApproved = true
                confirmGateLatch?.countDown()
            }
            val btnStop = btnView(ctx, "إيقاف ✕", "#2A1620", "#FECACA") {
                confirmGateApproved = false
                confirmGateLatch?.countDown()
            }
            row.addView(tv)
            row.addView(btnGo)
            row.addView(TextView(ctx).apply { text = " " })
            row.addView(btnStop)
        }
    }

    private fun showCompletionCapsule(svc: AccessibilityService, appCtx: Context, skill: AppSkillStore.AppSkill) {
        showCapsule(svc) { row, ctx ->
            val tv = TextView(ctx).apply {
                text = "اكتملت التجربة ✅  "
                textSize = 11.5f
                setTextColor(Color.parseColor("#4ADE80"))
            }
            val btnSave = btnView(ctx, "موافق — احفظ نهائياً", "#15803D", "#FFFFFF") {
                hideCapsule()
                worker.execute {
                    val promoted = AppSkillStore.promoteToVerified(appCtx, skill.packageName, skill.id)
                    if (promoted != null) {
                        VoiceOutputManager.speakAlways(appCtx, "تم حفظ مهارة ${promoted.appLabel} نهائياً!")
                    }
                    AutomationSupervisor.release("TEACH_RECORDER")
                }
            }
            val btnClose = btnView(ctx, "إغلاق", "#334155", "#E2E8F0") {
                hideCapsule()
                AutomationSupervisor.release("TEACH_RECORDER")
            }
            row.addView(tv)
            row.addView(btnSave)
            row.addView(TextView(ctx).apply { text = " " })
            row.addView(btnClose)
        }
    }

    private fun hideCapsuleImmediate() {
        val v = capsuleView ?: return
        capsuleView = null
        val wm = wmRef
        wmRef = null
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
        }
    }

    fun hideCapsule() {
        mainHandler.post { hideCapsuleImmediate() }
    }
}
