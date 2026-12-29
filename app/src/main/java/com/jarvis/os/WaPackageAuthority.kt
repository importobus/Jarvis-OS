package com.jarvis.os

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Single authoritative WhatsApp package resolver & campaign safety guard (v2.3.4).
 * Eliminates the split-brain between com.whatsapp and com.whatsapp.w4b across all files:
 * - WhatsApp Business (com.whatsapp.w4b) is ALWAYS primary by default unless explicitly overridden.
 * - Provides structural node deduplication instead of hashCode() collisions.
 * - Enforces SUBMITTING -> UNKNOWN (never auto-reverting to FAILED to prevent double-posts).
 * - Implements Thermal / Low-Voltage Auto-Pause & Auto-Resume Campaign Governor.
 */
object WaPackageAuthority {
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val PKG_WHATSAPP_REGULAR = "com.whatsapp"

    val KNOWN_WHATSAPP_PACKAGES: Set<String> = setOf(PKG_WHATSAPP_BUSINESS, PKG_WHATSAPP_REGULAR)

    fun isWhatsAppPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return pkg.trim() in KNOWN_WHATSAPP_PACKAGES
    }

    /**
     * Resolves the authoritative target package for PRIMARY or TWIN profile.
     * Defaults to com.whatsapp.w4b (WhatsApp Business) for both PRIMARY and TWIN unless
     * explicitly overridden by the user or only regular WhatsApp is installed.
     */
    fun resolveTargetPackage(
        accountProfile: String = "PRIMARY",
        configuredPrimaryPkg: String? = null,
        configuredTwinPkg: String? = null,
        installedPackages: Set<String>? = null
    ): String {
        val norm = accountProfile.trim().uppercase(Locale.ROOT)
        val explicit = if (norm == "TWIN") {
            configuredTwinPkg?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            configuredPrimaryPkg?.trim()?.takeIf { it.isNotEmpty() }
        }
        val preferred = explicit ?: PKG_WHATSAPP_BUSINESS
        if (installedPackages == null) return preferred
        if (preferred in installedPackages) return preferred
        val fallback = if (preferred == PKG_WHATSAPP_BUSINESS) PKG_WHATSAPP_REGULAR else PKG_WHATSAPP_BUSINESS
        return if (fallback in installedPackages) fallback else preferred
    }

    /**
     * Ordered candidate list with Business primary first, deduplicated.
     */
    fun preferredOrder(
        accountProfile: String = "PRIMARY",
        configuredPrimaryPkg: String? = null,
        configuredTwinPkg: String? = null,
        installedPackages: Set<String>? = null
    ): List<String> {
        val primary = resolveTargetPackage(accountProfile, configuredPrimaryPkg, configuredTwinPkg, installedPackages)
        val alternate = if (primary == PKG_WHATSAPP_BUSINESS) PKG_WHATSAPP_REGULAR else PKG_WHATSAPP_BUSINESS
        val raw = listOf(primary, alternate).distinct()
        return if (installedPackages == null) raw else raw.filter { it in installedPackages }.ifEmpty { raw }
    }

    fun installedWhatsAppPackages(context: Context): Set<String> {
        val pm = context.packageManager
        val out = LinkedHashSet<String>()
        for (pkg in listOf(PKG_WHATSAPP_BUSINESS, PKG_WHATSAPP_REGULAR)) {
            val installed = try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            } catch (_: Throwable) {
                false
            }
            if (installed) out.add(pkg)
        }
        return out
    }

    fun resolveForContext(context: Context, accountProfile: String = "PRIMARY"): String {
        val rules = WaSelectorConfig.get(context)
        val configured = rules.waPackage.trim().takeIf { it in KNOWN_WHATSAPP_PACKAGES }
        val installed = installedWhatsAppPackages(context)
        return resolveTargetPackage(
            accountProfile = accountProfile,
            configuredPrimaryPkg = configured,
            configuredTwinPkg = configured,
            installedPackages = installed.ifEmpty { null }
        )
    }

    fun mediaPathsFor(context: Context, accountProfile: String = "PRIMARY"): List<String> {
        val order = preferredOrder(
            accountProfile = accountProfile,
            installedPackages = installedWhatsAppPackages(context).ifEmpty { null }
        )
        val out = ArrayList<String>()
        for (pkg in order) {
            if (pkg == PKG_WHATSAPP_BUSINESS) {
                out.add("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes")
                out.add("/storage/emulated/0/WhatsApp Business/Media/WhatsApp Business Voice Notes")
            } else {
                out.add("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")
                out.add("/storage/emulated/0/WhatsApp/Media/WhatsApp Voice Notes")
            }
        }
        return out
    }

    /**
     * Structural tile identity key replacing raw AccessibilityNodeInfo.hashCode() dedup.
     */
    fun structuralNodeKey(node: AccessibilityNodeInfo): String {
        val rect = Rect()
        try {
            node.getBoundsInScreen(rect)
        } catch (_: Throwable) {
        }
        val pkg = node.packageName?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty()
        val cls = node.className?.toString().orEmpty()
        val txt = node.text?.toString()?.trim()?.take(40).orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.take(40).orEmpty()
        return "$pkg|$id|$cls|${rect.left},${rect.top},${rect.right},${rect.bottom}|$txt|$desc"
    }

    /**
     * Enforces chunk state transitions:
     * Once a chunk enters SUBMITTING (Send button tapped), a timeout or uncertain post-send check
     * MUST transition to UNKNOWN (never FAILED) so automatic retries never double-post statuses.
     */
    fun resolvePostSubmitOutcome(
        currentState: String,
        confirmedPosted: Boolean,
        composerClosedAfter1s: Boolean = false
    ): String {
        if (confirmedPosted) return "DONE"
        return if (currentState.equals("SUBMITTING", ignoreCase = true)) {
            if (composerClosedAfter1s) "UNKNOWN" else "UNKNOWN"
        } else {
            "FAILED"
        }
    }

    /**
     * Stuck-Screen Watchdog grace periods:
     * 25s for Yemen Mobile image upload (WAIT_COMPOSER_CLOSE) vs 12s for navigation/search.
     */
    fun watchdogGraceMs(stage: String): Long {
        val upper = stage.trim().uppercase(Locale.ROOT)
        return when {
            upper.contains("UPLOAD") || upper.contains("COMPOSER_CLOSE") || upper.contains("SUBMIT") -> 25_000L
            else -> 12_000L
        }
    }
}

