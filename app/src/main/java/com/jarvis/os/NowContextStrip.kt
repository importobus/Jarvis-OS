package com.jarvis.os

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Programmatic "Now Context Strip" + Progressive Disclosure Diagnostics Card (v2.4.0).
 * Zero XML layout edits — attaches cleanly at runtime and supports all 5 UI states:
 * EMPTY / LOADING / ACTIVE / SUCCESS / ERROR (+ Retry).
 */
object NowContextStrip {

    enum class UiLoadState { EMPTY, LOADING, ACTIVE, SUCCESS, ERROR }

    data class Handle(
        val stripView: LinearLayout,
        val refresh: () -> Unit,
        val detach: () -> Unit
    )

    fun attachToHomeTab(
        activity: MainActivity,
        tabHome: ViewGroup,
        db: JarvisDb
    ): Handle {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor("#111827"))
            setStroke(dp(1), Color.parseColor("#1F2937"))
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = cardBg
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvStatePill = TextView(activity).apply {
            text = "⏳ اللحظة الحالية..."
            textSize = 12f
            setTextColor(Color.parseColor("#38BDF8"))
        }
        val tvPhoneStatePill = TextView(activity).apply {
            text = "🟢 عادي"
            textSize = 11f
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#1E293B"))
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setOnClickListener {
                DrivingModeController.showDrivingHudSheet(activity) {
                    runCatching { VoiceOutputManager.speakIfHeadset(activity, "جارفس يستمع لك في وضع القيادة", isSentinelAlert = false) }
                }
            }
        }
        val tvRetry = TextView(activity).apply {
            text = "إعادة"
            textSize = 11f
            setTextColor(Color.parseColor("#F59E0B"))
            setPadding(dp(8), dp(2), dp(8), dp(2))
            visibility = View.GONE
        }

        topRow.addView(tvStatePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(tvPhoneStatePill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })
        topRow.addView(tvRetry)

