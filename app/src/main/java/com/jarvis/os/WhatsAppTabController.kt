package com.jarvis.os

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

/**
 * Modular controller for Tab 2 (WhatsApp Hub: Silent Inbox, Auto-Reply & Supplier Relay Hub,
 * Status Campaigns & Groups, Voice Note Analyzer, and WaCommerceController delegation).
 * All JarvisDb calls are offloaded to JarvisExecutors.uiDb + host.runUiSafe.
 */
class WhatsAppTabController(
    private val host: MainUiHost,
    private val root: ScrollView
) {
    // Public hooks for Agent 3 (Auto-Reply Rules Sheet & Supplier Relay Sheet)
    var onAutoReplyMasterChanged: ((Boolean) -> Unit)? = null
    var onOpenAutoReplyRules: (() -> Unit)? = null
    var onOpenSupplierRelay: (() -> Unit)? = null

    private var suppressAutoReplySwitch = false

    private val tvInboxSummary: TextView? = root.findViewById(R.id.tvInboxSummary)
    private val tvCampaignStatus: TextView? = root.findViewById(R.id.tvCampaignStatus)
    private val tvVoiceAccessStatus: TextView? = root.findViewById(R.id.tvVoiceAccessStatus)
    private val campaignProgressBar: ProgressBar? = root.findViewById(R.id.campaignProgressBar)
    private val btnStopAutomation: Button? = root.findViewById(R.id.btnStopAutomation)
    private val rgWaAccount: RadioGroup? = root.findViewById(R.id.rgWaAccount)
    private val etCampaignCaption: EditText? = root.findViewById(R.id.etCampaignCaption)
    private val cbTeachFirstChunk: CheckBox? = root.findViewById(R.id.cbTeachFirstChunk)

    // Agent 3 Auto-Reply & Supplier Relay Hub widgets
    private val swAutoReplyMaster: SwitchCompat? = root.findViewById(R.id.swAutoReplyMaster)
    private val tvAutoReplySummary: TextView? = root.findViewById(R.id.tvAutoReplySummary)
    private val tvSupplierRelaySummary: TextView? = root.findViewById(R.id.tvSupplierRelaySummary)
    private val btnOpenAutoReplyRules: Button? = root.findViewById(R.id.btnOpenAutoReplyRules)
    private val btnOpenSupplierRelay: Button? = root.findViewById(R.id.btnOpenSupplierRelay)

    private val waHitlContainer: LinearLayout? = root.findViewById(R.id.waHitlContainer)
    private val waBrandSegThumb: View? = root.findViewById(R.id.waBrandSegThumb)
    private val btnBrandYshop: Button? = root.findViewById(R.id.btnBrandYshop)
    private val btnBrandImporto: Button? = root.findViewById(R.id.btnBrandImporto)
    private var lastHitlCountSignature: Int = -1

    fun attach() {
        wireSilentInbox()
        wireAutoReplyHub()
        wireCampaigns()
        wireVoiceAnalyzer()
        applyPressFeedback()

        val act = host.activity as? MainActivity
        if (act != null) {
            runCatching { WaCommerceController.attach(act, root, JarvisDb.getInstance(act)) }
        }
        wireBrandSwitcherThumb()
        renderHitlCards()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun wireBrandSwitcherThumb() {
        // Non-destructive touch listener returning false so WaCommerceController's OnClickListeners remain intact.
        btnBrandYshop?.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                animateBrandThumb(isImporto = false)
            }
            false
        }
        btnBrandImporto?.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                animateBrandThumb(isImporto = true)
            }
            false
        }
    }

    private fun animateBrandThumb(isImporto: Boolean) {
        val thumb = waBrandSegThumb ?: return
        thumb.post {
            val thumbWidth = thumb.width
            if (thumbWidth <= 0) return@post
            val targetX = if (isImporto) -thumbWidth.toFloat() else 0f
            thumb.animate()
                .translationX(targetX)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun applyPressFeedback() {
        val ids = intArrayOf(
            R.id.btnShowInbox, R.id.btnSyncInbox, R.id.btnPendingReplies,
            R.id.btnDailyDigest, R.id.btnMarkHandled,
            R.id.btnOpenAutoReplyRules, R.id.btnOpenSupplierRelay,
            R.id.btnIndexGroups, R.id.btnManageGroups, R.id.btnStartCampaign,
            R.id.btnStopAutomation, R.id.btnResumeCampaign, R.id.btnCampaignReport,
            R.id.btnAnalyzeLatestVoice, R.id.btnGrantAllFiles, R.id.btnLinkTwinVoiceFolder
        )
        for (id in ids) {
            root.findViewById<View?>(id)?.let { JarvisMotion.applyJarvisPressFeedback(it) }
        }
    }

    private fun wireSilentInbox() {
        root.findViewById<Button?>(R.id.btnSyncInbox)?.setOnClickListener {
            host.showResultBanner("⏳ جاري مزامنة الإشعارات بصمت...")
            val ctx = host.activity.applicationContext
            JarvisExecutors.uiDb.execute {
                val added = JarvisNotificationService.syncActiveNotifications(ctx)
                val msg = if (added < 0) "فعّل خدمة الإشعارات (NLS) أولًا."
                else "تم سحب الإشعارات بصمت ✅ (جديدة: $added)"
                host.runUiSafe {
                    host.showResultBanner(msg)
                    host.refreshDashboard()
                }
            }
        }

        root.findViewById<Button?>(R.id.btnShowInbox)?.setOnClickListener {
            InteractiveInboxSheet.show(host.activity) { host.refreshDashboard() }
        }

        root.findViewById<Button?>(R.id.btnPendingReplies)?.setOnClickListener {
            host.selectTab(0)
            val res = CommandGrammar.handleLocalOnly(host.activity, "من ينتظر ردي")
                ?: CommandResponse("لا توجد بيانات.")
            host.showResponse(res)
        }

        root.findViewById<Button?>(R.id.btnDailyDigest)?.setOnClickListener {
            host.selectTab(0)
            val report = DailyDigest.buildReport(host.activity)
            host.showResponse(CommandResponse(report))
        }

        root.findViewById<Button?>(R.id.btnMarkHandled)?.setOnClickListener {
            val ctx = host.activity.applicationContext
            JarvisExecutors.uiDb.execute {
                val count = JarvisDb.getInstance(ctx).markAllInboxHandled()
                host.runUiSafe {
                    host.toast("تم تعليم $count رسالة كمُعالَجة داخل جارفيس")
                    host.refreshDashboard()
                }
            }
        }
    }

    private fun wireAutoReplyHub() {
        val appCtx = host.activity.applicationContext
        setAutoReplyMasterChecked(WaAutoReplyEngine.isMasterEnabled(appCtx), silent = true)
        refreshAutoReplyHubSummaries()

        if (onAutoReplyMasterChanged == null) {
            onAutoReplyMasterChanged = { isChecked ->
                WaAutoReplyEngine.setMasterEnabled(appCtx, isChecked)
                refreshAutoReplyHubSummaries()
                host.toast(if (isChecked) "تم تفعيل الرد التلقائي (1:1 فقط) ✅" else "تم إيقاف الرد التلقائي مؤقتاً")
            }
        }
        if (onOpenAutoReplyRules == null) {
            onOpenAutoReplyRules = {
                AutoReplyRulesSheet.show(host.activity) {
                    refreshAutoReplyHubSummaries()
                }
            }
        }
        if (onOpenSupplierRelay == null) {
            onOpenSupplierRelay = {
                SupplierRelaySheet.show(host.activity) {
                    refreshAutoReplyHubSummaries()
                }
            }
        }

        swAutoReplyMaster?.setOnCheckedChangeListener { _, isChecked ->
            if (suppressAutoReplySwitch) return@setOnCheckedChangeListener
            onAutoReplyMasterChanged?.invoke(isChecked)
        }

        btnOpenAutoReplyRules?.setOnClickListener {
            onOpenAutoReplyRules?.invoke()
        }

        btnOpenSupplierRelay?.setOnClickListener {
            onOpenSupplierRelay?.invoke()
        }
    }

    fun refreshAutoReplyHubSummaries() {
        val appCtx = host.activity.applicationContext
        JarvisExecutors.uiDb.execute {
            val arSummary = WaAutoReplyEngine.buildHubSummary(appCtx)
            val srSummary = SupplierStockRelayEngine.buildHubSummary(appCtx)
            val master = WaAutoReplyEngine.isMasterEnabled(appCtx)
            host.runUiSafe {
                setAutoReplyMasterChecked(master, silent = true)
                updateAutoReplyHubSummary(arSummary, srSummary)
            }
        }
    }

    fun setAutoReplyMasterChecked(checked: Boolean, silent: Boolean = true) {
        suppressAutoReplySwitch = silent
        swAutoReplyMaster?.isChecked = checked
        suppressAutoReplySwitch = false
    }

    fun updateAutoReplyHubSummary(
        autoReplyText: String? = null,
        supplierRelayText: String? = null
    ) {
        if (autoReplyText != null) tvAutoReplySummary?.text = autoReplyText
        if (supplierRelayText != null) tvSupplierRelaySummary?.text = supplierRelayText
    }

    private fun wireCampaigns() {
        // Collapsed advanced drawer toggle
        val advHeader = root.findViewById<View?>(R.id.waAdvancedDrawerHeader)
        val advContent = root.findViewById<View?>(R.id.waAdvancedDrawerContent)
        val advToggle = root.findViewById<TextView?>(R.id.tvWaAdvancedToggle)
        advHeader?.setOnClickListener {
            if (advContent != null) {
                val show = advContent.visibility != View.VISIBLE
                advContent.visibility = if (show) View.VISIBLE else View.GONE
                advToggle?.text = if (show) "إخفاء ▴" else "عرض ▾"
            }
        }

        root.findViewById<Button?>(R.id.btnIndexGroups)?.setOnClickListener {
            val profile = selectedWaProfile()
            val msg = ActionEngine.startGroupIndexing(host.activity, profile)
            host.toast(msg)
            host.showResultBanner(msg)
            host.refreshDashboard()
        }

        root.findViewById<Button?>(R.id.btnManageGroups)?.setOnClickListener {
            showManageGroupsDialog(selectedWaProfile())
        }

        root.findViewById<Button?>(R.id.btnStartCampaign)?.setOnClickListener {
            if (!JarvisState.a11yLiveConnected) {
                host.toast("فعّل إذن الحماية (Accessibility) أولاً")
                return@setOnClickListener
            }
            val profile = selectedWaProfile()
            val ctx = host.activity.applicationContext
            JarvisExecutors.uiDb.execute {
                val enabledCount = JarvisDb.getInstance(ctx).countWaGroups(profile, onlyEnabled = true)
                host.runUiSafe {
                    if (enabledCount == 0) {
                        host.toast("لا توجد قروبات مفعّلة لـ $profile — اسحب القروبات أولاً")
                        return@runUiSafe
                    }
                    host.launchers.campaignMediaPicker.launch(arrayOf("image/*", "video/*"))
                }
            }
        }

        root.findViewById<Button?>(R.id.btnResumeCampaign)?.setOnClickListener {
            val ctx = host.activity.applicationContext
            val teach = cbTeachFirstChunk?.isChecked == true
            JarvisExecutors.uiDb.execute {
                val db = JarvisDb.getInstance(ctx)
                val active = db.getLatestActiveCampaign()
                val nextPending = if (active != null) db.getNextPendingChunk(active.id) else null
                val latest = active ?: db.getLatestCampaignAnyStatus()
                val failedCount = if (latest != null) db.countFailedChunks(latest.id) else 0
                host.runUiSafe {
                    if (active != null && nextPending != null) {
                        val msg = ActionEngine.startOrResumeStatusCampaign(host.activity, active.id, teachFirstChunk = teach)
                        host.showResultBanner(msg)
                        host.refreshDashboard()
                        return@runUiSafe
                    }
                    if (latest != null && failedCount > 0) {
                        AlertDialog.Builder(host.activity)
                            .setTitle("إعادة محاولة الحالات الفاشلة")
                            .setMessage("توجد $failedCount حالة فاشلة فقط في الحملة #${latest.id}. هل تريد إعادة محاولتها الآن؟")
                            .setPositiveButton("إعادة المحاولة الآن") { _, _ ->
                                JarvisExecutors.uiDb.execute {
                                    db.resetFailedChunksToPending(latest.id)
                                    host.runUiSafe {
                                        val msg = ActionEngine.startOrResumeStatusCampaign(host.activity, latest.id, teachFirstChunk = teach)
                                        host.showResultBanner(msg)
                                        host.refreshDashboard()
                                    }
                                }
                            }
                            .setNegativeButton("إلغاء", null)
                            .show()
                        return@runUiSafe
                    }
                    host.toast("لا توجد حملة متوقفة أو حالات فاشلة لإعادة المحاولة.")
                }
            }
        }

        root.findViewById<Button?>(R.id.btnCampaignReport)?.setOnClickListener {
            val ctx = host.activity.applicationContext
            JarvisExecutors.uiDb.execute {
                val report = JarvisDb.getInstance(ctx).getLatestCampaignReport()
                host.runUiSafe {
                    AlertDialog.Builder(host.activity)
                        .setTitle("تقرير حملة الحالات")
                        .setMessage(report)
                        .setPositiveButton("حسناً", null)
                        .show()
                }
            }
        }

        btnStopAutomation?.setOnClickListener {
            ActionEngine.stopAll("تم إيقاف الأتمتة يدوياً من داخل التطبيق.")
            host.toast(ActionEngine.lastStatusMessage)
            host.refreshDashboard()
        }
    }

    private fun wireVoiceAnalyzer() {
        root.findViewById<Button?>(R.id.btnAnalyzeLatestVoice)?.setOnClickListener {
            host.selectTab(0)
            host.runCommandText("اخر تسجيل صوتي")
        }

        root.findViewById<Button?>(R.id.btnGrantAllFiles)?.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val i = Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${host.activity.packageName}")
                    )
                    host.activity.startActivity(i)
                } catch (_: Throwable) {
                    host.activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                host.toast("إذن جميع الملفات مطلوب فقط على Android 11+.")
            }
        }

        root.findViewById<Button?>(R.id.btnLinkTwinVoiceFolder)?.setOnClickListener {
            try {
                host.launchers.twinFolderPicker.launch(null)
            } catch (t: Throwable) {
                host.toast("تعذّر فتح مختار المجلدات: ${t.message}")
            }
        }
    }

    fun selectedWaProfile(): String =
        if (rgWaAccount?.checkedRadioButtonId == R.id.rbAccountTwin) "TWIN" else "PRIMARY"

    fun confirmAndLaunchCampaign(uri: Uri) {
        val profile = selectedWaProfile()
        val ctx = host.activity.applicationContext
        JarvisExecutors.uiDb.execute {
            val db = JarvisDb.getInstance(ctx)
            val groups = db.getWaGroups(profile, onlyEnabled = true).map { it.groupName }
            host.runUiSafe {
                if (groups.isEmpty()) {
                    host.toast("اسحب قروبات الحساب أولاً قبل بدء الحملة")
                    return@runUiSafe
                }
                val chunks = (groups.size + 4) / 5
                val estMinutes = ((chunks * 22) + ((chunks / 15) * 90)) / 60
                AlertDialog.Builder(host.activity)
                    .setTitle("تأكيد بدء حملة الحالات ($profile)")
                    .setMessage(
                        "• القروبات المفعّلة: ${groups.size}\n" +
                            "• عدد الحالات المتوقع: $chunks حالة (5 قروبات/حالة)\n" +
                            "• الوقت التقريبي مع الاستراحات: ~${estMinutes.coerceAtLeast(1)} دقيقة\n\n" +
                            "يمكنك الإيقاف في أي لحظة بضغط زر الإيقاف أو خفض الصوت مرتين، والاستئناف لاحقاً من نفس النقطة."
                    )
                    .setPositiveButton("بدء الحملة الآن") { _, _ ->
                        val mime = host.activity.contentResolver.getType(uri) ?: "image/*"
                        val caption = etCampaignCaption?.text?.toString()?.trim().orEmpty()
                        val teach = cbTeachFirstChunk?.isChecked == true
                        JarvisExecutors.uiDb.execute {
                            val campaignId = db.createStatusCampaign(
                                accountProfile = profile,
                                mediaUri = uri.toString(),
                                mediaMime = mime,
                                caption = caption,
                                groups = groups,
                                chunkSize = 5,
                                delayMinSec = 10,
                                delayMaxSec = 20,
                                waveSize = 15
                            )
                            host.runUiSafe {
                                val msg = ActionEngine.startOrResumeStatusCampaign(host.activity, campaignId, teachFirstChunk = teach)
                                host.toast(msg)
                                host.refreshDashboard()
                            }
                        }
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        }
    }

    fun showManageGroupsDialog(profile: String) {
        val ctx = host.activity.applicationContext
        JarvisExecutors.uiDb.execute {
            val db = JarvisDb.getInstance(ctx)
            val allGroups = db.getWaGroups(profile, onlyEnabled = false)
            host.runUiSafe {
                if (allGroups.isEmpty()) {
                    host.toast("لا توجد قروبات محفوظة لـ $profile بعد")
                    return@runUiSafe
                }
                showManageGroupsDialogInternal(profile, db, allGroups)
            }
        }
    }

    private fun showManageGroupsDialogInternal(
        profile: String,
        db: JarvisDb,
        allGroups: List<WaGroupItem>
    ) {
        val activity = host.activity
        val enabledMap = HashMap<Long, Boolean>(allGroups.size)
        for (g in allGroups) enabledMap[g.id] = g.enabled

        val dp = activity.resources.displayMetrics.density
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        val searchBox = EditText(activity).apply { hint = "ابحث باسم القروب..." }
        val cbOnlyDisabled = CheckBox(activity).apply {
            text = "عرض المستبعدة فقط"
            isChecked = false
        }

        val toolsRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCleanPeople = Button(activity).apply {
            text = "تنظيف الأفراد"
            textSize = 11f
            isAllCaps = false
        }
        val btnAiSort = Button(activity).apply {
            text = "فرز ذكي AI"
            textSize = 11f
            isAllCaps = false
        }
        val btnWhitelist = Button(activity).apply {
            text = "قائمة بيضاء"
            textSize = 11f
            isAllCaps = false
        }
        val lpBtn = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        toolsRow.addView(btnCleanPeople, lpBtn)
        toolsRow.addView(btnAiSort, lpBtn)
        toolsRow.addView(btnWhitelist, lpBtn)

        val scroll = ScrollView(activity)
        val listLayout = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listLayout)

        fun renderList() {
            listLayout.removeAllViews()
            val q = PhoneContactsHelper.normalizeForCmd(searchBox.text.toString())
            val onlyDis = cbOnlyDisabled.isChecked
            val filtered = allGroups.filter { g ->
                val isEn = enabledMap[g.id] == true
                (!onlyDis || !isEn) && (q.isEmpty() || PhoneContactsHelper.normalizeForCmd(g.groupName).contains(q))
            }
            for (g in filtered.take(120)) {
                val cb = CheckBox(activity).apply {
                    text = g.groupName
                    isChecked = enabledMap[g.id] == true
                    setOnCheckedChangeListener { _, isChecked ->
                        enabledMap[g.id] = isChecked
                        JarvisExecutors.uiDb.execute { db.setWaGroupEnabled(g.id, isChecked) }
                    }
                }
                listLayout.addView(cb)
            }
            if (filtered.size > 120) {
                val note = TextView(activity).apply {
                    text = "... و${filtered.size - 120} قروب آخر (استخدم البحث أعلاه للوصول السريع)"
                    textSize = 11f
                }
                listLayout.addView(note)
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderList() }
            override fun afterTextChanged(s: Editable?) {}
        })
        cbOnlyDisabled.setOnCheckedChangeListener { _, _ -> renderList() }

        btnCleanPeople.setOnClickListener {
            btnCleanPeople.isEnabled = false
            JarvisExecutors.uiDb.execute {
                val (cnt, _) = GroupExclusionEngine.cleanIndividualsAndRules(activity.applicationContext, profile)
                val refreshed = db.getWaGroups(profile, onlyEnabled = false)
                host.runUiSafe {
                    btnCleanPeople.isEnabled = true
                    for (g in refreshed) enabledMap[g.id] = g.enabled
                    renderList()
                    host.refreshDashboard()
                    host.toast(if (cnt > 0) "تم استبعاد $cnt اسماً فردياً/مطابقاً للقواعد ✅" else "لا توجد أسماء أفراد مطابقة للاستبعاد.")
                }
            }
        }

        btnWhitelist.setOnClickListener {
            val input = EditText(activity).apply {
                setText("سوق، بيع، شراء، تسويق، حراج، عروض، متجر، اعلانات، تجار")
            }
            AlertDialog.Builder(activity)
                .setTitle("تفعيل القائمة البيضاء ($profile)")
                .setMessage("سيتم إلغاء الكل وتفعيل القروبات التي تحتوي إحدى هذه الكلمات فقط:")
                .setView(input)
                .setPositiveButton("تطبيق") { _, _ ->
                    val keywords = input.text.toString()
                    JarvisExecutors.uiDb.execute {
                        val en = GroupExclusionEngine.applyWhitelistMode(activity.applicationContext, profile, keywords)
                        val refreshed = db.getWaGroups(profile, onlyEnabled = false)
                        host.runUiSafe {
                            for (g in refreshed) enabledMap[g.id] = g.enabled
                            renderList()
                            host.refreshDashboard()
                            host.toast("تم تفعيل $en قروب تجاري فقط ✅")
                        }
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }

        btnAiSort.setOnClickListener {
            host.toast("جاري فرز أسماء $profile عبر Gemini...")
            JarvisExecutors.cloudNet.execute {
                val (proposed, status) = GroupExclusionEngine.proposeExclusionsWithGemini(activity.applicationContext, profile)
                host.runUiSafe {
                    if (proposed.isEmpty()) {
                        host.toast(status)
                        return@runUiSafe
                    }
                    val preview = proposed.take(25).joinToString("\n") { "• ${it.groupName}" } +
                        if (proposed.size > 25) "\n... و${proposed.size - 25} اسماً آخر" else ""
                    AlertDialog.Builder(activity)
                        .setTitle("مقترح الفرز الذكي (${proposed.size} اسم)")
                        .setMessage("يقترح Gemini استبعاد الأسماء التالية (أفراد/شخصي/غير تجاري):\n\n$preview")
                        .setPositiveButton("استبعادها الآن") { _, _ ->
                            val ids = proposed.map { it.id }
                            JarvisExecutors.uiDb.execute {
                                db.setWaGroupsEnabledByIds(ids, false)
                                host.runUiSafe {
                                    for (id in ids) enabledMap[id] = false
                                    renderList()
                                    host.refreshDashboard()
                                    host.toast("تم استبعاد ${ids.size} اسماً ✅")
                                }
                            }
                        }
                        .setNegativeButton("إلغاء", null)
                        .show()
                }
            }
        }

        renderList()
        container.addView(searchBox)
        container.addView(cbOnlyDisabled)
        container.addView(toolsRow)
        val listHeightPx = (340 * dp).toInt()
        container.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, listHeightPx))

        AlertDialog.Builder(activity)
            .setTitle("قروبات $profile (${allGroups.size})")
            .setView(container)
            .setPositiveButton("تم") { _, _ -> host.refreshDashboard() }
            .setNeutralButton("تحديد الكل") { _, _ ->
                JarvisExecutors.uiDb.execute {
                    db.setAllWaGroupsEnabled(profile, true)
                    host.runUiSafe {
                        host.refreshDashboard()
                        host.toast("تم تفعيل جميع قروبات $profile")
                    }
                }
            }
            .setNegativeButton("مسح القائمة") { _, _ ->
                AlertDialog.Builder(activity)
                    .setTitle("تصفير قائمة $profile")
                    .setMessage("هل تريد مسح جميع القروبات المسحوبة لحساب $profile لإعادة سحبها نظيفة؟")
                    .setPositiveButton("نعم، امسحها") { _, _ ->
                        JarvisExecutors.uiDb.execute {
                            val removed = db.clearWaGroups(profile)
                            host.runUiSafe {
                                host.refreshDashboard()
                                host.toast("تم مسح $removed سجل من $profile ✅")
                            }
                        }
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
            .show()
    }

    fun updateStats(
        unhandledCnt: Int,
        memCnt: Int,
        allFilesOk: String,
        twinLinked: String,
        primaryCnt: Int,
        twinCnt: Int,
        campLine: String,
        doneChunks: Int,
        totalChunks: Int
    ) {
        tvVoiceAccessStatus?.text = "إذن الملفات (الأساسي): $allFilesOk • مجلد المنسوخ: $twinLinked"
        tvInboxSummary?.text = "غير متعامل معها: $unhandledCnt رسالة • الذاكرة: $memCnt سجل"

        val owner = AutomationSupervisor.currentOwner()
        val stopped = EmergencyLatch.isStopped()
        val modeAr = when {
            stopped -> "الإيقاف الطارئ مفعّل"
            ActionEngine.currentMode == ActionEngine.Mode.IDLE && owner != null -> "مشغول ($owner)"
            else -> when (ActionEngine.currentMode) {
            ActionEngine.Mode.IDLE -> "جاهز"
            ActionEngine.Mode.INDEX_GROUPS -> "فهرسة القروبات"
            ActionEngine.Mode.STATUS_CAMPAIGN -> "حملة حالات"
            ActionEngine.Mode.DIRECT_WA_SEND -> "إرسال واتساب مباشر"
            ActionEngine.Mode.SCAN_SUPPLIER_LABEL -> "فحص تصنيف الموردين"
        }
        }
        tvCampaignStatus?.text = "القروبات المفعّلة — الأساسي: $primaryCnt • المنسوخ: $twinCnt\n$campLine • المحرك: $modeAr\nآخر حالة: ${ActionEngine.lastStatusMessage}"

        val pct = if (totalChunks > 0) ((doneChunks * 100) / totalChunks).coerceIn(0, 100) else 0
        campaignProgressBar?.progress = pct
        btnStopAutomation?.visibility = if (ActionEngine.currentMode != ActionEngine.Mode.IDLE || owner != null) View.VISIBLE else View.GONE

        if (unhandledCnt != lastHitlCountSignature) {
            lastHitlCountSignature = unhandledCnt
            renderHitlCards()
        }
    }

    fun renderHitlCards() {
        val container = waHitlContainer ?: return
        val ctx = host.activity.applicationContext
        JarvisExecutors.uiDb.execute {
            val items = runCatching {
                JarvisDb.getInstance(ctx).getUnhandledInbox(null, limit = 3)
            }.getOrDefault(emptyList())
            host.runUiSafe {
                container.removeAllViews()
                if (items.isEmpty()) {
                    container.addView(buildHitlEmptyState())
                } else {
                    for ((idx, msg) in items.withIndex()) {
                        container.addView(buildHitlCard(msg, isLast = idx == items.lastIndex))
                    }
                }
            }
        }
    }

    private fun buildHitlEmptyState(): View {
        val act = host.activity
        val dp = act.resources.displayMetrics.density
        fun d(v: Int): Int = (v * dp).toInt()
        return LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(act, R.drawable.bg_hitl_card)
            setPadding(d(16), d(24), d(16), d(24))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(TextView(act).apply {
                text = "كل الردود معتمدة"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_primary))
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                letterSpacing = 0f
            })
            addView(TextView(act).apply {
                text = "لا توجد رسائل واتساب بانتظار موافقتك حالياً."
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_secondary))
                gravity = Gravity.CENTER
                letterSpacing = 0f
                setPadding(0, d(4), 0, 0)
            })
        }
    }

    private fun buildHitlCard(msg: InboxMessage, isLast: Boolean): View {
        val act = host.activity
        val dp = act.resources.displayMetrics.density
        fun d(v: Int): Int = (v * dp).toInt()
        val draftReply = buildHitlDraft(msg.text, msg.senderRaw)

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = ContextCompat.getDrawable(act, R.drawable.bg_hitl_card)
            setPadding(d(14), d(14), d(14), d(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = if (isLast) 0 else d(10)
            }
        }

        // Header: 36dp avatar circle + sender name + "واتساب" pill
        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val initial = msg.senderRaw.trim().firstOrNull()?.toString()?.uppercase() ?: "؟"
        val avatar = TextView(act).apply {
            text = initial
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_primary))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(act, R.color.jarvis_surface_3))
                setStroke(d(1), ContextCompat.getColor(act, R.color.jarvis_border_rim))
            }
            layoutParams = LinearLayout.LayoutParams(d(36), d(36))
        }
        val senderTv = TextView(act).apply {
            text = msg.senderRaw
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_primary))
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = d(10)
                marginEnd = d(8)
            }
        }
        val badgeTv = TextView(act).apply {
            text = "واتساب"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_accent_success))
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0f
            background = ContextCompat.getDrawable(act, R.drawable.bg_pill_status)
            setPadding(d(10), d(3), d(10), d(3))
        }
        header.addView(avatar)
        header.addView(senderTv)
        header.addView(badgeTv)
        card.addView(header)

        // Incoming message quote with 2dp start border (#33FFFFFF)
        val quoteRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = d(10)
            }
        }
        val startBorder = View(act).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(d(2), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = d(10)
            }
        }
        val quoteTv = TextView(act).apply {
            text = msg.text.trim()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_secondary))
            setLineSpacing(0f, 1.35f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            letterSpacing = 0f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        quoteRow.addView(startBorder)
        quoteRow.addView(quoteTv)
        card.addView(quoteRow)

        // AI Draft Reply Box (@drawable/bg_hitl_reply)
        val draftBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(act, R.drawable.bg_hitl_reply)
            setPadding(d(12), d(10), d(12), d(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = d(10)
            }
            addView(TextView(act).apply {
                text = "مسودة الرد المقترحة"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_muted))
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0f
            })
            addView(TextView(act).apply {
                text = draftReply
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_primary))
                setLineSpacing(0f, 1.35f)
                letterSpacing = 0f
                setPadding(0, d(4), 0, 0)
            })
        }
        card.addView(draftBox)

        // Dual 48dp pill buttons: اعتماد وإرسال (white pill) + تجاهل (dark pill)
        val btnRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = d(12)
            }
        }
        val btnApprove = TextView(act).apply {
            text = "اعتماد وإرسال"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_cta_ink))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0f
            minimumHeight = d(48)
            background = ContextCompat.getDrawable(act, R.drawable.bg_white_cta_pill)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, d(48), 1f).apply {
                marginEnd = d(6)
            }
            JarvisMotion.applyJarvisPressFeedback(this)
            setOnClickListener {
                isEnabled = false
                val res = JarvisNotificationService.replySilently(
                    context = host.activity,
                    targetQuery = msg.senderRaw,
                    messageText = draftReply,
                    preferredUserHandle = msg.userHandle,
                    preferredPackageName = msg.packageName
                )
                if (res.ok) {
                    val ctx = host.activity.applicationContext
                    JarvisExecutors.uiDb.execute {
                        JarvisDb.getInstance(ctx).markInboxHandledById(msg.id)
                        host.runUiSafe {
                            host.toast("تم اعتماد وإرسال الرد إلى ${msg.senderRaw}")
                            lastHitlCountSignature = -1
                            renderHitlCards()
                            host.refreshDashboard()
                        }
                    }
                } else {
                    isEnabled = true
                    host.toast(res.detail)
                }
            }
        }
        val btnDismiss = TextView(act).apply {
            text = "تجاهل"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(act, R.color.jarvis_ink_secondary))
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = 0f
            minimumHeight = d(48)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = d(999).toFloat()
                setColor(ContextCompat.getColor(act, R.color.jarvis_surface_3))
                setStroke(d(1), ContextCompat.getColor(act, R.color.jarvis_border_hairline))
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, d(48), 1f).apply {
                marginStart = d(6)
            }
            JarvisMotion.applyJarvisPressFeedback(this)
            setOnClickListener {
                isEnabled = false
                val ctx = host.activity.applicationContext
                JarvisExecutors.uiDb.execute {
                    JarvisDb.getInstance(ctx).markInboxHandledById(msg.id)
                    host.runUiSafe {
                        host.toast("تم تجاهل الرسالة داخل جارفيس")
                        lastHitlCountSignature = -1
                        renderHitlCards()
                        host.refreshDashboard()
                    }
                }
            }
        }
        btnRow.addView(btnApprove)
        btnRow.addView(btnDismiss)
        card.addView(btnRow)
        return card
    }

    private fun buildHitlDraft(incomingText: String, senderName: String): String {
        val intent = runCatching { WaCommerceController.scoreBuyingIntent(incomingText) }.getOrNull()
        val greet = if (senderName.isNotBlank()) "أهلاً ${senderName.trim().split(" ").first()}، " else "أهلاً بك، "
        return when (intent) {
            "B2B_IMPORTO" -> "${greet}بخصوص استفسار الشحن والاستيراد من الصين عبر IMPORTO، ممكن تزودنا بنوع البضاعة والكمية لنرسل لك أفضل تسعيرة؟"
            "ORDER_SHIPPING" -> "${greet}توصيلنا متوفر، ارسل لنا تفاصيل الطلب والعنوان وبنأكده لك فوراً."
            "AVAILABILITY" -> "${greet}خلنا نتأكد لك من التوفر والحجم المطلوب ونرد عليك حالاً."
            "PRICE_ASK" -> "${greet}ممكن تحدد اسم المنتج أو الحجم لنعطيك السعر النهائي مباشرة؟"
            else -> "${greet}وصلتني رسالتك، ثواني وأرد عليك بالتفاصيل."
        }
    }
}
