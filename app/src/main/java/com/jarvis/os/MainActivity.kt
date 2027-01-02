package com.jarvis.os

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), MainUiHost {

    override val activity: AppCompatActivity get() = this
    override lateinit var launchers: ActivityLaunchers
        private set

    private lateinit var tvStatusPills: TextView
    private lateinit var tabHome: View
    private lateinit var tabWhatsapp: ScrollView
    private lateinit var tabTools: ScrollView
    private lateinit var tabSystem: ScrollView

    private lateinit var homeController: HomeTabController
    lateinit var whatsAppController: WhatsAppTabController
        private set
    private lateinit var toolsController: ToolsTabController
    private lateinit var systemController: SystemTabController

    private var currentTabIdx: Int = 0
    private var pendingUpdateApk: File? = null
    private var skipNextResumeRefresh = false
    private var featureFlagsListener: ((FeatureFlagKey, FeatureFlagsSnapshot) -> Unit)? = null
    private var liquidComposeBridge: LiquidComposeBridge? = null

    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshDashboard()
        JarvisExecutors.uiDb.execute { JarvisDb.getInstance(applicationContext).pruneOldDataIfDue(applicationContext, 60) }
        OnboardingDialog.showIfFirstRun(this)
    }

    private val voiceActivityLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            val heard = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (heard.isNotEmpty()) homeController.onVoiceResult(heard)
        }
    }

    private val deployZipPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) systemController.handleDeployZipPicked(uri)
    }

    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) homeController.startVoiceCapture() else toast("إذن الميكروفون مطلوب للإدخال الصوتي")
    }

    private val mediaPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) toolsController.runPhotoScan() else toast("إذن الوصول للصور مطلوب لفحص الاستوديو")
    }

    private val trashLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            toast("تم نقل الصور المحددة لسلة المحذوفات ✅")
            toolsController.runPhotoScan()
        } else {
            toast("تم إلغاء الحذف.")
        }
    }

    private val callPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val sims = DualSimCallManager.getAvailableSims(this)
        val hasPhone = DualSimCallManager.hasCallPermissions(this)
        val hasContacts = PhoneContactsHelper.hasReadContactsPermission(this)
        if (!hasPhone || !hasContacts) {
            toast("افتح الأذونات ← فعّل «الهاتف» و«جهات الاتصال» يدوياً (قيد أندرويد 15)")
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        val simText = if (sims.isEmpty()) "لم يُمنح إذن قراءة الشرائح بعد." else sims.joinToString(" • ") { "SIM ${it.slotNumber}: ${it.label}" }
        showResultBanner("حالة الشريحتين: $simText")
        refreshDashboard()
    }

    private val twinFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            VoiceNoteAnalyzer.saveTwinTreeUri(this, uri)
            toast("تم ربط مجلد صوتيات المنسوخ بنجاح ✅")
            refreshDashboard()
        } catch (t: Throwable) {
            toast("تعذّر ربط المجلد: ${t.message}")
        }
    }

    private val campaignMediaPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        whatsAppController.confirmAndLaunchCampaign(uri)
    }

    private val importProfilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        JarvisExecutors.uiDb.execute {
            val msg = try {
                val stream = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("تعذّر فتح ملف JSON.")
                PlaybookEngine.importProfileJson(applicationContext, stream)
            } catch (t: Throwable) {
                "فشل استيراد الملف: ${t.message}"
            }
            runUiSafe {
                showResultBanner(msg)
                refreshDashboard()
            }
        }
    }

    private val restorePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val pass = getBackupPassphrase()
        if (pass.length < 6) {
            toast("أدخل كلمة مرور النسخة في الخانة أولاً (6 أحرف على الأقل)")
            return@registerForActivityResult
        }
        showResultBanner("جاري فك التشفير واستعادة النسخة...")
        JarvisExecutors.cloudNet.execute {
            val msg = try {
                val stream = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("تعذّر فتح الملف المختار.")
                BackupManager.restoreEncryptedBackup(applicationContext, stream, pass)
            } catch (t: Throwable) {
                "فشلت الاستعادة: ${t.message}"
            }
            runUiSafe {
                showResultBanner(msg)
                refreshDashboard()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        launchers = ActivityLaunchers(
            notifPerm = notifPerm,
            voiceActivity = voiceActivityLauncher,
            deployZipPicker = deployZipPicker,
            micPerm = micPerm,
            mediaPerm = mediaPerm,
            trash = trashLauncher,
            callPerms = callPerms,
            twinFolderPicker = twinFolderPicker,
            campaignMediaPicker = campaignMediaPicker,
            importProfilePicker = importProfilePicker,
            restorePicker = restorePicker
        )

        tvStatusPills = findViewById(R.id.tvStatusPills)
        findViewById<View?>(R.id.statusPillButton)?.setOnClickListener { showQuickStatusSheet() }
        tvStatusPills.setOnClickListener { showQuickStatusSheet() }

        val btnTopMenu = findViewById<View?>(R.id.btnTopMenu)
        val btnTopProfile = findViewById<View?>(R.id.btnTopProfile)
        val btnDockHome = findViewById<View?>(R.id.btnDockHome)
        val btnDockTools = findViewById<View?>(R.id.btnDockTools)
        listOfNotNull(btnTopMenu, btnTopProfile, btnDockHome, btnDockTools).forEach {
            JarvisMotion.applyJarvisPressFeedback(it)
        }
        btnTopMenu?.setOnClickListener { selectTab(if (currentTabIdx == 3) 0 else 3) }
        btnTopProfile?.setOnClickListener { showQuickStatusSheet() }
        btnDockHome?.setOnClickListener { selectTab(0) }
        btnDockTools?.setOnClickListener { selectTab(2) }

        tabHome = findViewById(R.id.tabHome)
        tabWhatsapp = findViewById(R.id.tabWhatsapp)
        tabTools = findViewById(R.id.tabTools)
        tabSystem = findViewById(R.id.tabSystem)

        homeController = HomeTabController(this, tabHome)
        whatsAppController = WhatsAppTabController(this, tabWhatsapp)
        toolsController = ToolsTabController(this, tabTools)
        systemController = SystemTabController(this, tabSystem)

        applyEdgeToEdgeInsets()
        wireTabs()

        homeController.bind()
        val workspace = SessionWorkspace(this, homeController.etCommand)
        homeController.onShareToWorkspace={ text->
            val accepted=workspace.appendReference(1,"Source: Android share (user approved)\n"+text)
            if(accepted) workspace.open()
            accepted
        }
        val hub=UnifiedHub(this,workspace,homeController.etCommand)
        workspace.openHub={hub.open()}
        findViewById<View>(R.id.workspaceOpen).apply{
            setOnClickListener { workspace.open() }
            setOnLongClickListener { hub.open(); true }
            contentDescription="مساحتي • اضغط مطولًا للمراكز / Workspace • long press for centers"
        }
        homeController.mountCp07OrganismOverlay()
        whatsAppController.attach()
        toolsController.bind()
        systemController.attach()

        tabHome.findViewById<View?>(R.id.btnExpandCommand)?.let { btnExpand ->
            JarvisMotion.applyJarvisPressFeedback(btnExpand)
            btnExpand.setOnClickListener {
                tabHome.findViewById<View?>(R.id.commandCapsuleHost)?.visibility = View.VISIBLE
                homeController.etCommand.requestFocus()
                val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.showSoftInput(homeController.etCommand, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }

        val flagListener: (FeatureFlagKey, FeatureFlagsSnapshot) -> Unit = { _, snap ->
            runUiSafe { applyNavVisibility(snap) }
        }
        featureFlagsListener = flagListener
        JarvisFeatureFlags.addListener(flagListener)
        applyNavVisibility(JarvisFeatureFlags.load(this))

        JarvisExecutors.uiDb.execute { PlaybookEngine.seedDefaultPlaybooksIfEmpty(applicationContext) }
        registerBackNavigation()
        homeController.handleIncomingShareIntent(intent)
        selectTab(0)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            JarvisExecutors.uiDb.execute { JarvisDb.getInstance(applicationContext).pruneOldDataIfDue(applicationContext, 60) }
            OnboardingDialog.showIfFirstRun(this)
        }

        skipNextResumeRefresh = true
        refreshDashboard()
        liquidComposeBridge = runCatching {
            LiquidComposeBridge.mount(
                activity = this,
                homeController = homeController,
                whatsAppController = whatsAppController,
                toolsController = toolsController,
                systemController = systemController
            )
        }.onFailure { error ->
            Log.w("JarvisLiquid", "Compose mount failed; retaining the legacy UI", error)
        }.getOrNull()
        applyNavVisibility(JarvisFeatureFlags.ensureLoaded(this))
    }

    private fun applyEdgeToEdgeInsets() {
        val rootContent = findViewById<View>(android.R.id.content)
        val mainRoot = findViewById<View?>(R.id.mainRootContainer)
        val topBar = findViewById<View?>(R.id.topBarContainer)
        val tabHost = findViewById<View?>(R.id.tabContentHost)
        val navBar = findViewById<View?>(R.id.navBarContainer)
        val floatingDock = findViewById<View?>(R.id.floatingDockContainer)
        val dockScrim = findViewById<View?>(R.id.dockScrimView)

        val topBarBaseTop = topBar?.paddingTop ?: 0
        val dockBaseBottomMargin = (floatingDock?.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0
        val scrimBaseHeight = dockScrim?.layoutParams?.height ?: 0

        ViewCompat.setOnApplyWindowInsetsListener(rootContent) { _, insets ->
            val topBars = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeBars = insets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val isClassicNav = JarvisFeatureFlags.ensureLoaded(this).cp07CoreMode == Cp07CoreMode.OFF_CLASSIC_NAV

            mainRoot?.setPadding(sysBars.left, 0, sysBars.right, 0)
            topBar?.setPadding(topBar.paddingLeft, topBarBaseTop + topBars.top, topBar.paddingRight, topBar.paddingBottom)

            if (imeVisible) {
                floatingDock?.visibility = View.GONE
                dockScrim?.visibility = View.GONE
                navBar?.visibility = View.GONE
                homeController.cp07OrbContainer?.visibility = View.GONE
                tabHost?.setPadding(0, 0, 0, maxOf(sysBars.bottom, imeBars.bottom))
            } else {
                tabHost?.setPadding(0, 0, 0, 0)
                navBar?.visibility = if (isClassicNav) View.VISIBLE else View.GONE
                navBar?.setPadding(navBar.paddingLeft, navBar.paddingTop, navBar.paddingRight, sysBars.bottom)
                val composeActive = homeController.composePresentationActive
                val showDock = !isClassicNav && !composeActive
                floatingDock?.visibility = if (showDock) View.VISIBLE else View.GONE
                dockScrim?.visibility = if (showDock) View.VISIBLE else View.GONE
                navBar?.visibility = if (isClassicNav && !composeActive) View.VISIBLE else View.GONE
                homeController.cp07OrbContainer?.visibility = if (composeActive) {
                    View.GONE
                } else if (showDock) View.VISIBLE else View.GONE

                (floatingDock?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    lp.bottomMargin = dockBaseBottomMargin + sysBars.bottom
                    floatingDock.layoutParams = lp
                }
                dockScrim?.layoutParams?.let { lp ->
                    lp.height = scrimBaseHeight + sysBars.bottom
                    dockScrim.layoutParams = lp
                }
            }
            homeController.cp07TypingBar?.onImeVisibilityChanged(imeVisible)
            insets
        }
    }

    internal fun applyNavVisibility(snap: FeatureFlagsSnapshot) {
        val isClassicNav = snap.cp07CoreMode == Cp07CoreMode.OFF_CLASSIC_NAV
        val composeActive = homeController.composePresentationActive
        findViewById<View?>(R.id.navBarContainer)?.visibility =
            if (isClassicNav && !composeActive) View.VISIBLE else View.GONE
        findViewById<View?>(R.id.floatingDockContainer)?.visibility =
            if (!isClassicNav && !composeActive) View.VISIBLE else View.GONE
        findViewById<View?>(R.id.dockScrimView)?.visibility =
            if (!isClassicNav && !composeActive) View.VISIBLE else View.GONE
    }

    private fun wireTabs() {
        val tabs = listOf<View>(
            findViewById(R.id.btnTabHome),
            findViewById(R.id.btnTabWa),
            findViewById(R.id.btnTabTools),
            findViewById(R.id.btnTabSystem)
        )
        tabs.forEachIndexed { idx, view ->
            JarvisMotion.applyJarvisPressFeedback(view)
            view.setOnClickListener { selectTab(idx) }
        }
    }

    override fun selectTab(index: Int) {
        val idx = index.coerceIn(0, 3)
        currentTabIdx = idx
        liquidComposeBridge?.selectTab(idx)
        homeController.cp07OrbController?.syncSelectedTab(idx)
        val views = listOf(tabHome, tabWhatsapp, tabTools, tabSystem)
        val pills = listOf<FrameLayout?>(
            findViewById(R.id.navPillHome),
            findViewById(R.id.navPillWa),
            findViewById(R.id.navPillTools),
            findViewById(R.id.navPillSystem)
        )
        val icons = listOf<ImageView?>(
            findViewById(R.id.navIconHome),
            findViewById(R.id.navIconWa),
            findViewById(R.id.navIconTools),
            findViewById(R.id.navIconSystem)
        )
        val labels = listOf<TextView?>(
            findViewById(R.id.navLabelHome),
            findViewById(R.id.navLabelWa),
            findViewById(R.id.navLabelTools),
            findViewById(R.id.navLabelSystem)
        )
        val activePill = ColorStateList.valueOf(Color.parseColor("#16253A"))
        val idlePill = ColorStateList.valueOf(Color.TRANSPARENT)
        val activeTint = ContextCompat.getColor(this, R.color.jarvis_accent_primary)
        val idleTint = ContextCompat.getColor(this, R.color.jarvis_ink_muted)

        for (i in views.indices) {
            val active = i == idx
            views[i].visibility = if (active) View.VISIBLE else View.GONE
            pills[i]?.backgroundTintList = if (active) activePill else idlePill
            icons[i]?.imageTintList = ColorStateList.valueOf(if (active) activeTint else idleTint)
            labels[i]?.setTextColor(if (active) activeTint else idleTint)
        }

        findViewById<TextView?>(R.id.tvTopCenterTitle)?.let { title ->
            if (idx == 0) {
                title.alpha = 0f
                title.text = ""
            } else {
                title.text = when (idx) {
                    1 -> "موافقات واتساب"
                    2 -> "العمليات والأدوات"
                    else -> "النظام"
                }
                title.alpha = 1f
            }
        }
        findViewById<View?>(R.id.btnDockHome)?.isSelected = (idx == 0)
        findViewById<View?>(R.id.btnDockTools)?.isSelected = (idx == 2)
        pills.getOrNull(idx)?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun registerBackNavigation() {
        val callback = object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val orbOpen = !homeController.composePresentationActive &&
                    homeController.cp07OrbController?.isCoreExpanded() == true
                when (BackNavStateMachine.resolve(orbOpen, currentTabIdx)) {
                    BackNavAction.CLOSE_CP07 -> homeController.cp07OrbController?.closeCore()
                    BackNavAction.GO_HOME -> selectTab(0)
                    BackNavAction.EXIT -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, callback)
    }

    private fun showQuickStatusSheet() {
        val health = SystemHealthGuard.check(this)
        val verName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "2.8.0"
        }.getOrDefault("2.8.0")
        val sub = "البطارية: ${health.batteryPct}% • الحرارة: ${"%.1f".format(Locale.US, health.tempC)}°C • v$verName"

        ObsidianBottomSheet.show(this, "حالة جارفيس السريعة", sub) { h ->
            val actions: List<Pair<String, () -> Unit>> = listOf(
                "🗄️ خزنة العمل (IMPORTO / Y-SHOP)" to { EntityVaultHubSheet.show(this) },
                "📒 سجل الصفقات" to { ShadowDealLedgerSheet.show(this) },
                "⚡ مركز المهام والتذكيرات" to { UnifiedTaskCenterSheet.show(this) { refreshDashboard() } },
                "🔄 تصفير خرائط الصفحات" to { showResultBanner(AppPageMapEngine.resetAllApps(this)) },
                "⚙️ معالج الإعداد والأذونات" to { OnboardingDialog.show(this) }
            )
            actions.forEach { (label, action) ->
                val row = ObsidianSheetFactory.row(this, label) {
                    h.dialog.dismiss()
                    action()
                }
                h.contentContainer.addView(row)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        homeController.handleIncomingShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        AlarmReceiver.recoverOnResume(applicationContext)
        val app = applicationContext
        JarvisExecutors.uiDb.execute { runCatching { AmbientDeviceRuleRuntime.refresh(app) } }
        homeController.onResume(JarvisFeatureFlags.load(this))
        liquidComposeBridge?.onResume()
        pendingUpdateApk?.let { apk ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && packageManager.canRequestPackageInstalls()) {
                pendingUpdateApk = null
                toast(GitHubSelfDeployer.launchApkInstaller(this, apk))
            }
        }
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
        } else {
            refreshDashboard()
        }
    }

    override fun onPause() {
        liquidComposeBridge?.onPause()
        homeController.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        homeController.onWindowFocusChanged(hasFocus)
    }

    override fun onDestroy() {
        featureFlagsListener?.let { JarvisFeatureFlags.removeListener(it) }
        liquidComposeBridge?.release()
        liquidComposeBridge = null
        homeController.release()
        systemController.release()
        super.onDestroy()
    }

    override fun runUiSafe(block: () -> Unit) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    override fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun showResultBanner(msg: String) = homeController.showResultBanner(msg)
    override fun showResponse(res: CommandResponse) = homeController.showResponse(res)
    override fun runCommandText(cmd: String) = homeController.runCommandText(cmd)
    override fun getBackupPassphrase(): String = systemController.getBackupPassphrase()
    override fun setPendingUpdateApk(file: File?) { pendingUpdateApk = file }
    override fun getPendingUpdateApk(): File? = pendingUpdateApk

    override fun refreshDashboard() {
        val appCtx = applicationContext
        JarvisExecutors.uiDb.execute {
            val db = JarvisDb.getInstance(appCtx)
            val pm = appCtx.getSystemService(POWER_SERVICE) as PowerManager
            val batOk = pm.isIgnoringBatteryOptimizations(appCtx.packageName)
            val health = SystemHealthGuard.check(appCtx)
            val allFilesOk = if (VoiceNoteAnalyzer.hasAllFilesAccess()) "مفعّل ✅" else "غير مفعّل"
            val twinLinked = if (VoiceNoteAnalyzer.getTwinTreeUri(appCtx) != null) "مربوط ✅" else "غير مربوط"
            val unhandledCnt = db.unhandledCount()
            val memCnt = db.memoryCount()
            val pendingTasks = db.getPendingScheduledTasks().size
            val offlineMode = JarvisFeatureFlags.ensureLoaded(appCtx).offlineAssistantMode
            val hasKey = SecureVault.hasApiKey(appCtx)
            val used = db.getApiUsageToday(GeminiClient.todayPacificKey())
            val limit = SecureVault.getDailyLimit(appCtx)
            val primaryCnt = db.countWaGroups("PRIMARY", onlyEnabled = true)
            val twinCnt = db.countWaGroups("TWIN", onlyEnabled = true)
            val activeCamp = db.getLatestActiveCampaign()
            var doneChunks = 0
            var totalChunks = 0
            val campLine = if (activeCamp != null) {
                val (d, t) = db.getCampaignProgress(activeCamp.id)
                doneChunks = d
                totalChunks = t
                val profAr = if (activeCamp.accountProfile == "TWIN") "المنسوخ" else "الأساسي"
                val stAr = when (activeCamp.status) {
                    "RUNNING" -> "قيد التنفيذ"
                    "PAUSED" -> "متوقفة مؤقتاً"
                    "DONE" -> "مكتملة"
                    else -> activeCamp.status
                }
                "حملة #${activeCamp.id} ($profAr): $d من $t ($stAr)"
            } else {
                "لا توجد حملة نشطة"
            }

            runUiSafe {
                val healthEval = HealthSeverityPolicy.evaluate(
                    tempC = health.tempC,
                    batteryPct = health.batteryPct,
                    voltageMv = health.voltageMv,
                    charging = health.charging,
                    hardStop = health.hardStop,
                    batteryOptExempt = batOk,
                    healthOk = health.ok
                )
                val allCoreOk = JarvisState.nlsLiveConnected && JarvisState.a11yLiveConnected && healthEval.dotEmoji == "🟢"
                tvStatusPills.text = when {
                    healthEval.dotEmoji == "🔴" -> "تنبيه حرارة/بطارية"
                    offlineMode -> "محلي • $memCnt ذاكرة • $pendingTasks مهام"
                    !JarvisState.nlsLiveConnected || !JarvisState.a11yLiveConnected -> "إعداد مطلوب"
                    allCoreOk -> "جاهز • ${health.batteryPct}%"
                    else -> "نشط • ${health.batteryPct}%"
                }
                val dotColor = ContextCompat.getColor(
                    this,
                    when {
                        healthEval.dotEmoji == "🔴" -> R.color.jarvis_accent_danger
                        !JarvisState.nlsLiveConnected || !JarvisState.a11yLiveConnected || healthEval.dotEmoji == "🟠" -> R.color.jarvis_accent_warning
                        else -> R.color.jarvis_accent_success
                    }
                )
                tvStatusPills.compoundDrawableTintList = ColorStateList.valueOf(dotColor)

                whatsAppController.updateStats(
                    unhandledCnt = unhandledCnt,
                    memCnt = memCnt,
                    allFilesOk = allFilesOk,
                    twinLinked = twinLinked,
                    primaryCnt = primaryCnt,
                    twinCnt = twinCnt,
                    campLine = campLine,
                    doneChunks = doneChunks,
                    totalChunks = totalChunks
                )
                systemController.updateStats(health, batOk, hasKey, used, limit)
                toolsController.refreshBadges()
            }
        }
        liquidComposeBridge?.refresh()
    }
}
