package com.jarvis.os

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * First-Run Setup Wizard using ObsidianBottomSheet & ObsidianSheetFactory v3.0.
 */
object OnboardingDialog {

    fun showIfFirstRun(activity: Activity) {
        if (!SecureVault.isOnboardingCompleted(activity)) {
            show(activity)
        }
    }

    fun show(activity: Activity) {
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        ObsidianBottomSheet.show(
            activity = activity,
            title = "معالج الإعداد السريع",
            subtitle = "أكمل الخطوات مرة واحدة ليعمل جارفيس بسلاسة"
        ) { h ->
            val statusCard = ObsidianSheetFactory.card(
                activity,
                fillHex = ObsidianSheetFactory.SURFACE_1,
                strokeHex = ObsidianSheetFactory.BORDER_RIM,
                paddingDp = 14,
                bottomMarginDp = 12
            )
            val statusView = TextView(activity).apply {
                setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                textSize = 13.5f
                letterSpacing = 0f
                setLineSpacing(dp(4).toFloat(), 1.0f)
            }
            statusCard.addView(statusView)
            h.contentContainer.addView(statusCard)

            fun refreshStatus() {
                val accOk = ActionEngine.hasService()
                val overlayOk = Settings.canDrawOverlays(activity)
                val pm = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
                val batteryOk = pm.isIgnoringBatteryOptimizations(activity.packageName)
                val keyOk = !SecureVault.getApiKey(activity).isNullOrBlank()
                statusView.text = buildString {
                    append("${if (accOk) "✅" else "⬜"} 1. خدمة الوصول للتحكم والأتمتة\n")
                    append("${if (overlayOk) "✅" else "⬜"} 2. الظهور فوق التطبيقات (شريط الحماية)\n")
                    append("${if (batteryOk) "✅" else "⬜"} 3. استثناء البطارية لعدم إغلاق الخدمة\n")
                    append("${if (keyOk) "✅" else "⬜"} 4. مفتاح الذكاء الاصطناعي (Gemini)")
                }
            }
            refreshStatus()

            fun addRow(label: String, onClick: () -> Unit) {
                h.contentContainer.addView(
                    ObsidianSheetFactory.row(activity, label) {
                        onClick()
                        refreshStatus()
                    }
                )
            }

            addRow("1) فتح إعدادات خدمة الوصول") {
                activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            addRow("2) تفعيل الظهور فوق التطبيقات") {
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}"))
                activity.startActivity(i)
            }
            addRow("3) استثناء من توفير البطارية") {
                try {
                    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))
                    activity.startActivity(i)
                } catch (_: Throwable) {
                    activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
            addRow("تحديث الحالة الآن") { refreshStatus() }

            h.footerContainer.visibility = View.VISIBLE
            val footerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            val startBtn = ObsidianSheetFactory.primaryButton(activity, "فهمت، ابدأ الاستخدام") {
                SecureVault.setOnboardingCompleted(activity, true)
                h.dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val laterBtn = ObsidianSheetFactory.secondaryButton(activity, "لاحقاً") {
                h.dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            footerRow.addView(startBtn)
            footerRow.addView(laterBtn)
            h.footerContainer.addView(footerRow)

            h.dialog.setOnShowListener { refreshStatus() }
        }
    }
}