/**
 * Thermal / Low-Voltage Auto-Pause & Auto-Resume Campaign Governor.
 * Pauses cleanly between chunks at >=45C or <=3.55V, resumes automatically at <=41C or when charging.
 */
object ThermalCampaignGovernor {
    const val PAUSE_TEMP_C = 45.0f
    const val RESUME_TEMP_C = 41.0f
    const val PAUSE_VOLT_MV = 3550
    const val RESUME_VOLT_MV = 3650

    enum class Decision { CONTINUE, PAUSE_THERMAL, PAUSE_LOW_VOLTAGE, HARD_STOP }

    fun evaluate(snapshot: HealthSnapshot, currentlyPaused: Boolean): Decision {
        if (snapshot.hardStop) return Decision.HARD_STOP
        val validVolt = snapshot.voltageMv in 2500..4600
        if (currentlyPaused) {
            val tempSafe = snapshot.tempC <= RESUME_TEMP_C
            val voltSafe = snapshot.charging || !validVolt || snapshot.voltageMv >= RESUME_VOLT_MV
            return when {
                !tempSafe -> Decision.PAUSE_THERMAL
                !voltSafe -> Decision.PAUSE_LOW_VOLTAGE
                else -> Decision.CONTINUE
            }
        }
        if (snapshot.tempC >= PAUSE_TEMP_C) return Decision.PAUSE_THERMAL
        if (!snapshot.charging && validVolt && snapshot.voltageMv <= PAUSE_VOLT_MV) {
            return Decision.PAUSE_LOW_VOLTAGE
        }
        return Decision.CONTINUE
    }
}

/**
 * Pre-flight Campaign Readiness Checker (pure-data result + Arabic summary).
 */
object CampaignReadinessHelper {
    data class ReadinessReport(
        val ready: Boolean,
        val targetPackage: String,
        val issues: List<String>
    )

    fun check(
        context: Context,
        accountProfile: String = "PRIMARY",
        a11yEnabled: Boolean,
        overlayAllowed: Boolean,
        hasImages: Boolean
    ): ReadinessReport {
        val issues = ArrayList<String>()
        val installed = WaPackageAuthority.installedWhatsAppPackages(context)
        val targetPkg = WaPackageAuthority.resolveForContext(context, accountProfile)
        if (installed.isEmpty()) {
            issues.add("واتساب للأعمال غير مثبّت على الجهاز")
        }
        if (!a11yEnabled) {
            issues.add("خدمة إمكانية الوصول لـ JARVIS غير مفعّلة")
        }
        if (!overlayAllowed) {
            issues.add("إذن الظهور فوق التطبيقات مطلوب لدرع اللمس والجزيرة")
        }
        if (!hasImages) {
            issues.add("لم يتم اختيار أي صورة للحملة بعد")
        }
        val health = SystemHealthGuard.check(context, isUserInitiated = false)
        if (health.hardStop) {
            issues.add(health.reason)
        }
        return ReadinessReport(
            ready = issues.isEmpty(),
            targetPackage = targetPkg,
            issues = issues
        )
    }
}
