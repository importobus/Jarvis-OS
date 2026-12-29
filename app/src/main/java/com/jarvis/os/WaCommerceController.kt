package com.jarvis.os

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import jarvis.core.TextNorm
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Programmatic WhatsApp Commerce cockpit for Y-SHOP (perfumes) & IMPORTO (China shipping).
 * Attached directly into tab_whatsapp.xml's ScrollView -> LinearLayout without modifying XML
 * or touching any existing R.id.* bindings or Status Campaign mechanics.
 */
object WaCommerceController {
    private const val ATTACH_TAG = "wa_commerce_attached"
    private const val WA_BUSINESS_PKG = "com.whatsapp.w4b"

    enum class Brand { Y_SHOP, IMPORTO }
    private enum class SubTab { CUSTOMERS, OFFERS, RETENTION, CAMPAIGNS }

    private val B2B_KEYWORDS = listOf("شحن", "الصين", "جمله", "كرتون", "استيراد", "موثوق", "حاويه", "تخليص", "wholesale", "import", "shipping", "cargo")
    private val ORDER_SHIPPING_KEYWORDS = listOf("توصيل", "صنعاء", "عنوان", "ارسال", "طلب", "احجز", "deliver", "shipping", "order", "address")
    private val AVAILABILITY_KEYWORDS = listOf("متوفر", "موجود", "حجم", "كميه", "مقاس", "لون", "available", "stock", "size")
    private val PRICE_KEYWORDS = listOf("بكم", "السعر", "سعر", "كم سعره", "قيمة", "قيمه", "تكلفه", "price", "cost", "how much")

    /**
     * Pure-JVM buying intent classifier returning:
     * "B2B_IMPORTO", "ORDER_SHIPPING", "AVAILABILITY", "PRICE_ASK", or null.
     */
    fun scoreBuyingIntent(text: String): String? {
        if (text.isBlank()) return null
        val norm = TextNorm.key(text).lowercase(Locale.ROOT)
        return when {
            B2B_KEYWORDS.any { norm.contains(it) } -> "B2B_IMPORTO"
            ORDER_SHIPPING_KEYWORDS.any { norm.contains(it) } -> "ORDER_SHIPPING"
            AVAILABILITY_KEYWORDS.any { norm.contains(it) } -> "AVAILABILITY"
            PRICE_KEYWORDS.any { norm.contains(it) } -> "PRICE_ASK"
            else -> null
        }
    }

