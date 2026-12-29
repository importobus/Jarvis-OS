package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Transparency, Privacy & Diagnostics Dashboard.
 */
object PrivacyTrustDialog {

    fun show(activity: Activity) {
        val dp = activity.resources.displayMetrics.density
        val db = JarvisDb.getInstance(activity)
        val summary = JarvisFacade.getPrivacyAuditSummary(activity)
        val crashes = db.getRecentCrashes(10)

        val content = buildString {
            append(summary)
            append("\n\n")
            if (crashes.isEmpty()) {
                append("سجل الأعطال الداخلي: نظيف (لا توجد أخطاء مسجلة ✅)")
            } else {
                append("آخر الأخطاء التشخيصية المسجلة (${crashes.size}):\n")
                for (c in crashes) {
                    append("• $c\n")
                }
            }
        }

        val sv = ScrollView(activity)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt())
            setBackgroundColor(Color.TRANSPARENT)
        }
        val tv = TextView(activity).apply {
            text = content
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setLineSpacing(4 * dp, 1.0f)
            setTextIsSelectable(true)
        }
        box.addView(tv)
        sv.addView(box)

        AlertDialog.Builder(activity)
            .setTitle("لوحة الشفافية والأمان • JARVIS OS")
            .setView(sv)
            .setPositiveButton("إغلاق", null)
            .setNegativeButton("نسخ فحص ذاتي (0-PII)") { _, _ ->
                val bundle = buildSanitizedSelfCheckBundle(activity)
                val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("JARVIS Self-Check 0-PII", bundle))
                OrganismHaptics.play(activity, OrganismHaptics.Stage.TAB_CONFIRM, sv)
                Toast.makeText(activity, "تم نسخ الفحص الذاتي المعقّم (0-PII) ✅", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("مسح سجل الأعطال") { _, _ ->
                db.clearCrashes()
                Toast.makeText(activity, "تم مسح سجل الأعطال ✅", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /**
     * 1-Tap Sanitized Self-Check Support Bundle (v2.3.4):
     * Zero-PII diagnostic snapshot for fast debugging without leaking personal messages or keys.
     */
    fun buildSanitizedSelfCheckBundle(context: android.content.Context): String {
        val appCtx = context.applicationContext
        val health = SystemHealthGuard.check(appCtx, isUserInitiated = false)
        val waPkg = WaPackageAuthority.resolveForContext(appCtx, "PRIMARY")
        val owners = OverlayCoordinator.activeIslandOwners().joinToString(",").ifBlank { "none" }
        val org = OrganismStateBus.current()
        return buildString {
            appendLine("=== JARVIS OS v2.4.0 Sanitized Self-Check ===")
            appendLine("WA_Target=$waPkg")
            appendLine("Health=${health.batteryPct}% | ${health.voltageMv}mV | ${health.tempC}C | charging=${health.charging} | voltWarn=${health.voltageWarning}")
            appendLine("Network_Validated=${NetworkCircuitBreaker.isNetworkValidated(appCtx)} | CircuitOpen=${NetworkCircuitBreaker.isCircuitOpen()}")
            appendLine("Overlay_IslandOwners=$owners | Hibernated=${OverlayCoordinator.isHibernated()}")
            appendLine("Organism_CallYield=${org.callYieldActive} | UnknownChunks=${org.unknownChunkCount} | OfflineQueue=${OfflineVoiceActionQueue.size()}")
            appendLine("Supervisor=${AutomationSupervisor.summary()}")
        }
    }
}
