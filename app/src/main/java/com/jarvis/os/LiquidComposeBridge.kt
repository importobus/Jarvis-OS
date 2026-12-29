package com.jarvis.os

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import com.jarvis.os.ui.liquid.LiquidApp
import com.jarvis.os.ui.liquid.LiquidTheme

/**
 * Hybrid R21 host. The legacy activity remains the owner of controllers, permissions, command
 * routing and safety gates; Compose replaces the visible page layer and delegates actions to them.
 */
class LiquidComposeBridge private constructor(
    private val activity: MainActivity,
    private val homeController: HomeTabController,
    private val whatsAppController: WhatsAppTabController,
    private val toolsController: ToolsTabController,
    private val systemController: SystemTabController
) {
    val uiState = mutableStateOf(LiquidUiState())
    val audioRms = mutableFloatStateOf(0f)
    // Mount happens in onCreate(); rendering stays inactive until MainActivity.onResume().
    val resumed = mutableStateOf(false)
    val flags = mutableStateOf(JarvisFeatureFlags.ensureLoaded(activity))
    private var acceptedAudioGeneration = homeController.audioGeneration

    private val featureFlagListener: (FeatureFlagKey, FeatureFlagsSnapshot) -> Unit = { _, snapshot ->
        activity.runOnUiThread {
            if (!released) flags.value = snapshot
        }
    }

    private val repository = LiquidLocalRepository(activity)
    private val legacyRoot: View = requireNotNull(activity.findViewById(R.id.mainRootContainer))
    private val contentRoot: FrameLayout = requireNotNull(activity.findViewById(android.R.id.content))
    private var composeView: ComposeView? = null
    private var nextMessageId = 1L
    private var historyLoaded = false
    private var historyLoadStarted = false
    @Volatile private var refreshGeneration = 0L
    @Volatile private var released = false

    companion object {
        fun mount(
            activity: MainActivity,
            homeController: HomeTabController,
            whatsAppController: WhatsAppTabController,
            toolsController: ToolsTabController,
            systemController: SystemTabController
        ): LiquidComposeBridge {
            val bridge = LiquidComposeBridge(
                activity,
                homeController,
                whatsAppController,
                toolsController,
                systemController
            )
            try {
                bridge.attach()
                return bridge
            } catch (t: Throwable) {
                bridge.release()
                throw t
            }
        }
    }

    private fun attach() {
        homeController.liquidEventListener = { event -> onHomeEvent(event) }
        JarvisFeatureFlags.addListener(featureFlagListener)
        val compose = ComposeView(activity)
        contentRoot.addView(
            compose,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        composeView = compose
        compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        homeController.composePresentationActive = true
        legacyRoot.visibility = View.GONE
        // R21 owns the visible dock; the legacy controller remains available for actions and fallback.
        homeController.cp07OrbContainer?.visibility = View.GONE
        homeController.cp07CoreView?.onPause()
        compose.setContent {
            LiquidTheme {
                LiquidApp(bridge = this)
            }
        }
        refresh()
    }

    fun selectTab(index: Int) {
        val page = LiquidPage.fromLegacyIndex(index)
        if (uiState.value.selectedPage != page) {
            uiState.value = uiState.value.copy(selectedPage = page)
        }
    }

    fun navigate(page: LiquidPage) {
        activity.selectTab(page.legacyIndex)
    }

    /** Loads the initial feed once; live events are merged without replacing newer messages. */
    private fun loadHistory() {
        if (released || historyLoaded || historyLoadStarted) return
        historyLoadStarted = true
        JarvisExecutors.uiDb.execute {
            val result = runCatching { repository.recentTurns() }
            activity.runOnUiThread {
                if (released) return@runOnUiThread
                historyLoadStarted = false
                val turns = result.getOrNull()
                if (turns == null) {
                    uiState.value = uiState.value.copy(historyError = result.exceptionOrNull()?.message)
                    return@runOnUiThread
                }
                val history = turns.map { (role, text) ->
                    LiquidChatMessage(
                        id = nextMessageId++,
                        text = text,
                        isUser = role.equals("user", ignoreCase = true)
                    )
                }
                val current = uiState.value
                // A live event can arrive while SQLite is reading. Keep both, while removing
                // only exact role/text duplicates introduced by the initial history load.
                val messages = (history + current.messages)
                    .distinctBy { Triple(it.isUser, it.isError, it.text) }
                    .takeLast(50)
                historyLoaded = true
                uiState.value = current.copy(messages = messages, historyError = null)
            }
        }
    }

    fun refresh() {
        if (released) return
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            activity.runOnUiThread { refresh() }
            return
        }
        loadHistory()
        val generation = ++refreshGeneration
        JarvisExecutors.uiDb.execute {
            val dashboardResult = runCatching { repository.loadDashboard() }
            activity.runOnUiThread {
                if (released || generation != refreshGeneration) return@runOnUiThread
                val old = uiState.value
                uiState.value = old.copy(
                    dashboard = dashboardResult.getOrDefault(old.dashboard),
                    loadError = dashboardResult.exceptionOrNull()?.message
                )
            }
        }
    }

    fun onResume() {
        if (released) return
        acceptedAudioGeneration = homeController.audioGeneration
        flags.value = JarvisFeatureFlags.ensureLoaded(activity)
        audioRms.floatValue = 0f
        resumed.value = true
        refresh()
    }

    fun onPause() {
        resumed.value = false
        audioRms.floatValue = 0f
    }

    fun setOfflineAssistant(enabled: Boolean) {
        JarvisFeatureFlags.setBoolean(activity, FeatureFlagKey.OFFLINE_ASSISTANT_MODE, enabled)
        flags.value = JarvisFeatureFlags.ensureLoaded(activity)
        // The existing router reads this flag for every new command; refresh the visible counts.
        refresh()
    }

    fun setGpuCore(enabled: Boolean) {
        if (enabled && !com.jarvis.os.ui.cp07.Cp07LiquidCoreView.supportsOpenGlEs3(activity)) {
            uiState.value = uiState.value.copy(status = "هذا الجهاز لا يدعم OpenGL ES 3؛ سيعمل Vector Core.")
            return
        }
        if (enabled) {
            // Explicitly clearing the override makes the switch mean "use OpenGL now".
            JarvisFeatureFlags.setBoolean(activity, FeatureFlagKey.ZERO_GPU_OVERRIDE, false)
        }
        JarvisFeatureFlags.setCp07CoreMode(
            activity,
            if (enabled) Cp07CoreMode.ON else Cp07CoreMode.STATIC_VECTOR
        )
        flags.value = JarvisFeatureFlags.ensureLoaded(activity)
    }

    private fun onHomeEvent(event: LiquidHomeEvent) {
        activity.runOnUiThread {
            if (released) return@runOnUiThread
            if (event.kind == LiquidHomeEventKind.AUDIO) {
                if (!LiquidPresentationPolicy.shouldAcceptAudio(
                    event.audioGeneration,
                    acceptedAudioGeneration,
                    resumed.value
                )) return@runOnUiThread
                audioRms.floatValue = LiquidPresentationPolicy.boundedAudioRms(event.audioRms)
                return@runOnUiThread
            }
            if (event.kind == LiquidHomeEventKind.CHAT && event.text.isBlank()) {
                return@runOnUiThread
            }
            val old = uiState.value
            val next = when (event.kind) {
                LiquidHomeEventKind.CHAT -> old.copy(
                    messages = (old.messages + LiquidChatMessage(
                        id = nextMessageId++,
                        text = event.text,
                        isUser = event.isUser,
                        isError = event.isError
                    )).takeLast(50),
                    thinking = null,
                    status = null
                )
                LiquidHomeEventKind.THINKING -> old.copy(
                    thinking = event.text.takeIf { it.isNotBlank() },
                    status = if (event.text.isBlank()) old.status else null
                )
                LiquidHomeEventKind.STATUS -> old.copy(
                    thinking = null,
                    status = event.text
                )
                LiquidHomeEventKind.VOICE_TEXT -> old.copy(
                    thinking = null,
                    commandText = event.text,
                    status = "التقطت: «${event.text}» — راجع ثم أرسل."
                )
                LiquidHomeEventKind.APPROVAL -> old.copy(
                    thinking = null,
                    pendingPrompt = event.text.takeIf { it.isNotBlank() }
                )
                LiquidHomeEventKind.CORE_STATE -> old.copy(
                    coreState = event.coreState,
                    corePresentation = event.corePresentation
                        ?: CoreC7PresentationPolicy.withSystemState(old.corePresentation, event.coreState)
                )
                LiquidHomeEventKind.AUDIO -> old
            }
            uiState.value = next
        }
    }

    fun setCommandText(value: String) {
        uiState.value = uiState.value.copy(commandText = value)
    }

    fun sendCommand() {
        val command = uiState.value.commandText.trim()
        if (command.isEmpty()) {
            uiState.value = uiState.value.copy(status = "اكتب أمرًا أو استخدم الإدخال الصوتي أولًا.")
            return
        }
        uiState.value = uiState.value.copy(
            commandText = "",
            status = null
        )
        homeController.runCommandText(command)
        refresh()
    }

    fun confirmPending() {
        if (uiState.value.pendingPrompt.isNullOrBlank()) {
            uiState.value = uiState.value.copy(status = "لا توجد موافقة معلقة حاليًا.")
            return
        }
        val accepted = homeController.confirmPendingForCompose()
        val current = uiState.value
        uiState.value = current.copy(
            // The card closes only after the legacy button actually performed the click.
            pendingPrompt = if (accepted) null else current.pendingPrompt,
            status = if (accepted) null else "تعذر تأكيد الموافقة؛ راجع الطلب أو اطلب أمرًا جديدًا."
        )
    }

    fun requestMicrophone() {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            homeController.startVoiceCapture()
        } else {
            activity.launchers.micPerm.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun openAssist() {
        val mode = VoiceEngineRouter.getEffectiveMode(activity)
        activity.startActivity(
            Intent(activity, JarvisAssistActivity::class.java).apply {
                putExtra("preferred_voice_mode", mode.name)
            }
        )
    }

    /** Reuses an existing controller action without making its XML visible. */
    fun legacyClick(id: Int) {
        val view = activity.findViewById<View?>(id)
        if (view == null) {
            uiState.value = uiState.value.copy(status = "هذا الإجراء غير متوفر في النسخة الحالية.")
            return
        }
        if (!view.performClick()) {
            uiState.value = uiState.value.copy(status = "الإجراء غير متاح حاليًا.")
        }
    }

    fun openInbox() = InteractiveInboxSheet.show(activity) { refresh() }
    fun openTasks() = UnifiedTaskCenterSheet.show(activity) { refresh() }
    fun openReminders() = SmartReminderEngine.showRemindersSheet(activity) { refresh() }
    fun openMemory() = MemoryReviewSheet.show(activity) { refresh() }
    fun openGroups(profile: String) = whatsAppController.showManageGroupsDialog(profile)
    fun openAutoReply() = AutoReplyRulesSheet.show(activity) { refresh() }
    fun openSupplierRelay() = SupplierRelaySheet.show(activity) { refresh() }
    fun openPhotoScan() = toolsController.runPhotoScan()

    fun openCampaignPicker() {
        activity.launchers.campaignMediaPicker.launch(arrayOf("image/*", "video/*"))
    }

    fun saveAiConfig(model: String, dailyLimit: Int, redactPhones: Boolean, apiKey: String): Boolean =
        saveAiConfigDetailed(model, dailyLimit, redactPhones, apiKey).success

    fun saveAiConfigDetailed(
        model: String,
        dailyLimit: Int,
        redactPhones: Boolean,
        apiKey: String
    ): AiConfigSaveResult {
        val result = runCatching {
            systemController.saveAiConfigDetailed(model, dailyLimit, redactPhones, apiKey)
        }.getOrElse { error ->
            AiConfigSaveResult(
                success = false,
                message = "تعذر الحفظ عبر إعدادات النظام: ${error.message ?: "خطأ غير معروف"}"
            )
        }
        uiState.value = uiState.value.copy(status = result.message)
        return result
    }

    fun clearApiKey(): Boolean {
        val cleared = runCatching { systemController.clearApiKey() }.getOrDefault(false)
        uiState.value = uiState.value.copy(
            status = if (cleared) "تم حذف مفتاح Gemini من الجهاز." else "تعذر حذف المفتاح عبر إعدادات النظام."
        )
        return cleared
    }

    fun exportBackup(passphrase: String): Boolean {
        if (passphrase.length < 6) {
            uiState.value = uiState.value.copy(status = "استخدم 6 أحرف على الأقل لكلمة نسخة الاحتياط.")
            return false
        }
        val started = runCatching { systemController.exportBackup(passphrase) }.getOrDefault(false)
        uiState.value = uiState.value.copy(
            status = if (started) "طلب النسخة المشفرة قُبل؛ تابع إشعار النظام." else "تعذر بدء النسخة الاحتياطية."
        )
        return started
    }

    fun requestRestore(passphrase: String): Boolean {
        if (passphrase.length < 6) {
            uiState.value = uiState.value.copy(status = "أدخل كلمة نسخة الاحتياط أولًا.")
            return false
        }
        val started = runCatching { systemController.restoreBackup(passphrase) }.getOrDefault(false)
        uiState.value = uiState.value.copy(
            status = if (started) "جارٍ فتح اختيار ملف النسخة…" else "تعذر بدء استعادة النسخة."
        )
        return started
    }

    fun release() {
        if (released) return
        released = true
        resumed.value = false
        homeController.composePresentationActive = false
        audioRms.floatValue = 0f
        homeController.liquidEventListener = null
        JarvisFeatureFlags.removeListener(featureFlagListener)
        composeView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        composeView = null
        legacyRoot.visibility = View.VISIBLE
        homeController.restoreLegacyPresentation()
        activity.applyNavVisibility(JarvisFeatureFlags.ensureLoaded(activity))
    }
}