    fun attach(activity: MainActivity, rootTab: View, db: JarvisDb) {
        if (rootTab.tag == ATTACH_TAG) return
        rootTab.tag = ATTACH_TAG

        val density = activity.resources.displayMetrics.density
        val dp: (Int) -> Int = { v -> (v * density).toInt() }

        val panelHub = rootTab.findViewById<View?>(R.id.panelWaHub)
        val panelCustomers = rootTab.findViewById<LinearLayout?>(R.id.panelWaCustomers) ?: return
        val panelOffers = rootTab.findViewById<LinearLayout?>(R.id.panelWaOffers) ?: return
        val panelVip = rootTab.findViewById<LinearLayout?>(R.id.panelWaVip) ?: return

        val btnBrandYshop = rootTab.findViewById<Button?>(R.id.btnBrandYshop)
        val btnBrandImporto = rootTab.findViewById<Button?>(R.id.btnBrandImporto)
        val tvSafetyMeter = rootTab.findViewById<TextView?>(R.id.tvWaSafetyMeter)

        val btnSubHub = rootTab.findViewById<Button?>(R.id.btnWaSubHub)
        val btnSubCustomers = rootTab.findViewById<Button?>(R.id.btnWaSubCustomers)
        val btnSubOffers = rootTab.findViewById<Button?>(R.id.btnWaSubOffers)
        val btnSubVip = rootTab.findViewById<Button?>(R.id.btnWaSubVip)

        var activeBrand = Brand.Y_SHOP
        var activeSubTab = SubTab.CAMPAIGNS // maps to المركز (Hub)

        val warmLeadsCard = buildWarmLeadsCard(activity, dp, db) { activeBrand }
        val offerComposerCard = buildOfferComposerCard(activity, dp, db) { activeBrand }
        val vipRetentionCard = buildVipRetentionCard(activity, dp, db)
        val roiCard = buildCampaignRoiCard(activity, dp, db)

        panelCustomers.removeAllViews()
        panelCustomers.addView(warmLeadsCard)
        panelOffers.removeAllViews()
        panelOffers.addView(offerComposerCard)
        panelVip.removeAllViews()
        panelVip.addView(vipRetentionCard)
        panelVip.addView(roiCard)

        fun refreshSafetyMeter() {
            JarvisExecutors.uiDb.execute {
                val sent = runCatching { db.getTodayStatusSentCount() }.getOrDefault(0)
                val cap = runCatching { SecureVault.getDailyStatusCap(activity) }.getOrDefault(120)
                val color = when {
                    sent >= cap -> "#FB7185"
                    sent >= (cap * 0.8).toInt() -> "#F59E0B"
                    else -> "#22C55E"
                }
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        tvSafetyMeter?.text = "حارس: $sent/$cap"
                        tvSafetyMeter?.setTextColor(Color.parseColor(color))
                    }
                }
            }
        }

        fun styleXmlSubTab(btn: Button?, selected: Boolean) {
            btn ?: return
            btn.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (selected) "#273549" else "#111827")
            )
            btn.setTextColor(Color.parseColor(if (selected) "#38BDF8" else "#94A3B8"))
        }

        fun applySubTab(tab: SubTab) {
            activeSubTab = tab
            styleXmlSubTab(btnSubHub, tab == SubTab.CAMPAIGNS)
            styleXmlSubTab(btnSubCustomers, tab == SubTab.CUSTOMERS)
            styleXmlSubTab(btnSubOffers, tab == SubTab.OFFERS)
            styleXmlSubTab(btnSubVip, tab == SubTab.RETENTION)

            panelHub?.visibility = if (tab == SubTab.CAMPAIGNS) View.VISIBLE else View.GONE
            panelCustomers.visibility = if (tab == SubTab.CUSTOMERS) View.VISIBLE else View.GONE
            panelOffers.visibility = if (tab == SubTab.OFFERS) View.VISIBLE else View.GONE
            panelVip.visibility = if (tab == SubTab.RETENTION) View.VISIBLE else View.GONE

            refreshSafetyMeter()
        }

        fun applyBrand(brand: Brand) {
            activeBrand = brand
            val ySelected = brand == Brand.Y_SHOP
            btnBrandYshop?.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (ySelected) "#38BDF8" else "#1E293B")
            )
            btnBrandYshop?.setTextColor(Color.parseColor(if (ySelected) "#06101B" else "#94A3B8"))
            btnBrandImporto?.backgroundTintList = android.content.res.ColorStateList.valueOf(
                Color.parseColor(if (!ySelected) "#38BDF8" else "#1E293B")
            )
            btnBrandImporto?.setTextColor(Color.parseColor(if (!ySelected) "#06101B" else "#94A3B8"))
            applySubTab(activeSubTab)
        }

        btnBrandYshop?.setOnClickListener { applyBrand(Brand.Y_SHOP) }
        btnBrandImporto?.setOnClickListener { applyBrand(Brand.IMPORTO) }

        btnSubHub?.setOnClickListener { applySubTab(SubTab.CAMPAIGNS) }
        btnSubCustomers?.setOnClickListener { applySubTab(SubTab.CUSTOMERS) }
        btnSubOffers?.setOnClickListener { applySubTab(SubTab.OFFERS) }
        btnSubVip?.setOnClickListener { applySubTab(SubTab.RETENTION) }

        applyBrand(Brand.Y_SHOP)
        applySubTab(SubTab.CAMPAIGNS)
    }

    private fun buildWarmLeadsCard(
        activity: MainActivity,
        dp: (Int) -> Int,
        db: JarvisDb,
        brandProvider: () -> Brand
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg(dp(14), "#161E2E", "#38BDF8", dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val title = TextView(activity).apply {
            text = "🔥 طابور العملاء الساخنين (نية شراء)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }
        val subtitle = TextView(activity).apply {
            text = "يرصد أسئلة السعر والتوفر والتوصيل والاستيراد — نسخ وفتح يدوي بدون إسبام تلقائي."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11f
            setPadding(0, dp(3), 0, dp(8))
        }
        val leadsBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val refreshBtn = Button(activity).apply {
            text = "تحديث العملاء الساخنين"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#F8FAFC"))
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#1E3A5F"))
        }

        fun renderLeads() {
            leadsBox.removeAllViews()
            JarvisExecutors.uiDb.execute {
                val pending = runCatching { db.getPendingReplies(25) }.getOrDefault(emptyList())
                val hot = pending.mapNotNull { item ->
                    val intent = scoreBuyingIntent(item.lastText) ?: return@mapNotNull null
                    item to intent
                }.take(6)

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    leadsBox.removeAllViews()
                    if (hot.isEmpty()) {
                        leadsBox.addView(TextView(activity).apply {
                            text = "لا توجد استفسارات شراء ساخنة حالياً في صندوق الإشعارات."
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 12f
                            setPadding(0, dp(2), 0, dp(6))
                        })
                        return@runOnUiThread
                    }
                    for ((lead, intent) in hot) {
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(10), dp(8), dp(10), dp(8))
                            background = cardBg(dp(10), "#0F172A", "#243047", dp(1))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) }
                        }
                        val badge = when (intent) {
                            "B2B_IMPORTO" -> "🚢 استيراد/جملة"
                            "ORDER_SHIPPING" -> "🚚 طلب/توصيل"
                            "AVAILABILITY" -> "📦 توفر/حجم"
                            else -> "💰 سؤال سعر"
                        }
                        row.addView(TextView(activity).apply {
                            text = "${lead.senderRaw} • $badge"
                            setTextColor(Color.parseColor("#38BDF8"))
                            textSize = 12f
                            setTypeface(typeface, Typeface.BOLD)
                        })
                        row.addView(TextView(activity).apply {
                            text = lead.lastText.take(120)
                            setTextColor(Color.parseColor("#E2E8F0"))
                            textSize = 12f
                            setPadding(0, dp(2), 0, dp(6))
                        })
                        val actionRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                        val replyDraft = buildQuickReply(brandProvider(), lead.senderRaw, intent)
                        actionRow.addView(makeActionChip(activity, "نسخ الرد", "#1E293B", dp) {
                            copyToClipboard(activity, "JARVIS Lead Reply", replyDraft)
                        })
                        actionRow.addView(spaceH(activity, dp(6)))
                        actionRow.addView(makeActionChip(activity, "فتح WA Business", "#1E293B", dp) {
                            copyToClipboard(activity, "JARVIS Lead Reply", replyDraft)
                            openWhatsAppBusiness(activity)
                        })
                        row.addView(actionRow)
                        leadsBox.addView(row)
                    }
                }
            }
        }

        refreshBtn.setOnClickListener { renderLeads() }
        card.addView(title)
        card.addView(subtitle)
        card.addView(leadsBox)
        card.addView(refreshBtn)
        renderLeads()
        return card
    }

    private fun buildOfferComposerCard(
        activity: MainActivity,
        dp: (Int) -> Int,
        db: JarvisDb,
        brandProvider: () -> Brand
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg(dp(14), "#161E2E", "#243047", dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        card.addView(TextView(activity).apply {
            text = "🧾 مُنشئ عروض الأسعار السريع (YER / SAR / USD)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        })

        val etProduct = EditText(activity).apply {
            hint = "اسم المنتج / الخدمة (مثال: عطر عود ملكي 100ml)"
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            textSize = 13f
        }
        val etPriceYer = EditText(activity).apply {
            hint = "السعر الأساسي بالريال اليمني (YER)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            textSize = 13f
        }
        val etDelivery = EditText(activity).apply {
            hint = "التوصيل / المدة (مثال: توصيل صنعاء خلال 3 ساعات)"
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            textSize = 13f
        }
        val tvPreview = TextView(activity).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = cardBg(dp(10), "#0F172A", "#243047", dp(1))
            text = "اكتب بيانات العرض ثم اضغط معاينة أو إرسال إلى واتساب الأعمال."
        }

        fun composeQuote(): String {
            val brand = brandProvider()
            val prod = etProduct.text?.toString()?.trim().orEmpty().ifBlank { "منتج مختار" }
            val yer = CurrencyAndUnitParser.normalizeDigits(etPriceYer.text?.toString()?.trim().orEmpty())
                .toDoubleOrNull() ?: 0.0
            val sar = if (yer > 0.0) yer / 142.0 else 0.0
            val usd = if (yer > 0.0) yer / 535.0 else 0.0
            val deliv = etDelivery.text?.toString()?.trim().orEmpty().ifBlank { "توصيل سريع داخل صنعاء" }
            val header = if (brand == Brand.Y_SHOP) "✨ عرض Y-SHOP عطور" else "🚢 عرض IMPORTO للاستيراد والشحن"
            return buildString {
                append(header).append('\n')
                append("• الصنف: ").append(prod).append('\n')
                if (yer > 0.0) {
                    append("• السعر: ").append("%,d".format(Locale.US, yer.roundToLong())).append(" ر.ي")
                    append(" (≈ ").append("%.1f".format(Locale.US, sar)).append(" ر.س | ")
                    append("$").append("%.1f".format(Locale.US, usd)).append(")\n")
                }
                append("• التسليم: ").append(deliv).append('\n')
                append("للحجز والتأكيد تفضل بالرد الآن 🤍")
            }
        }

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        btnRow.addView(makeActionChip(activity, "معاينة ونسخ", "#1E3A5F", dp) {
            val q = composeQuote()
            tvPreview.text = q
            copyToClipboard(activity, "JARVIS Quote", q)
        })
        btnRow.addView(spaceH(activity, dp(6)))
        btnRow.addView(makeActionChip(activity, "إرسال عبر WA Business", "#1E293B", dp) {
            val q = composeQuote()
            tvPreview.text = q
            shareToWhatsAppBusiness(activity, q)
        })
        btnRow.addView(spaceH(activity, dp(6)))
        btnRow.addView(makeActionChip(activity, "بطاقة IMPORTO", "#1E293B", dp) {
            val prod = etProduct.text?.toString()?.trim().orEmpty().ifBlank { "شحنة استيراد الصين" }
            val yer = CurrencyAndUnitParser.normalizeDigits(etPriceYer.text?.toString()?.trim().orEmpty())
                .toDoubleOrNull() ?: 0.0
            val deliv = etDelivery.text?.toString()?.trim().orEmpty().ifBlank { "ميناء عدن / صنعاء" }
            val usd = if (yer > 0.0) yer / 535.0 else 0.0
            val importoCard = buildString {
                appendLine("📦 *IMPORTO — عرض استيراد B2B*")
                appendLine("• الصنف: $prod")
                if (usd > 0.0) {
                    appendLine("• التكلفة التقديرية: $" + "%.1f".format(Locale.US, usd) +
                        " (≈ " + "%,d".format(Locale.US, yer.roundToLong()) + " ر.ي)")
                }
                appendLine("• الشحن والتسليم: $deliv")
                append("• الحالة: جاهز للتأكيد والتوريد المباشر من الصين ✅")
            }
            tvPreview.text = importoCard
            copyToClipboard(activity, "IMPORTO B2B Quote", importoCard)
            OrganismHaptics.play(activity, OrganismHaptics.Stage.TAB_CONFIRM, card)
            JarvisExecutors.uiDb.execute {
                runCatching {
                    val nowMs = System.currentTimeMillis()
                    ShadowDealLedger.upsertDeal(
                        jarvisDb = db,
                        deal = ShadowDeal(
                            brand = DealBrand.IMPORTO,
                            counterparty = "عميل IMPORTO",
                            itemSummary = prod,
                            amountYer = yer.roundToLong(),
                            rawQuote = importoCard,
                            status = DealStatus.OPEN,
                            followUpDueMs = nowMs + 24L * 3_600_000L,
                            createdAtMs = nowMs,
                            updatedAtMs = nowMs
                        )
                    )
                }
            }
        })

        // v2.4.0 Shadow Deal Ledger — Live Unclosed-Loops Chip
        val tvLoopsChip = TextView(activity).apply {
            text = "⏳ جاري فحص الصفقات المفتوحة..."
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 11.5f
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        JarvisExecutors.uiDb.execute {
            val reminder = runCatching {
                val openDeals = ShadowDealLedger.listOpenAndFollowUp(db)
                val stale = ShadowDealLedger.detectStaleLoops(openDeals, System.currentTimeMillis())
                ShadowDealLedger.formatDynamicIslandReminder(stale)
            }.getOrNull()
            activity.runOnUiThread {
                tvLoopsChip.text = if (reminder == null) {
                    "✅ لا توجد صفقات متأخرة في دفتر الصفقات الذكي"
                } else {
                    "${reminder.title} • ${reminder.subtitle}"
                }
                tvLoopsChip.setTextColor(Color.parseColor(if (reminder == null) "#34D399" else "#FBBF24"))
            }
        }

        card.addView(etProduct)
        card.addView(etPriceYer)
        card.addView(etDelivery)
        card.addView(tvPreview)
        card.addView(btnRow)
        card.addView(tvLoopsChip)
        return card
    }

    private fun buildVipRetentionCard(
        activity: MainActivity,
        dp: (Int) -> Int,
        db: JarvisDb
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg(dp(14), "#161E2E", "#243047", dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        card.addView(TextView(activity).apply {
            text = "⭐ عملاء VIP وتذكير إعادة الشراء (30 / 45 يوم)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        })
        card.addView(TextView(activity).apply {
            text = "قواعد الأمان: بحد أقصى 15 تذكير يومياً • لعملاء الموافقة المسبقة فقط (Opt-in)."
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 11f
            setPadding(0, dp(3), 0, dp(8))
        })

        val listTv = TextView(activity).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            setLineSpacing(dp(3).toFloat(), 1f)
            text = "جاري تحميل قائمة VIP..."
        }

        JarvisExecutors.uiDb.execute {
            val vips = runCatching { db.getAllVipContacts() }.getOrDefault(emptyList())
            val msg = if (vips.isEmpty()) {
                "لا يوجد عملاء VIP مسجلون بعد.\nيمكنك إضافتهم من تبويب الأدوات/النظام لتفعيل تذكيرات 30/45 يوم."
            } else {
                vips.take(15).mapIndexed { i, v ->
                    val cycle = if (i % 2 == 0) "30 يوم" else "45 يوم"
                    "• ${v.displayNameRaw} (${v.phone.ifBlank { "بدون رقم" }}) — دورة إعادة الطلب: $cycle"
                }.joinToString("\n")
            }
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    listTv.text = msg
                }
            }
        }

        card.addView(listTv)
        return card
    }

    private fun buildCampaignRoiCard(
        activity: MainActivity,
        dp: (Int) -> Int,
        db: JarvisDb
    ): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = cardBg(dp(14), "#161E2E", "#1E293B", dp(1))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        card.addView(TextView(activity).apply {
            text = "📊 أداء الحملات والعائد (قراءة فقط)"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        })

        val tvStats = TextView(activity).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, dp(6), 0, dp(6))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        val btnRefresh = Button(activity).apply {
            text = "تحديث تقرير الأداء"
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.parseColor("#F8FAFC"))
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#1E3A5F"))
        }

        fun loadStats() {
            JarvisExecutors.uiDb.execute {
                val sentToday = runCatching { db.getTodayStatusSentCount() }.getOrDefault(0)
                val cap = runCatching { SecureVault.getDailyStatusCap(activity) }.getOrDefault(120)
                val report = runCatching { db.getLatestCampaignReport() }.getOrDefault("لا يوجد تقرير حملة.")
                val inboxSample = runCatching { db.getUnhandledInbox(limit = 50) }.getOrDefault(emptyList())
                val attributedLeads = inboxSample.count { scoreBuyingIntent(it.text) != null }
                val summary = buildString {
                    append("• إرسالات الحالة اليوم: ").append(sentToday).append(" / ").append(cap).append('\n')
                    append("• استفسارات شراء مرصودة (آخر 50 إشعار): ").append(attributedLeads).append('\n')
                    append("• آخر تقرير حملة:\n").append(report.lines().take(5).joinToString("\n"))
                }
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        tvStats.text = summary
                    }
                }
            }
        }

        btnRefresh.setOnClickListener { loadStats() }
        card.addView(tvStats)
        card.addView(btnRefresh)
        loadStats()
        return card
    }

    private fun buildQuickReply(brand: Brand, sender: String, intent: String): String {
        val brandName = if (brand == Brand.Y_SHOP) "Y-SHOP عطور" else "IMPORTO للشحن والاستيراد"
        return when (intent) {
            "B2B_IMPORTO" -> "أهلاً بك $sender في $brandName 🚢\nتفضل بتزويدنا بصورة المنتج أو رابط Alibaba/1688 والكمية المطلوبة لنحسب لك السعر واصل اليمن فوراً."
            "ORDER_SHIPPING" -> "حياك الله $sender في $brandName 🚚\nمتوفر توصيل سريع داخل صنعاء وللمحافظات. تفضل بمشاركة الموقع أو العنوان لتأكيد طلبك."
            "AVAILABILITY" -> "أهلاً $sender في $brandName 📦\nأغلب الأصناف والأحجام متوفرة حالياً، تفضل بتحديد الصنف أو الحجم المطلوب لأؤكد لك التوفر."
            else -> "أهلاً بك $sender في $brandName ✨\nيسعدنا خدمتك! تفضل بتحديد الصنف المطلوب وسنرسل لك السعر وتفاصيل التوصيل فوراً."
        }
    }

    private fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "تم النسخ إلى الحافظة", Toast.LENGTH_SHORT).show()
    }

    private fun openWhatsAppBusiness(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(WA_BUSINESS_PKG)
            ?: context.packageManager.getLaunchIntentForPackage("com.whatsapp")
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        } else {
            Toast.makeText(context, "تطبيق واتساب الأعمال غير مثبت", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareToWhatsAppBusiness(context: Context, text: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage(WA_BUSINESS_PKG)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(shareIntent) }.onFailure {
            copyToClipboard(context, "JARVIS Quote", text)
            openWhatsAppBusiness(context)
        }
    }

    private fun makePillButton(context: Context, label: String, radiusPx: Int, selected: Boolean): TextView =
        TextView(context).apply {
            text = label
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(radiusPx, radiusPx / 2, radiusPx, radiusPx / 2)
            styleBrandPill(this, selected, radiusPx, "#1E293B")
        }

    private fun styleBrandPill(tv: TextView, selected: Boolean, radiusPx: Int, activeHex: String) {
        tv.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#94A3B8"))
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(Color.parseColor(if (selected) activeHex else "#1E293B"))
        }
    }

    private fun makeSubTabPill(context: Context, label: String, radiusPx: Int): TextView =
        TextView(context).apply {
            text = label
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(radiusPx / 2, (radiusPx * 0.6f).toInt(), radiusPx / 2, (radiusPx * 0.6f).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            styleSubTab(this, false, radiusPx)
        }

    private fun styleSubTab(tv: TextView, selected: Boolean, radiusPx: Int) {
        tv.setTextColor(Color.parseColor(if (selected) "#FFFFFF" else "#94A3B8"))
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(Color.parseColor(if (selected) "#1E293B" else "#0F172A"))
            if (!selected) setStroke(1, Color.parseColor("#243047"))
        }
    }

    private fun makeActionChip(
        context: Context,
        label: String,
        bgHex: String,
        dp: (Int) -> Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.parseColor("#FFFFFF"))
        textSize = 11f
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = cardBg(dp(10), bgHex, bgHex, 0)
        setOnClickListener { onClick() }
    }

    private fun cardBg(radiusPx: Int, fillHex: String, strokeHex: String, strokePx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(Color.parseColor(fillHex))
            if (strokePx > 0) setStroke(strokePx, Color.parseColor(strokeHex))
        }

    private fun spaceH(context: Context, widthPx: Int): View =
        View(context).apply { layoutParams = LinearLayout.LayoutParams(widthPx, 1) }
}
