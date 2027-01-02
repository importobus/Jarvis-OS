package com.jarvis.os

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.text.NumberFormat
import java.util.Locale

/**
 * Tools Tab Controller (v2.9.0 Track 5 — Reference 2 Segmented Toggle, Split Stat Cards & Glow CTA).
 * Native 2-column Bento Action Grid + 3 collapsed accordions (Photos, Skills, VIP/SIM/Aliases).
 * All SQLite operations run off the main thread on JarvisExecutors.uiDb.
 */
class ToolsTabController(
    private val host: MainUiHost,
    private val tabTools: View
) {
    private val act = host.activity

    private lateinit var tvToolsStatusPill: TextView
    private lateinit var toolsSegBar: FrameLayout
    private lateinit var toolsSegThumb: View
    private lateinit var btnToolsSegYshop: Button
    private lateinit var btnToolsSegImporto: Button
    private lateinit var tvStatLeftLabel: TextView
    private lateinit var tvStatLeftValue: TextView
    private lateinit var tvStatLeftItem1: TextView
    private lateinit var tvStatLeftItem2: TextView
    private lateinit var tvStatLeftItem3: TextView
    private lateinit var tvStatRightLabel: TextView
    private lateinit var tvStatRightValue: TextView
    private lateinit var tvStatRightItem1: TextView
    private lateinit var tvStatRightItem2: TextView
    private lateinit var tvStatRightItem3: TextView
    private lateinit var btnToolsGlowCta: Button

    private lateinit var tvPhotoStatus: TextView
    private lateinit var badgeToolVault: TextView
    private lateinit var badgeToolDeals: TextView
    private lateinit var badgeToolTasks: TextView
    private lateinit var etCustomSkill: EditText
    private lateinit var etVipName: EditText
    private lateinit var etVipPhone: EditText
    private lateinit var etContactDisplay: EditText
    private lateinit var etContactAlias: EditText
    private lateinit var etContactPhone: EditText

    private var selectedSegIndex = 0 // 0 = Y-SHOP, 1 = IMPORTO
    private var segThumbWidth = 0
    private var cachedSnapshot = ToolsStatSnapshot()

    private data class ToolsStatSnapshot(
        val yshopOpen: Int = 0,
        val yshopFollowUp: Int = 0,
        val yshopStale: Int = 0,
        val yshopAmountYer: Long = 0L,
        val importoOpen: Int = 0,
        val importoFollowUp: Int = 0,
        val importoStale: Int = 0,
        val importoAmountYer: Long = 0L,
        val vaultCount: Int = 0,
        val tasksCount: Int = 0,
        val vipCount: Int = 0
    )

    fun bind() {
        tvToolsStatusPill = tabTools.findViewById(R.id.tvToolsStatusPill)
        toolsSegBar = tabTools.findViewById(R.id.toolsSegBar)
        toolsSegThumb = tabTools.findViewById(R.id.toolsSegThumb)
        btnToolsSegYshop = tabTools.findViewById(R.id.btnToolsSegYshop)
        btnToolsSegImporto = tabTools.findViewById(R.id.btnToolsSegImporto)
        tvStatLeftLabel = tabTools.findViewById(R.id.tvStatLeftLabel)
        tvStatLeftValue = tabTools.findViewById(R.id.tvStatLeftValue)
        tvStatLeftItem1 = tabTools.findViewById(R.id.tvStatLeftItem1)
        tvStatLeftItem2 = tabTools.findViewById(R.id.tvStatLeftItem2)
        tvStatLeftItem3 = tabTools.findViewById(R.id.tvStatLeftItem3)
        tvStatRightLabel = tabTools.findViewById(R.id.tvStatRightLabel)
        tvStatRightValue = tabTools.findViewById(R.id.tvStatRightValue)
        tvStatRightItem1 = tabTools.findViewById(R.id.tvStatRightItem1)
        tvStatRightItem2 = tabTools.findViewById(R.id.tvStatRightItem2)
        tvStatRightItem3 = tabTools.findViewById(R.id.tvStatRightItem3)
        btnToolsGlowCta = tabTools.findViewById(R.id.btnToolsGlowCta)

        tvPhotoStatus = tabTools.findViewById(R.id.tvPhotoStatus)
        badgeToolVault = tabTools.findViewById(R.id.badgeToolVault)
        badgeToolDeals = tabTools.findViewById(R.id.badgeToolDeals)
        badgeToolTasks = tabTools.findViewById(R.id.badgeToolTasks)
        etCustomSkill = tabTools.findViewById(R.id.etCustomSkill)
        etVipName = tabTools.findViewById(R.id.etVipName)
        etVipPhone = tabTools.findViewById(R.id.etVipPhone)
        etContactDisplay = tabTools.findViewById(R.id.etContactDisplay)
        etContactAlias = tabTools.findViewById(R.id.etContactAlias)
        etContactPhone = tabTools.findViewById(R.id.etContactPhone)

        // Reference 2: 2-Way Segmented Pill Toggle (RTL sliding thumb)
        initSegmentedToggle()
        renderSelectedBrandStats(cachedSnapshot)

        btnToolsGlowCta.setOnClickListener {
            if (selectedSegIndex == 0) {
                SupplierRelaySheet.show(act) { refreshBadges() }
            } else {
                ShadowDealLedgerSheet.show(act, initialBrand = DealBrand.IMPORTO)
            }
        }
        JarvisMotion.applyJarvisPressFeedback(btnToolsGlowCta)

        // Native 2-column Bento Action Grid clicks
        bindBentoCard(R.id.cardToolVault) { EntityVaultHubSheet.show(act) }
        bindBentoCard(R.id.cardToolDeals) { ShadowDealLedgerSheet.show(act) }
        bindBentoCard(R.id.cardToolTasks) { UnifiedTaskCenterSheet.show(act) { host.refreshDashboard() } }
        bindBentoCard(R.id.cardToolSearch) { UnifiedLocalSearchSheet.show(act) }
        bindBentoCard(R.id.cardToolQuickCapture) {
            QuickCaptureSheet.show(
                activity = act,
                sharedText = null,
                sharedUris = emptyList(),
                mimeType = "text/plain",
                onAnalyzeAudioOneShot = null
            )
        }
        bindBentoCard(R.id.cardToolOfflineLlm) { OfflineEmergencyLlmEngine.showSettingsSheet(act) }
        bindBentoCard(R.id.cardToolPageMaps) {
            ObsidianBottomSheet.show(
                activity = act,
                title = "خرائط الصفحات",
                subtitle = "معايرة أو تصفير خرائط التطبيقات"
            ) { sheet ->
                sheet.contentContainer.addView(
                    ObsidianSheetFactory.primaryButton(act, "تحديد الصفحة الحالية") {
                        sheet.dialog.dismiss()
                        val fgPkg = ActionEngine.getForegroundContext(act).packageName
                        AppPageCalibratorSheet.show(act, fgPkg)
                    }
                )
                sheet.contentContainer.addView(View(act).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(1, ObsidianSheetFactory.dp(act, 8))
                })
                sheet.contentContainer.addView(
                    ObsidianSheetFactory.secondaryButton(
                        act,
                        "تصفير خرائط جميع التطبيقات",
                        textColorHex = ObsidianSheetFactory.ACCENT_DANGER,
                        fillHex = ObsidianSheetFactory.TINT_DANGER
                    ) {
                        sheet.dialog.dismiss()
                        val msg = AppPageMapEngine.resetAllApps(act)
                        host.showResultBanner(msg)
                    }
                )
            }
        }

        // 3 Collapsed Accordions
        bindAccordion(R.id.accPhotosHeader, R.id.accPhotosContent, R.id.tvAccPhotosToggle)
        bindAccordion(R.id.accSkillsHeader, R.id.accSkillsContent, R.id.tvAccSkillsToggle)
        bindAccordion(R.id.accVipHeader, R.id.accVipContent, R.id.tvAccVipToggle)

        // Photo Cleaner
        tabTools.findViewById<Button>(R.id.btnScanPhotos).setOnClickListener {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            if (ContextCompat.checkSelfPermission(act, perm) != PackageManager.PERMISSION_GRANTED) {
                host.launchers.mediaPerm.launch(perm)
            } else {
                runPhotoScan()
            }
        }
        tabTools.findViewById<Button>(R.id.btnTrashDuplicates).setOnClickListener {
            PhotoReviewDialog.show(act, "الصور المكررة", SmartPhotoCleaner.lastScan?.duplicateItems.orEmpty()) { chosen ->
                requestTrashForCategory(chosen, "الصور المكررة")
            }
        }
        tabTools.findViewById<Button>(R.id.btnTrashScreenshots).setOnClickListener {
            PhotoReviewDialog.show(act, "لقطات الشاشة", SmartPhotoCleaner.lastScan?.screenshotItems.orEmpty()) { chosen ->
                requestTrashForCategory(chosen, "لقطات الشاشة")
            }
        }
        tabTools.findViewById<Button>(R.id.btnTrashBlurry).setOnClickListener {
            PhotoReviewDialog.show(act, "الصور المهزوزة", SmartPhotoCleaner.lastScan?.blurryItems.orEmpty()) { chosen ->
                requestTrashForCategory(chosen, "الصور المهزوزة")
            }
        }

        // Skills & Learning Log Export
        tabTools.findViewById<Button>(R.id.btnCreateSkill).setOnClickListener {
            val spec = etCustomSkill.text.toString().trim()
            JarvisExecutors.uiDb.execute {
                val msg = SkillGenerator.createCustomSkill(act.applicationContext, spec)
                host.runUiSafe {
                    if (msg.contains("✅")) etCustomSkill.setText("")
                    host.showResultBanner(msg)
                }
            }
        }
        tabTools.findViewById<Button>(R.id.btnSkillsFromHabits).setOnClickListener {
            JarvisExecutors.uiDb.execute {
                val msg = SkillGenerator.generateSkillsFromHabits(act.applicationContext)
                host.runUiSafe { host.showResultBanner(msg) }
            }
        }
        tabTools.findViewById<Button>(R.id.btnExportNeedle).setOnClickListener {
            JarvisExecutors.uiDb.execute {
                try {
                    val (file, rows) = NeedleDatasetExporter.exportJsonl(act.applicationContext)
                    val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    host.runUiSafe {
                        host.toast("تم تجهيز سجل التعلّم ($rows سجل مؤكد)")
                        act.startActivity(Intent.createChooser(share, "تصدير سجل التعلّم (.jsonl)"))
                    }
                } catch (t: Throwable) {
                    host.runUiSafe { host.toast("فشل التصدير: ${t.message}") }
                }
            }
        }

        // VIP, Dual-SIM & Aliases
        tabTools.findViewById<Button>(R.id.btnAddVip).setOnClickListener {
            val name = etVipName.text.toString().trim()
            val phone = etVipPhone.text.toString().trim()
            if (name.isEmpty()) {
                host.toast("اكتب اسم جهة VIP أولاً")
                return@setOnClickListener
            }
            JarvisExecutors.uiDb.execute {
                val db = JarvisDb.getInstance(act.applicationContext)
                db.addVipContact(name, phone)
                if (phone.isNotEmpty()) db.upsertContactAndAlias(name, name, phone)
                host.runUiSafe {
                    etVipName.setText("")
                    etVipPhone.setText("")
                    host.showResultBanner("تمت إضافة «$name» إلى قائمة VIP ✅")
                }
            }
        }
        tabTools.findViewById<Button>(R.id.btnListVip).setOnClickListener {
            JarvisExecutors.uiDb.execute {
                val vips = JarvisDb.getInstance(act.applicationContext).getAllVipContacts()
                val txt = if (vips.isEmpty()) "قائمة VIP فارغة."
                else vips.joinToString("\n") { "• ${it.displayNameRaw}${if (it.phone.isNotEmpty()) " (${it.phone})" else ""}" }
                host.runUiSafe {
                    AlertDialog.Builder(act).setTitle("قائمة VIP (${vips.size})").setMessage(txt).setPositiveButton("تم", null).show()
                }
            }
        }
        tabTools.findViewById<Button>(R.id.btnCallPerms).setOnClickListener {
            val perms = mutableListOf(
                Manifest.permission.CALL_PHONE,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CONTACTS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                perms.add(Manifest.permission.READ_PHONE_NUMBERS)
            }
            host.launchers.callPerms.launch(perms.toTypedArray())
        }
        tabTools.findViewById<Button>(R.id.btnExportProfile).setOnClickListener {
            JarvisExecutors.uiDb.execute {
                try {
                    val file = PlaybookEngine.exportProfileJson(act.applicationContext)
                    val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    host.runUiSafe {
                        act.startActivity(Intent.createChooser(share, "تصدير الإعدادات (.json)"))
                    }
                } catch (t: Throwable) {
                    host.runUiSafe { host.toast("فشل تصدير الإعدادات: ${t.message}") }
                }
            }
        }
        tabTools.findViewById<Button>(R.id.btnImportProfile).setOnClickListener {
            host.launchers.importProfilePicker.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        tabTools.findViewById<Button>(R.id.btnSaveAlias).setOnClickListener {
            val display = etContactDisplay.text.toString().trim()
            val alias = etContactAlias.text.toString().trim()
            val phone = etContactPhone.text.toString().trim().ifEmpty { null }
            if (display.isEmpty()) {
                host.toast("اكتب الاسم الأصلي كما هو في الهاتف")
                return@setOnClickListener
            }
            JarvisExecutors.uiDb.execute {
                JarvisDb.getInstance(act.applicationContext).upsertContactAndAlias(display, alias, phone)
                host.runUiSafe {
                    etContactDisplay.setText("")
                    etContactAlias.setText("")
                    etContactPhone.setText("")
                    host.showResultBanner("تم حفظ الجهة «$display» ✅")
                }
            }
        }
    }

    fun refreshBadges() {
        val appCtx = act.applicationContext
        JarvisExecutors.uiDb.execute {
            val db = JarvisDb.getInstance(appCtx)
            val nowMs = System.currentTimeMillis()
            val vaultCnt = runCatching { WorkVaultRepository.listEntities(appCtx, "").size }.getOrDefault(0)
            val openDeals = runCatching { ShadowDealLedger.listOpenAndFollowUp(db) }.getOrDefault(emptyList())
            val tasksCnt = runCatching { db.unhandledCount() }.getOrDefault(0)
            val vipCnt = runCatching { db.getAllVipContacts().size }.getOrDefault(0)

            val yshopDeals = openDeals.filter { it.brand == DealBrand.Y_SHOP }
            val importoDeals = openDeals.filter { it.brand == DealBrand.IMPORTO }
            val yshopStale = runCatching { ShadowDealLedger.detectStaleLoops(yshopDeals, nowMs).size }.getOrDefault(0)
            val importoStale = runCatching { ShadowDealLedger.detectStaleLoops(importoDeals, nowMs).size }.getOrDefault(0)

            val snap = ToolsStatSnapshot(
                yshopOpen = yshopDeals.size,
                yshopFollowUp = yshopDeals.count { it.status == DealStatus.FOLLOW_UP },
                yshopStale = yshopStale,
                yshopAmountYer = yshopDeals.sumOf { it.amountYer },
                importoOpen = importoDeals.size,
                importoFollowUp = importoDeals.count { it.status == DealStatus.FOLLOW_UP },
                importoStale = importoStale,
                importoAmountYer = importoDeals.sumOf { it.amountYer },
                vaultCount = vaultCnt,
                tasksCount = tasksCnt,
                vipCount = vipCnt
            )

            host.runUiSafe {
                cachedSnapshot = snap
                badgeToolVault.text = vaultCnt.toString()
                badgeToolDeals.text = openDeals.size.toString()
                badgeToolTasks.text = tasksCnt.toString()
                tvToolsStatusPill.text = if (openDeals.isEmpty()) "نشط • لا توجد حلقات" else "نشط • ${openDeals.size} مفتوحة"
                renderSelectedBrandStats(snap)
            }
        }
    }

    private fun initSegmentedToggle() {
        toolsSegBar.post {
            val width = toolsSegBar.width - toolsSegBar.paddingStart - toolsSegBar.paddingEnd
            if (width > 0) {
                segThumbWidth = width / 2
                val lp = toolsSegThumb.layoutParams
                lp.width = segThumbWidth
                toolsSegThumb.layoutParams = lp
                toolsSegThumb.translationX = if (selectedSegIndex == 0) 0f else -segThumbWidth.toFloat()
            }
        }

        btnToolsSegYshop.setOnClickListener { selectSegment(0) }
        btnToolsSegImporto.setOnClickListener { selectSegment(1) }
    }

    private fun selectSegment(index: Int) {
        if (selectedSegIndex == index) return
        selectedSegIndex = index
        val targetX = if (index == 0) 0f else -segThumbWidth.toFloat()
        if (segThumbWidth > 0) {
            toolsSegThumb.animate()
                .translationX(targetX)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        val activeColor = ContextCompat.getColor(act, R.color.jarvis_ink_primary)
        val inactiveColor = ContextCompat.getColor(act, R.color.jarvis_ink_secondary)
        btnToolsSegYshop.setTextColor(if (index == 0) activeColor else inactiveColor)
        btnToolsSegImporto.setTextColor(if (index == 1) activeColor else inactiveColor)
        renderSelectedBrandStats(cachedSnapshot)
    }

    private fun renderSelectedBrandStats(snap: ToolsStatSnapshot) {
        val nf = NumberFormat.getNumberInstance(Locale.US)
        if (selectedSegIndex == 0) {
            tvStatLeftLabel.text = "صفقات Y-SHOP المفتوحة"
            tvStatLeftValue.text = nf.format(snap.yshopOpen)
            tvStatLeftItem1.text = "قيد المتابعة: ${snap.yshopFollowUp}"
            tvStatLeftItem2.text = "تنبيهات راكدة: ${snap.yshopStale}"
            tvStatLeftItem3.text = "القيمة: ${nf.format(snap.yshopAmountYer)} ر.ي"
            btnToolsGlowCta.text = "فتح مركز موردي Y-SHOP"
        } else {
            tvStatLeftLabel.text = "صفقات IMPORTO المفتوحة"
            tvStatLeftValue.text = nf.format(snap.importoOpen)
            tvStatLeftItem1.text = "قيد المتابعة: ${snap.importoFollowUp}"
            tvStatLeftItem2.text = "تنبيهات راكدة: ${snap.importoStale}"
            tvStatLeftItem3.text = "القيمة: ${nf.format(snap.importoAmountYer)} ر.ي"
            btnToolsGlowCta.text = "فتح سجل صفقات IMPORTO"
        }

        val opsTotal = snap.vaultCount + snap.tasksCount
        tvStatRightLabel.text = "الخزنة والمهام"
        tvStatRightValue.text = nf.format(opsTotal)
        tvStatRightItem1.text = "مهام معلقة: ${snap.tasksCount}"
        tvStatRightItem2.text = "كيانات الخزنة: ${snap.vaultCount}"
        tvStatRightItem3.text = "جهات VIP: ${snap.vipCount}"
    }

    fun runPhotoScan() {
        tvPhotoStatus.text = "جارٍ فحص الاستوديو محلياً (المكرر، اللقطات، المهزوز)..."
        JarvisExecutors.heavyMedia.execute {
            val res = SmartPhotoCleaner.scanGallery(act.applicationContext)
            host.runUiSafe { tvPhotoStatus.text = res.formatSummary() }
        }
    }

    private fun requestTrashForCategory(uris: List<Uri>, label: String) {
        if (uris.isEmpty()) {
            host.toast("لا توجد صور في فئة $label (اضغط فحص أولاً).")
            return
        }
        val sender = SmartPhotoCleaner.buildTrashIntentSender(act, uris)
        if (sender == null) {
            host.toast("سلة المحذوفات الرسمية تتطلب Android 11+.")
            return
        }
        if (uris.size > SmartPhotoCleaner.MAX_TRASH_BATCH) {
            host.toast("سيتم نقل أول ${SmartPhotoCleaner.MAX_TRASH_BATCH} صورة من أصل ${uris.size} في هذه الدفعة.")
        }
        host.launchers.trash.launch(IntentSenderRequest.Builder(sender).build())
    }

    private fun bindBentoCard(id: Int, onClick: () -> Unit) {
        tabTools.findViewById<View?>(id)?.let { card ->
            JarvisMotion.applyJarvisPressFeedback(card)
            card.setOnClickListener { onClick() }
        }
    }

    private fun bindAccordion(headerId: Int, contentId: Int, toggleId: Int) {
        val header = tabTools.findViewById<View?>(headerId) ?: return
        val content = tabTools.findViewById<View?>(contentId) ?: return
        val toggle = tabTools.findViewById<TextView?>(toggleId)
        header.setOnClickListener {
            val show = content.visibility != View.VISIBLE
            content.visibility = if (show) View.VISIBLE else View.GONE
            toggle?.text = if (show) "إخفاء ▴" else "عرض ▾"
        }
    }
}
