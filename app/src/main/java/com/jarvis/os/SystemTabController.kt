package com.jarvis.os

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Modular controller for Tab 4 (System: Health & AI Quota Summary Card, Permissions & Services,
 * AI & Voice Engine config, Feature Flags mount, Backup/Restore/Update, and collapsed Dev/Support drawer
 * with GitHub self-deploy, diagnostics, and WA UI Probe).
 */
class SystemTabController(
    private val host: MainUiHost,
    private val root: ScrollView
) {
    private val deployExecutor = Executors.newSingleThreadExecutor()
    private val deployInProgress = AtomicBoolean(false)

    private val tvHealthBattery: TextView? = root.findViewById(R.id.tvHealthBattery)
    private val tvHealthTempPill: TextView? = root.findViewById(R.id.tvHealthTempPill)
    private val tvAiStatus: TextView? = root.findViewById(R.id.tvAiStatus)
    private val quotaProgressBar: ProgressBar? = root.findViewById(R.id.quotaProgressBar)
    private val tvQuotaLabel: TextView? = root.findViewById(R.id.tvQuotaLabel)
    private val tvProbeStatus: TextView? = root.findViewById(R.id.tvProbeStatus)

    private val etGeminiKey: EditText? = root.findViewById(R.id.etGeminiKey)
    private val etModelName: EditText? = root.findViewById(R.id.etModelName)
    private val etDailyLimit: EditText? = root.findViewById(R.id.etDailyLimit)
    private val etBackupPass: EditText? = root.findViewById(R.id.etBackupPass)
    private val cbRedactPhones: CheckBox? = root.findViewById(R.id.cbRedactPhones)
    private val cbHealthOverride: CheckBox? = root.findViewById(R.id.cbHealthOverride)
    private val cbQuietHours: CheckBox? = root.findViewById(R.id.cbQuietHours)
    private val cbDailyDigest: CheckBox? = root.findViewById(R.id.cbDailyDigest)
    private val swCursorEnabled: SwitchCompat? = root.findViewById(R.id.swCursorEnabled)
    private val swCursorFastMode: SwitchCompat? = root.findViewById(R.id.swCursorFastMode)

    private val btnOpenNls: Button? = root.findViewById(R.id.btnOpenNls)
    private val btnOpenA11y: Button? = root.findViewById(R.id.btnOpenA11y)
    private val btnBattery: Button? = root.findViewById(R.id.btnBattery)

    private val etGithubRepo: EditText? = root.findViewById(R.id.etGithubRepo)
    private val etGithubToken: EditText? = root.findViewById(R.id.etGithubToken)
    private val tvGithubDeployStatus: TextView? = root.findViewById(R.id.tvGithubDeployStatus)
    private val btnDeployZipGithub: Button? = root.findViewById(R.id.btnDeployZipGithub)

    fun attach() {
        loadInitialConfig()
        wirePermissionsAndServices()
        wireAiAndVoiceConfig()
        wireFeatureFlags()
        wireBackupAndUpdate()
        wireDevDrawer()
        applyPressFeedback()
    }

    private fun applyPressFeedback() {
        val ids = intArrayOf(
            R.id.btnStartSentinel, R.id.btnOpenNls, R.id.btnOpenA11y, R.id.btnBattery,
            R.id.btnSetDefaultAssistant, R.id.btnLaunchAssistNow,
            R.id.btnOnboardingWizard, R.id.btnPrivacyTrust,
            R.id.btnSaveAiConfig, R.id.btnClearGeminiKey,
            R.id.btnExportBackup, R.id.btnRestoreBackup, R.id.btnCheckUpdate,
            R.id.btnSaveGithubToken, R.id.btnTestGithubToken, R.id.btnDeployZipGithub,
            R.id.btnShowAudit, R.id.btnShowDiagnostics, R.id.btnCopyDevSnapshot,
            R.id.btnArmWaProbe, R.id.btnTestShareChooser, R.id.btnCopyProbeReport
        )
        for (id in ids) {
            root.findViewById<View?>(id)?.let { JarvisMotion.applyJarvisPressFeedback(it) }
        }
    }

    private fun loadInitialConfig() {
        val act = host.activity
        etModelName?.setText(SecureVault.getModelName(act))
        etDailyLimit?.setText(SecureVault.getDailyLimit(act).toString())
        cbRedactPhones?.isChecked = SecureVault.isRedactPhonesEnabled(act)
        cbHealthOverride?.isChecked = SecureVault.isHealthOverrideEnabled(act)
        cbQuietHours?.isChecked = SecureVault.isQuietHoursEnabled(act)
        cbDailyDigest?.isChecked = SecureVault.isDigestEnabled(act)
        swCursorEnabled?.isChecked = SecureVault.isCursorOverlayEnabled(act)
        swCursorFastMode?.isChecked = SecureVault.isCursorFastMode(act)
        AiCursorOverlay.syncFromVault(act)

        etGithubRepo?.setText(SecureVault.getGithubRepo(act))
        if (SecureVault.hasGithubToken(act)) {
            tvGithubDeployStatus?.text =
                "رمز GitHub محفوظ ومشفّر داخل خزنة الجهاز ✅ — المستودع: ${SecureVault.getGithubRepo(act)}"
        }
    }

    private fun wirePermissionsAndServices() {
        val act = host.activity
        root.findViewById<Button?>(R.id.btnStartSentinel)?.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(act, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                host.launchers.notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            SentinelForegroundService.start(act)
            JarvisNotificationService.requestRebindSafe(act)
            host.refreshDashboard()
        }

        btnOpenNls?.setOnClickListener {
            act.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btnOpenA11y?.setOnClickListener {
            act.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btnBattery?.setOnClickListener {
            try {
                act.startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${act.packageName}")
                    )
                )
            } catch (_: Throwable) {
                act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        root.findViewById<Button?>(R.id.btnSetDefaultAssistant)?.setOnClickListener {
            try {
                act.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                host.toast("اختر «تطبيق المساعد الرقمي» ← JARVIS OS")
            } catch (_: Throwable) {
                try {
                    act.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                    host.toast("اختر «تطبيق المساعد الرقمي» ← JARVIS OS")
                } catch (_: Throwable) {
                    act.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        }

        root.findViewById<Button?>(R.id.btnLaunchAssistNow)?.setOnClickListener {
            act.startActivity(Intent(act, JarvisAssistActivity::class.java))
        }

        root.findViewById<Button?>(R.id.btnOnboardingWizard)?.setOnClickListener {
            OnboardingDialog.show(act)
        }
        root.findViewById<Button?>(R.id.btnPrivacyTrust)?.setOnClickListener {
            PrivacyTrustDialog.show(act)
        }
    }

    private fun wireAiAndVoiceConfig() {
        val act = host.activity
        root.findViewById<Button?>(R.id.btnSaveAiConfig)?.setOnClickListener {
            saveAiConfigFromViews()
        }

        cbHealthOverride?.setOnCheckedChangeListener { _, isChecked ->
            SecureVault.setHealthOverrideEnabled(act, isChecked)
            host.refreshDashboard()
        }
        cbQuietHours?.setOnCheckedChangeListener { _, isChecked ->
            SecureVault.saveQuietHours(act, isChecked, 23, 7)
            host.refreshDashboard()
        }
        cbDailyDigest?.setOnCheckedChangeListener { _, isChecked ->
            SecureVault.saveDigestConfig(act, isChecked, 8)
            if (isChecked) SchedulerManager.scheduleDailyDigest(act, 8)
            else SchedulerManager.cancelDailyDigest(act)
        }
        swCursorEnabled?.setOnCheckedChangeListener { _, isChecked ->
            SecureVault.setCursorOverlayEnabled(act, isChecked)
            AiCursorOverlay.syncFromVault(act)
        }
        swCursorFastMode?.setOnCheckedChangeListener { _, isChecked ->
            SecureVault.setCursorFastMode(act, isChecked)
            AiCursorOverlay.syncFromVault(act)
        }

        root.findViewById<Button?>(R.id.btnClearGeminiKey)?.setOnClickListener {
            clearApiKey()
        }
    }

    /** Boolean compatibility wrapper for callers that only need a complete-save decision. */
    fun saveAiConfig(model: String, dailyLimit: Int, redactPhones: Boolean, apiKey: String): Boolean =
        saveAiConfigDetailed(model, dailyLimit, redactPhones, apiKey).success

    /**
     * Compose AI settings are intentionally AI-only. Do not call saveAiConfigFromViews() here:
     * that legacy handler also rewrites health, quiet-hours, and digest preferences and schedules.
     */
    fun saveAiConfigDetailed(
        model: String,
        dailyLimit: Int,
        redactPhones: Boolean,
        apiKey: String
    ): AiConfigSaveResult {
        if (dailyLimit !in 1..5000) {
            return AiConfigSaveResult(false, "الحد اليومي يجب أن يكون بين 1 و5000.")
        }
        val act = host.activity
        val cleanKey = apiKey.trim()
        var keyWriteCompleted = false
        var configWriteCompleted = false
        try {
            if (cleanKey.isNotEmpty()) {
                keyWriteCompleted = SecureVault.saveApiKeySync(act, cleanKey)
                if (!keyWriteCompleted) {
                    return AiConfigSaveResult(false, "تعذر حفظ مفتاح API على الجهاز.")
                }
            }
            configWriteCompleted = SecureVault.saveConfigSync(act, model, dailyLimit, redactPhones)
            if (!configWriteCompleted) {
                return AiConfigSaveResult(
                    success = false,
                    message = if (keyWriteCompleted) {
                        "حُفظ المفتاح، لكن تعذر حفظ بقية إعدادات الذكاء الاصطناعي."
                    } else {
                        "تعذر حفظ إعدادات الذكاء الاصطناعي."
                    },
                    apiKeyWriteCompleted = keyWriteCompleted,
                    configWriteCompleted = false
                )
            }

            val expectedModel = model.trim().ifEmpty { SecureVault.DEFAULT_MODEL }
            val keyVerified = cleanKey.isEmpty() || SecureVault.getApiKey(act) == cleanKey
            val configVerified = SecureVault.getModelName(act) == expectedModel &&
                SecureVault.getDailyLimit(act) == dailyLimit &&
                SecureVault.isRedactPhonesEnabled(act) == redactPhones
            if (!keyVerified || !configVerified) {
                return AiConfigSaveResult(
                    success = false,
                    message = "اكتملت كتابة الإعدادات، لكن تعذر التحقق منها؛ راجع الحقول قبل المحاولة مرة أخرى.",
                    apiKeyWriteCompleted = keyWriteCompleted,
                    configWriteCompleted = true
                )
            }
        } catch (t: Throwable) {
            return AiConfigSaveResult(
                success = false,
                message = if (keyWriteCompleted) {
                    "حُفظ المفتاح، لكن حدث خطأ أثناء حفظ الإعدادات: ${t.message ?: "خطأ غير معروف"}"
                } else {
                    "فشل حفظ إعدادات الذكاء الاصطناعي: ${t.message ?: "خطأ غير معروف"}"
                },
                apiKeyWriteCompleted = keyWriteCompleted,
                configWriteCompleted = configWriteCompleted
            )
        }

        // Synchronize only the AI fields in the hidden XML controller. No system switch is
        // changed as a side effect of a Compose AI save.
        runCatching {
            etModelName?.setText(model)
            etDailyLimit?.setText(dailyLimit.toString())
            cbRedactPhones?.isChecked = redactPhones
            if (cleanKey.isNotEmpty()) etGeminiKey?.setText("")
            host.toast("تم حفظ إعدادات الذكاء الاصطناعي محليًا ✅")
            host.refreshDashboard()
        }
        return AiConfigSaveResult(
            success = true,
            message = "تم حفظ إعدادات الذكاء الاصطناعي محليًا.",
            apiKeyWriteCompleted = keyWriteCompleted,
            configWriteCompleted = true
        )
    }

    private fun saveAiConfigFromViews(): Boolean {
        val act = host.activity
        val keyInput = etGeminiKey?.text?.toString()?.trim().orEmpty()
        if (keyInput.isNotEmpty()) {
            try {
                SecureVault.saveApiKey(act, keyInput)
                etGeminiKey?.setText("")
            } catch (t: Throwable) {
                host.toast("فشل حفظ المفتاح: ${t.message}")
                return false
            }
        }
        val model = etModelName?.text?.toString().orEmpty()
        val limit = etDailyLimit?.text?.toString()?.toIntOrNull() ?: SecureVault.DEFAULT_DAILY_LIMIT
        val redact = cbRedactPhones?.isChecked == true
        val override = cbHealthOverride?.isChecked == true
        val quiet = cbQuietHours?.isChecked == true
        val digest = cbDailyDigest?.isChecked == true

        return try {
            SecureVault.saveConfig(act, model, limit, redact)
            SecureVault.setHealthOverrideEnabled(act, override)
            SecureVault.saveQuietHours(act, quiet, 23, 7)
            SecureVault.saveDigestConfig(act, digest, 8)
            if (digest) SchedulerManager.scheduleDailyDigest(act, 8)
            else SchedulerManager.cancelDailyDigest(act)
            host.toast("تم حفظ إعدادات الذكاء والنظام بأمان ✅")
            host.refreshDashboard()
            true
        } catch (t: Throwable) {
            host.toast("فشل حفظ الإعدادات: ${t.message}")
            false
        }
    }

    fun clearApiKey(): Boolean {
        return try {
            val cleared = SecureVault.clearApiKeySync(host.activity)
            if (!cleared) {
                host.toast("تعذر تأكيد حذف المفتاح من التخزين")
                return false
            }
            runCatching {
                host.toast("تم حذف مفتاح Gemini من الجهاز")
                host.refreshDashboard()
            }
            true
        } catch (t: Throwable) {
            host.toast("فشل حذف المفتاح: ${t.message}")
            false
        }
    }

    private fun wireFeatureFlags() {
        val act = host.activity
        val flagsHost = root.findViewById<ViewGroup?>(R.id.sysFeatureFlagsHost) ?: return
        runCatching {
            JarvisFeatureFlags.attachFeatureTogglesCard(act, flagsHost)
            (act as? MainActivity)?.let { mainAct ->
                NowContextStrip.attachProgressiveDiagnosticsCard(mainAct, flagsHost) {
                    VoicePackManagerDialog.show(mainAct)
                }
            }
        }
    }

    private fun wireBackupAndUpdate() {
        val act = host.activity
        root.findViewById<Button?>(R.id.btnCheckUpdate)?.setOnClickListener {
            UpdateChecker.checkLatestRelease(act)
        }

        root.findViewById<Button?>(R.id.btnExportBackup)?.setOnClickListener { view ->
            val pass = getBackupPassphrase()
            if (pass.length < 6) {
                host.showResultBanner("أدخل كلمة مرور 6 أحرف على الأقل")
                return@setOnClickListener
            }
            val button = view as Button
            val original = button.text
            button.isEnabled = false
            button.text = "جارٍ إنشاء النسخة…"
            JarvisExecutors.heavyMedia.execute {
                val result = runCatching { BackupManager.createEncryptedBackup(act.applicationContext, pass) }
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    button.isEnabled = true
                    button.text = original
                    result.onSuccess { file ->
                        runCatching {
                            val uri = FileProvider.getUriForFile(act, act.packageName+".fileprovider", file)
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            act.startActivity(Intent.createChooser(share, "حفظ نسخة JARVIS المشفرة"))
                        }.onFailure { host.showResultBanner("تعذر فتح المشاركة") }
                    }.onFailure { host.showResultBanner("فشل النسخ الاحتياطي") }
                }
            }
        }

        root.findViewById<Button?>(R.id.btnRestoreBackup)?.setOnClickListener {
            val pass = getBackupPassphrase()
            if (pass.length < 6) {
                host.showResultBanner("أدخل كلمة مرور النسخة أولاً (6 أحرف على الأقل)")
                return@setOnClickListener
            }
            host.launchers.restorePicker.launch(arrayOf("*/*"))
        }
    }

    private fun wireDevDrawer() {
        val act = host.activity
        val header = root.findViewById<View?>(R.id.accDevDrawerHeader)
        val content = root.findViewById<View?>(R.id.accDevDrawerContent)
        val toggle = root.findViewById<TextView?>(R.id.tvAccDevToggle)
        header?.setOnClickListener {
            if (content != null) {
                val show = content.visibility != View.VISIBLE
                content.visibility = if (show) View.VISIBLE else View.GONE
                toggle?.text = if (show) "إخفاء ▴" else "عرض ▾"
            }
        }

        root.findViewById<Button?>(R.id.btnSaveGithubToken)?.setOnClickListener {
            val repo = etGithubRepo?.text?.toString()?.trim().orEmpty()
            val tok = etGithubToken?.text?.toString()?.trim().orEmpty()
            if (repo.isNotEmpty()) SecureVault.saveGithubRepo(act, repo)
            if (tok.isNotEmpty()) {
                try {
                    SecureVault.saveGithubToken(act, tok)
                    etGithubToken?.setText("")
                    tvGithubDeployStatus?.text = "تم حفظ رمز GitHub وتشفيره بأمان ✅"
                    host.toast("تم حفظ رمز GitHub بنجاح ✅")
                } catch (t: Throwable) {
                    host.toast("فشل حفظ الرمز: ${t.message}")
                }
            } else {
                tvGithubDeployStatus?.text = "تم تحديث اسم المستودع: ${SecureVault.getGithubRepo(act)}"
                host.toast("تم حفظ اسم المستودع ✅")
            }
        }

        root.findViewById<Button?>(R.id.btnTestGithubToken)?.setOnClickListener {
            if (deployInProgress.get()) {
                host.toast("انتظر اكتمال التحديث الجاري حالياً")
                return@setOnClickListener
            }
            tvGithubDeployStatus?.text = "جاري فحص الاتصال التجريبي بـ GitHub..."
            deployExecutor.execute {
                val (ok, msg) = GitHubSelfDeployer.testConnectionDryRun(act.applicationContext)
                host.runUiSafe {
                    tvGithubDeployStatus?.text = msg
                    host.toast(if (ok) "اتصال GitHub سليم ✅" else "فشل الفحص — راجع التفاصيل")
                }
            }
        }

        btnDeployZipGithub?.setOnClickListener {
            if (deployInProgress.get()) {
                host.toast("عملية تحديث قيد التنفيذ حالياً — انتظر اكتمالها")
                return@setOnClickListener
            }
            if (!SecureVault.hasGithubToken(act)) {
                host.toast("أضف واحفظ رمز الوصول الآمن لـ GitHub أولاً")
                return@setOnClickListener
            }
            host.launchers.deployZipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }

        root.findViewById<Button?>(R.id.btnShowAudit)?.setOnClickListener {
            val ctx = act.applicationContext
            JarvisExecutors.uiDb.execute {
                val logs = JarvisDb.getInstance(ctx).getRecentAuditLogs(25)
                val txt = if (logs.isEmpty()) "سجل القرارات فارغ حالياً."
                else logs.joinToString("\n") { "• $it" }
                host.runUiSafe {
                    AlertDialog.Builder(act)
                        .setTitle("سجل القرارات (${logs.size})")
                        .setMessage(txt)
                        .setPositiveButton("تم", null)
                        .show()
                }
            }
        }

        root.findViewById<Button?>(R.id.btnCopyDevSnapshot)?.setOnClickListener {
            val ctx = act.applicationContext
            JarvisExecutors.uiDb.execute {
                val ver = runCatching {
                    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "2.8.0"
                }.getOrDefault("2.8.0")
                val h = SystemHealthGuard.check(ctx)
                val vStr = if (h.voltageMv in 2500..4600) {
                    "${"%.2f".format(Locale.US, h.voltageMv / 1000.0f)}V"
                } else "N/A"
                val db = JarvisDb.getInstance(ctx)
                val audits = db.getRecentAuditLogs(10).joinToString("\n") { "  - $it" }.ifEmpty { "  (empty)" }
                val crashes = db.getRecentCrashes(8).joinToString("\n") { "  - $it" }.ifEmpty { "  (none)" }
                val snap = buildString {
                    appendLine("JARVIS Support Snapshot | v$ver")
                    appendLine("Supervisor: ${AutomationSupervisor.summary()} | Skydive: ${SkydiveEngine.state}")
                    appendLine("Health: ${h.batteryPct}% | $vStr | ${"%.1f".format(Locale.US, h.tempC)}°C | ok=${h.ok} (${h.reason})")
                    appendLine("SIMs:\n${DualSimCallManager.describeDetectedSims(ctx)}")
                    appendLine("Battery History:\n${SystemHealthGuard.formatBatteryHistory(ctx, 6)}")
                    appendLine("ExitInfo:\n${JarvisState.getExitReasonsSummary(ctx)}")
                    appendLine("DB Crashes:\n$crashes")
                    appendLine("Recent Audit:\n$audits")
                }
                host.runUiSafe {
                    ClipboardPulseObserver.markInternalCopy(snap)
                    val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("jarvis_dev_snapshot", snap))
                    host.toast("تم نسخ تقرير الدعم الفني (بدون أي مفاتيح) ✅")
                }
            }
        }

        root.findViewById<Button?>(R.id.btnShowDiagnostics)?.setOnClickListener {
            val ctx = act.applicationContext
            JarvisExecutors.uiDb.execute {
                val exits = JarvisState.getExitReasonsSummary(ctx)
                val crashes = JarvisState.crashLogFile(ctx).let {
                    if (it.exists()) it.readText().takeLast(900) else "لا توجد أعطال ✅"
                }
                val dbCrashes = JarvisDb.getInstance(ctx).getRecentCrashes(8).let {
                    if (it.isEmpty()) "لا توجد أخطاء مسجلة ✅" else it.joinToString("\n")
                }
                val sims = DualSimCallManager.describeDetectedSims(ctx)
                val batHist = SystemHealthGuard.formatBatteryHistory(ctx, 8)
                val sup = AutomationSupervisor.summary()
                val msg = "المشرف: $sup\n\n" +
                    "الشرائح المكتشفة:\n$sims\n\n" +
                    "منحنى فولتية البطارية:\n$batHist\n\n" +
                    "حالات الإغلاق:\n$exits\n\n" +
                    "أخطاء داخلية:\n$dbCrashes\n\n" +
                    "سجل الأعطال:\n$crashes"
                host.runUiSafe {
                    AlertDialog.Builder(act)
                        .setTitle("سجل الأعطال والتشخيص الشامل")
                        .setMessage(msg)
                        .setPositiveButton("تم", null)
                        .show()
                }
            }
        }

        root.findViewById<Button?>(R.id.btnArmWaProbe)?.setOnClickListener {
            if (!JarvisState.a11yLiveConnected) {
                host.toast("فعّل إذن الحماية (Accessibility) أولاً")
                return@setOnClickListener
            }
            if (WaUiProbe.isArmed()) {
                WaUiProbe.disarm()
                host.toast("تم إيقاف الفحص (${WaUiProbe.snapshotCount()} لقطة)")
            } else {
                WaUiProbe.arm()
                host.toast("الفحص نشط لـ 60 ثانية — افتح واتساب الآن")
            }
            host.refreshDashboard()
        }

        root.findViewById<Button?>(R.id.btnTestShareChooser)?.setOnClickListener {
            if (JarvisState.a11yLiveConnected && !WaUiProbe.isArmed()) WaUiProbe.arm()
            val testShare = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "تجربة فحص نافذة المشاركة")
            }
            act.startActivity(Intent.createChooser(testShare, "فحص نافذة المشاركة"))
            host.refreshDashboard()
        }

        root.findViewById<Button?>(R.id.btnCopyProbeReport)?.setOnClickListener {
            val report = WaUiProbe.buildReport()
            ClipboardPulseObserver.markInternalCopy(report)
            val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("jarvis_wa_probe", report))
            host.toast("تم نسخ التقرير للحافظة ✅ (${WaUiProbe.snapshotCount()} لقطة)")
        }
    }

    fun handleDeployZipPicked(uri: Uri) {
        if (!deployInProgress.compareAndSet(false, true)) {
            host.toast("عملية تحديث قيد التنفيذ حالياً — انتظر اكتمالها")
            return
        }
        val act = host.activity
        btnDeployZipGithub?.isEnabled = false
        tvGithubDeployStatus?.text = "بدء التحديث المباشر عبر GitHub..."
        deployExecutor.execute {
            try {
                val res = GitHubSelfDeployer.deployZipAndBuild(act.applicationContext, uri) { progress ->
                    host.runUiSafe { tvGithubDeployStatus?.text = progress }
                }
                host.runUiSafe {
                    tvGithubDeployStatus?.text = res.message
                    if (res.ok && res.apkFile != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            !act.packageManager.canRequestPackageInstalls()
                        ) {
                            host.setPendingUpdateApk(res.apkFile)
                        }
                        val instMsg = GitHubSelfDeployer.launchApkInstaller(act, res.apkFile)
                        host.toast(instMsg)
                    } else {
                        host.toast(res.message.lines().firstOrNull() ?: "تعذر التحديث المباشر")
                    }
                }
            } finally {
                deployInProgress.set(false)
                host.runUiSafe { btnDeployZipGithub?.isEnabled = true }
            }
        }
    }

    /** Compose entry points click the existing listeners so validation, sharing and restore stay here. */
    fun exportBackup(passphrase: String): Boolean {
        val passField = etBackupPass ?: return false
        val button = root.findViewById<Button?>(R.id.btnExportBackup) ?: return false
        if (!button.isEnabled) return false
        passField.setText(passphrase)
        return button.performClick()
    }

    fun restoreBackup(passphrase: String): Boolean {
        val passField = etBackupPass ?: return false
        val button = root.findViewById<Button?>(R.id.btnRestoreBackup) ?: return false
        if (!button.isEnabled) return false
        passField.setText(passphrase)
        return button.performClick()
    }

    fun getBackupPassphrase(): String = etBackupPass?.text?.toString().orEmpty()

    fun updateStats(
        health: HealthSnapshot,
        batOk: Boolean,
        hasKey: Boolean,
        used: Int,
        limit: Int
    ) {
        tvHealthBattery?.text = "البطارية: ${health.batteryPct}%"
        tvHealthTempPill?.text = "${"%.1f".format(Locale.US, health.tempC)}°C"
        val tempColor = ContextCompat.getColor(
            host.activity,
            when {
                health.tempC >= 43f || health.hardStop -> R.color.jarvis_accent_danger
                health.tempC >= 39f || !health.ok -> R.color.jarvis_accent_warning
                else -> R.color.jarvis_accent_success
            }
        )
        tvHealthTempPill?.setTextColor(tempColor)

        val successColor = ContextCompat.getColor(host.activity, R.color.jarvis_accent_success)
        val dangerColor = ContextCompat.getColor(host.activity, R.color.jarvis_accent_danger)
        val secondaryColor = ContextCompat.getColor(host.activity, R.color.jarvis_ink_secondary)

        val aiKeyLabel = if (hasKey) "المفتاح محفوظ" else "بدون مفتاح"
        val guardLabel = if (health.ok) "سليمة" else "تحذير"
        tvAiStatus?.text = "الذكاء: $aiKeyLabel • الحماية: $guardLabel (${health.reason})"
        tvAiStatus?.setTextColor(
            when {
                !health.ok -> dangerColor
                hasKey -> successColor
                else -> secondaryColor
            }
        )
        val safeLimit = limit.coerceAtLeast(1)
        val pct = ((used * 100) / safeLimit).coerceIn(0, 100)
        quotaProgressBar?.progress = pct
        tvQuotaLabel?.text = "استخدام اليوم: $used / $limit"

        if (WaUiProbe.isArmed()) {
            tvProbeStatus?.text = "الفحص نشط (متبقي ${WaUiProbe.remainingSeconds()}ث • لقطات: ${WaUiProbe.snapshotCount()})"
            tvProbeStatus?.setTextColor(successColor)
        } else {
            tvProbeStatus?.text = "فاحص واجهة الواتساب: متوقف • اللقطات: ${WaUiProbe.snapshotCount()}"
            tvProbeStatus?.setTextColor(secondaryColor)
        }

        btnOpenNls?.text = if (JarvisState.nlsLiveConnected) "الإشعارات • متصل" else "الإشعارات • غير متصل"
        btnOpenNls?.setTextColor(if (JarvisState.nlsLiveConnected) successColor else dangerColor)

        btnOpenA11y?.text = if (JarvisState.a11yLiveConnected) "الوصول • متصل" else "الوصول • غير متصل"
        btnOpenA11y?.setTextColor(if (JarvisState.a11yLiveConnected) successColor else dangerColor)

        btnBattery?.text = if (batOk) "البطارية • مستثنى" else "البطارية • مقيّد"
        btnBattery?.setTextColor(if (batOk) successColor else dangerColor)
    }

    fun release() {
        deployExecutor.shutdownNow()
    }
}