        val tvSubline = TextView(activity).apply {
            text = "جاري قراءة حالة العتاد والصفقات المحلية..."
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, dp(4), 0, 0)
        }

        val quickChipsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        fun makeQuickChip(label: String, strokeHex: String, textHex: String, onTap: () -> Unit): TextView =
            TextView(activity).apply {
                text = label
                textSize = 10.5f
                setTextColor(Color.parseColor(textHex))
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(5), dp(8), dp(5))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#0F172A"))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1).coerceAtLeast(1), Color.parseColor(strokeHex))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(5)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { onTap() }
            }
        quickChipsRow.addView(makeQuickChip("🗄️ الخزنة", "#263248", "#E2E8F0") { EntityVaultHubSheet.show(activity) })
        quickChipsRow.addView(makeQuickChip("📒 الصفقات", "#263248", "#E2E8F0") { ShadowDealLedgerSheet.show(activity) })
        quickChipsRow.addView(makeQuickChip("⚡ المهام", "#263248", "#38BDF8") { UnifiedTaskCenterSheet.show(activity) })
        quickChipsRow.addView(makeQuickChip("🧠 أوفلاين", "#263248", "#94A3B8") { OfflineEmergencyLlmEngine.showSettingsSheet(activity) })

        root.addView(topRow)
        root.addView(tvSubline)
        root.addView(quickChipsRow)

        // Pin directly at top of tabHome (above homeScrollArea) so scrolling never clips the top half
        root.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(dp(14), dp(8), dp(14), dp(6))
        }
        if (tabHome !is android.widget.ScrollView) {
            tabHome.addView(root, 0)
        } else {
            val inner = tabHome.getChildAt(0) as? ViewGroup
            inner?.addView(root, 0)
        }

        fun renderState(
            state: UiLoadState,
            headline: String,
            detail: String,
            accentColor: Int
        ) {
            cardBg.setStroke(dp(1), accentColor)
            tvStatePill.text = headline
            tvStatePill.setTextColor(accentColor)
            tvSubline.text = detail
            tvRetry.visibility = if (state == UiLoadState.ERROR) View.VISIBLE else View.GONE
        }

        fun refreshNow() {
            renderState(
                UiLoadState.LOADING,
                "⏳ اللحظة الحالية • جاري التحديث...",
                "فحص الحرارة والجهد ودفتر الصفقات وخزنة العمل",
                Color.parseColor("#38BDF8")
            )
            JarvisExecutors.uiDb.execute {
                val outcome = runCatching {
                    val health = SystemHealthGuard.check(activity.applicationContext, isUserInitiated = false)
                    val org = OrganismStateBus.current()
                    val openDeals = ShadowDealLedger.listOpenAndFollowUp(db)
                    val staleDeals = ShadowDealLedger.detectStaleLoops(openDeals, System.currentTimeMillis())
                    val workEntities = runCatching { WorkVaultRepository.listEntities(activity).count { it.zone == VaultZone.WORK } }.getOrDefault(0)
                    Triple(health, org, Triple(openDeals.size, staleDeals.size, workEntities))
                }
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val devPolicy = DeviceContextMonitor.currentPolicy()
                    tvPhoneStatePill.text = devPolicy.statusPillArabic
                    outcome.onFailure { err ->
                        renderState(
                            UiLoadState.ERROR,
                            "⚠️ تعذّر قراءة الحالة الحية",
                            err.message ?: "خطأ غير متوقع — اضغط إعادة",
                            Color.parseColor("#EF4444")
                        )
                    }.onSuccess { (health, org, counts) ->
                        val (openCount, staleCount, workCount) = counts
                        val pm = activity.applicationContext.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                        val batOptExempt = pm?.isIgnoringBatteryOptimizations(activity.applicationContext.packageName) ?: true
                        val eval = HealthSeverityPolicy.evaluate(
                            tempC = health.tempC,
                            batteryPct = health.batteryPct,
                            voltageMv = health.voltageMv,
                            charging = health.charging,
                            hardStop = health.hardStop,
                            batteryOptExempt = batOptExempt,
                            healthOk = health.ok
                        )
                        val voltPart = if (health.voltageMv in 2500..4600) " • جهد %.2fV".format(java.util.Locale.US, health.voltageMv / 1000f) else ""
                        val hwSummary = "بطارية %d%% • حرارة %.1f°C%s • صفقات: %d • خزنة: %d".format(
                            java.util.Locale.US, health.batteryPct, health.tempC, voltPart, openCount, workCount
                        )
                        when {
                            eval.severity == HealthSeverity.CRITICAL -> renderState(
                                UiLoadState.ERROR,
                                eval.headlineAr,
                                hwSummary,
                                Color.parseColor(eval.accentColorHex)
                            )
                            eval.severity == HealthSeverity.WARNING || org.thermalWarning || org.lowVoltageAlert -> renderState(
                                UiLoadState.ACTIVE,
                                if (eval.severity == HealthSeverity.WARNING) eval.headlineAr else "🌡️ حماية عتاد نشطة (ThermalCampaignGovernor)",
                                hwSummary,
                                Color.parseColor(HealthSeverityPolicy.HEX_WARNING)
                            )
                            org.orbitLabel.isNotBlank() -> renderState(
                                UiLoadState.ACTIVE,
                                "⚡ حملة نشطة الآن: ${org.orbitLabel}",
                                hwSummary,
                                Color.parseColor("#22C55E")
                            )
                            org.offlineQueueCount > 0 -> renderState(
                                UiLoadState.ACTIVE,
                                "🔒 وضع محلي (OfflineLocal • طابور ${org.offlineQueueCount})",
                                hwSummary,
                                Color.parseColor("#818CF8")
                            )
                            staleCount > 0 -> renderState(
                                UiLoadState.ACTIVE,
                                "📌 $staleCount صفقات تحتاج متابعة الآن",
                                hwSummary,
                                Color.parseColor("#F59E0B")
                            )
                            openCount == 0 && workCount == 0 -> renderState(
                                UiLoadState.EMPTY,
                                "✨ اللحظة الحالية: هادئ وجاهز",
                                hwSummary,
                                Color.parseColor("#94A3B8")
                            )
                            else -> renderState(
                                UiLoadState.SUCCESS,
                                "✅ كل الأنظمة مستقرة (0% عبء غير لازم)",
                                hwSummary,
                                Color.parseColor("#22C55E")
                            )
                        }
                    }
                }
            }
        }

        val debounceHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val debouncedRefresh = Runnable {
            if (!activity.isFinishing && !activity.isDestroyed) refreshNow()
        }
        fun scheduleRefresh() {
            debounceHandler.removeCallbacks(debouncedRefresh)
            debounceHandler.postDelayed(debouncedRefresh, 300L)
        }
        tvRetry.setOnClickListener { refreshNow() }
        val busListener: (OrganismStateBus.State) -> Unit = { _ -> scheduleRefresh() }
        val contextListener: (DeviceContextSnapshot, DeviceContextPolicy) -> Unit = { _, _ -> scheduleRefresh() }
        OrganismStateBus.addListener(busListener)
        DeviceContextMonitor.addListener(contextListener)
        refreshNow()

        return Handle(
            stripView = root,
            refresh = { refreshNow() },
            detach = {
                debounceHandler.removeCallbacks(debouncedRefresh)
                OrganismStateBus.removeListener(busListener)
                DeviceContextMonitor.removeListener(contextListener)
                (root.parent as? ViewGroup)?.removeView(root)
            }
        )
    }

    /**
     * Progressive Disclosure card for VoicePackManager (Piper 1.12.20 / Whisper) & Hardware Diagnostics.
     * Collapsed by default to keep the screen clean; expands on tap with live 5-state refresh.
     */
    fun attachProgressiveDiagnosticsCard(
        activity: MainActivity,
        tabSystem: ViewGroup,
        onOpenVoicePack: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#111827"))
                setStroke(dp(1), Color.parseColor("#243047"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val header = TextView(activity).apply {
            text = "▸ تشخيص الصوت المحلي والعتاد (Piper 1.12.20 / Whisper)"
            textSize = 12.5f
            setTextColor(Color.parseColor("#E2E8F0"))
        }

        val detailsBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        val tvDiag = TextView(activity).apply {
            text = "جاري الفحص..."
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
        }

        val btnOpenPacks = TextView(activity).apply {
            text = "إدارة حزم الصوت (Piper / Whisper)"
            textSize = 11.5f
            setTextColor(Color.parseColor("#38BDF8"))
            setPadding(0, dp(6), 0, 0)
            setOnClickListener { onOpenVoicePack() }
        }

        detailsBox.addView(tvDiag)
        detailsBox.addView(btnOpenPacks)
        card.addView(header)
        card.addView(detailsBox)

        fun populateDiag() {
            tvDiag.text = "⏳ جاري فحص حزم Piper 1.12.20 / Whisper والعتاد..."
            JarvisExecutors.uiDb.execute {
                val res = runCatching {
                    val health = SystemHealthGuard.check(activity.applicationContext, isUserInitiated = false)
                    val mode = VoiceEngineRouter.getPreferredMode(activity.applicationContext)
                    val reduceMotion = OrganismHaptics.isReduceMotionEnabled(activity.applicationContext)
                    "وضع الصوت: ${mode.name} • البطارية: ${health.batteryPct}% (${health.voltageMv}mV) • الحرارة: ${health.tempC}°C • تقليل الحركة: ${if (reduceMotion) "مفعّل (0% GPU)" else "عادي"}"
                }
                activity.runOnUiThread {
                    tvDiag.text = res.getOrElse { "⚠️ تعذّر الفحص — اضغط لإعادة المحاولة" }
                }
            }
        }

        var expanded = false
        header.setOnClickListener {
            expanded = !expanded
            header.text = if (expanded) {
                "▾ تشخيص الصوت المحلي والعتاد (Piper 1.12.20 / Whisper)"
            } else {
                "▸ تشخيص الصوت المحلي والعتاد (Piper 1.12.20 / Whisper)"
            }
            detailsBox.visibility = if (expanded) View.VISIBLE else View.GONE
            if (expanded) populateDiag()
        }

        var targetContainer: ViewGroup = tabSystem
        if (tabSystem is android.widget.ScrollView) {
            targetContainer = (tabSystem.getChildAt(0) as? ViewGroup) ?: tabSystem
        }
        if (targetContainer !is android.widget.ScrollView) {
            targetContainer.addView(card, 0)
        }
    }
}
