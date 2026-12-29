package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ShadowDealLedgerSheet {
    fun show(activity: Activity, initialBrand: DealBrand? = null) {
        val db = JarvisDb.getInstance(activity)
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        var selectedBrand: DealBrand? = initialBrand
        var onlyOpen = true

        ObsidianBottomSheet.show(
            activity = activity,
            title = "سجل الصفقات",
            subtitle = "Y-SHOP • IMPORTO"
        ) { h ->
            val searchEt = EditText(activity).apply {
                hint = "ابحث بالعميل أو المورّد أو الصنف..."
                setHintTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                textSize = 14f
                letterSpacing = 0f
                minHeight = dp(48)
                background = ObsidianSheetFactory.roundedBg(
                    activity,
                    ObsidianSheetFactory.SURFACE_1,
                    ObsidianSheetFactory.BORDER_RIM,
                    radiusDp = 12
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            val filterRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

            fun statusLabelAr(status: DealStatus): String = when (status) {
                DealStatus.OPEN -> "مفتوحة"
                DealStatus.FOLLOW_UP -> "متابعة"
                DealStatus.CLOSED -> "مغلقة"
                DealStatus.LOST -> "خسارة"
            }

            fun render() {
                JarvisExecutors.uiDb.execute {
                    val statuses = if (onlyOpen) setOf(DealStatus.OPEN, DealStatus.FOLLOW_UP) else null
                    val deals = ShadowDealLedger.listDeals(
                        jarvisDb = db,
                        brand = selectedBrand,
                        statuses = statuses,
                        query = searchEt.text?.toString().orEmpty(),
                        limit = 80
                    )
                    val staleIds = ShadowDealLedger.detectStaleLoops(deals, System.currentTimeMillis())
                        .map { it.deal.id }.toSet()
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        listBox.removeAllViews()
                        if (deals.isEmpty()) {
                            listBox.addView(TextView(activity).apply {
                                text = "لا توجد صفقات مطابقة في هذا الفلتر."
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                textSize = 13f
                                letterSpacing = 0f
                                setPadding(0, dp(12), 0, dp(12))
                            })
                            return@runOnUiThread
                        }
                        for (d in deals) {
                            val isStale = d.id in staleIds
                            val strokeHex = when {
                                isStale -> ObsidianSheetFactory.ACCENT_WARNING
                                d.isClosed -> ObsidianSheetFactory.BORDER_HAIRLINE
                                else -> ObsidianSheetFactory.BORDER_RIM
                            }
                            val card = ObsidianSheetFactory.card(activity, strokeHex = strokeHex, paddingDp = 12, bottomMarginDp = 8)
                            val brandTag = if (d.brand == DealBrand.IMPORTO) "IMPORTO" else "Y-SHOP"
                            val amt = if (d.amountYer > 0L) " • ${"%,d".format(Locale.US, d.amountYer)} ر.ي" else ""
                            card.addView(TextView(activity).apply {
                                text = "[$brandTag] ${d.counterparty}$amt"
                                setTextColor(
                                    Color.parseColor(
                                        if (isStale) ObsidianSheetFactory.ACCENT_WARNING else ObsidianSheetFactory.INK_PRIMARY
                                    )
                                )
                                textSize = 14f
                                letterSpacing = 0f
                            })
                            val staleBadge = if (isStale) " • ⏳ متأخرة" else ""
                            card.addView(TextView(activity).apply {
                                text = "${d.itemSummary} • ${statusLabelAr(d.status)}$staleBadge • ${timeFmt.format(Date(d.updatedAtMs))}"
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                textSize = 12.5f
                                letterSpacing = 0f
                                setPadding(0, dp(3), 0, dp(8))
                            })
                            if (!d.isClosed) {
                                val actions = LinearLayout(activity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    layoutDirection = View.LAYOUT_DIRECTION_RTL
                                }
                                val followBtn = ObsidianSheetFactory.secondaryButton(
                                    activity,
                                    "متابعة +24س",
                                    textColorHex = ObsidianSheetFactory.ACCENT_PRIMARY,
                                    fillHex = ObsidianSheetFactory.TINT_ACCENT,
                                    strokeHex = ObsidianSheetFactory.BORDER_RIM
                                ) {
                                    JarvisExecutors.uiDb.execute {
                                        ShadowDealLedger.updateStatus(db, d.id, DealStatus.FOLLOW_UP, System.currentTimeMillis() + 86_400_000L)
                                        activity.runOnUiThread {
                                            Toast.makeText(activity, "تمت جدولة المتابعة بعد 24 ساعة ✅", Toast.LENGTH_SHORT).show()
                                            render()
                                        }
                                    }
                                }.apply {
                                    textSize = 12.5f
                                    setPadding(dp(6), dp(8), dp(6), dp(8))
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        marginEnd = dp(6)
                                    }
                                }
                                val closeBtn = ObsidianSheetFactory.secondaryButton(
                                    activity,
                                    "إغلاق ✅",
                                    textColorHex = ObsidianSheetFactory.ACCENT_SUCCESS,
                                    fillHex = ObsidianSheetFactory.TINT_SUCCESS,
                                    strokeHex = ObsidianSheetFactory.ACCENT_SUCCESS
                                ) {
                                    JarvisExecutors.uiDb.execute {
                                        ShadowDealLedger.updateStatus(db, d.id, DealStatus.CLOSED)
                                        activity.runOnUiThread {
                                            Toast.makeText(activity, "تم إغلاق الصفقة ✅", Toast.LENGTH_SHORT).show()
                                            render()
                                        }
                                    }
                                }.apply {
                                    textSize = 12.5f
                                    setPadding(dp(6), dp(8), dp(6), dp(8))
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        marginEnd = dp(6)
                                    }
                                }
                                val lostBtn = ObsidianSheetFactory.secondaryButton(
                                    activity,
                                    "خسارة",
                                    textColorHex = ObsidianSheetFactory.ACCENT_DANGER,
                                    fillHex = ObsidianSheetFactory.TINT_DANGER,
                                    strokeHex = ObsidianSheetFactory.ACCENT_DANGER
                                ) {
                                    JarvisExecutors.uiDb.execute {
                                        ShadowDealLedger.updateStatus(db, d.id, DealStatus.LOST)
                                        activity.runOnUiThread { render() }
                                    }
                                }.apply {
                                    textSize = 12.5f
                                    setPadding(dp(6), dp(8), dp(6), dp(8))
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                }
                                actions.addView(followBtn)
                                actions.addView(closeBtn)
                                actions.addView(lostBtn)
                                card.addView(actions)
                            }
                            listBox.addView(card)
                        }
                    }
                }
            }

            val chipViews = mutableListOf<Pair<String, TextView>>()
            fun refreshChips() {
                chipViews.forEach { (key, tv) ->
                    val active = when (key) {
                        "ALL" -> selectedBrand == null
                        "Y_SHOP" -> selectedBrand == DealBrand.Y_SHOP
                        "IMPORTO" -> selectedBrand == DealBrand.IMPORTO
                        "OPEN" -> onlyOpen
                        else -> false
                    }
                    tv.setTextColor(
                        Color.parseColor(
                            if (active) ObsidianSheetFactory.INK_ON_ACCENT else ObsidianSheetFactory.INK_PRIMARY
                        )
                    )
                    tv.background = ObsidianSheetFactory.roundedBg(
                        activity,
                        if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.SURFACE_3,
                        if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE,
                        radiusDp = 999
                    )
                }
            }

            fun addChip(key: String, label: String, onTap: () -> Unit) {
                val tv = ObsidianSheetFactory.pill(activity, label).apply {
                    minimumHeight = dp(40)
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) }
                    isClickable = true
                    isFocusable = true
                    JarvisMotion.applyJarvisPressFeedback(this)
                    setOnClickListener {
                        onTap()
                        refreshChips()
                        render()
                    }
                }
                chipViews.add(key to tv)
                filterRow.addView(tv)
            }

            addChip("ALL", "الكل") { selectedBrand = null }
            addChip("Y_SHOP", "Y-SHOP") { selectedBrand = DealBrand.Y_SHOP }
            addChip("IMPORTO", "IMPORTO") { selectedBrand = DealBrand.IMPORTO }
            addChip("OPEN", "المفتوحة") { onlyOpen = !onlyOpen }
            refreshChips()

            searchEt.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = render()
            })

            h.contentContainer.addView(searchEt)
            h.contentContainer.addView(filterRow)
            h.contentContainer.addView(listBox)
            render()
        }
    }
}
