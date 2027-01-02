package com.jarvis.os

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.provider.Settings
import android.view.WindowManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Pure-JVM planner that clusters WhatsApp groups sharing a common base prefix
 * (e.g., "عروض الرياض 1", "عروض الرياض 2", "عروض الرياض 3") into single search batches
 * to cut Accessibility search cycles dramatically.
 */
object ClusteredMentionPlanner {

    data class SearchBatch(
        val searchPrefix: String,
        val targets: List<String>,
        val isClustered: Boolean
    )

    private val trailingNoiseRegex = Regex(
        """[\s\-–—_•|/:.,()\[\]{}0-9٠-٩۰-۹]+$"""
    )
    private val multiSpaceRegex = Regex("""\s+""")

    private fun norm(raw: String): String {
        return raw.trim()
            .replace("\u0640", "")
            .replace(Regex("[\u064B-\u065F\u0670]"), "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(multiSpaceRegex, " ")
            .lowercase(Locale.ROOT)
    }

    fun extractSharedPrefix(name: String): String {
        var cur = name.trim().replace(multiSpaceRegex, " ")
        var prev: String
        do {
            prev = cur
            cur = cur.replace(trailingNoiseRegex, "").trim()
        } while (cur != prev && cur.isNotEmpty())
        return cur
    }

    fun planBatches(
        groupNames: List<String>,
        maxBatchSize: Int = 5,
        excludedNames: Set<String> = emptySet(),
        excludeKeywords: Set<String> = emptySet()
    ): List<SearchBatch> {
        val batchCap = maxBatchSize.coerceAtLeast(1)
        val excludedNorm = excludedNames.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        val keywordsNorm = excludeKeywords.map { norm(it) }.filter { it.isNotEmpty() }

        val seen = LinkedHashSet<String>()
        val filtered = ArrayList<String>()
        for (raw in groupNames) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val n = norm(trimmed)
            if (n.isEmpty()) continue
            if (n in excludedNorm) continue
            if (keywordsNorm.any { kw -> n.contains(kw) }) continue
            if (seen.add(n)) {
                filtered.add(trimmed)
            }
        }

        if (filtered.isEmpty()) return emptyList()

        // Group by normalized extracted prefix, preserving first-seen display prefix.
        val grouped = LinkedHashMap<String, MutableList<String>>()
        val displayPrefix = LinkedHashMap<String, String>()
        for (name in filtered) {
            val p = extractSharedPrefix(name)
            val key = if (p.length >= 2) norm(p) else "__solo__${norm(name)}"
            if (key !in displayPrefix) {
                displayPrefix[key] = if (p.length >= 2) p else name
            }
            grouped.getOrPut(key) { ArrayList() }.add(name)
        }

        val out = ArrayList<SearchBatch>()
        for ((key, members) in grouped) {
            val isCluster = !key.startsWith("__solo__") && members.size >= 2
            if (isCluster) {
                val prefix = displayPrefix[key] ?: members.first()
                for (chunk in members.chunked(batchCap)) {
                    out.add(SearchBatch(searchPrefix = prefix, targets = chunk, isClustered = true))
                }
            } else {
                for (single in members) {
                    out.add(SearchBatch(searchPrefix = single, targets = listOf(single), isClustered = false))
                }
            }
        }
        return out
    }
}

/**
 * Pure-JVM verification gates for WhatsApp Status mention selection,
 * IME dismissal before tapping Done, backfill accounting, and post-send cooldown.
 */
object MentionSelectionVerifier {

    enum class GateDecision {
        ALLOW,
        WAIT_DISMISS_IME,
        WAIT_COMPOSER_CLOSE,
        TRIGGER_BACKFILL
    }

    fun hasVerifiedDelta(beforeCount: Int, afterCount: Int): Boolean {
        return afterCount > beforeCount
    }

    fun missingBackfillCount(selectedCount: Int, expectedCount: Int): Int {
        return (expectedCount - selectedCount).coerceAtLeast(0)
    }

    fun evaluateMentionDoneGate(
        imeVisible: Boolean,
        selectedCount: Int,
        expectedCount: Int
    ): GateDecision {
        if (imeVisible) return GateDecision.WAIT_DISMISS_IME
        if (missingBackfillCount(selectedCount, expectedCount) > 0) return GateDecision.TRIGGER_BACKFILL
        return GateDecision.ALLOW
    }

    fun evaluatePostSendCooldownGate(composerActivityOpen: Boolean): GateDecision {
        return if (composerActivityOpen) GateDecision.WAIT_COMPOSER_CLOSE else GateDecision.ALLOW
    }
}

/**
 * Pure-JVM group categorization and filtering engine with Arabic normalization.
 */
object GroupCategoryEngine {

    const val DEFAULT_CATEGORY = "عام"

    data class CategorizedGroup(
        val name: String,
        val category: String = DEFAULT_CATEGORY,
        val enabled: Boolean = true
    )

    private val diacriticsRegex = Regex("[\u064B-\u065F\u0670]")
    private val whitespaceRegex = Regex("\\s+")

    fun normalizeCategory(raw: String?): String {
        val cleaned = raw.orEmpty()
            .trim()
            .replace("\u0640", "")
            .replace(diacriticsRegex, "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(whitespaceRegex, " ")
            .lowercase(Locale.ROOT)
        return cleaned.ifBlank { DEFAULT_CATEGORY }
    }

    fun filterForCampaign(
        groups: List<CategorizedGroup>,
        requestedCategory: String?
    ): List<CategorizedGroup> {
        val enabledOnly = groups.filter { it.enabled }
        val reqNorm = requestedCategory?.trim()?.takeIf { it.isNotEmpty() }?.let { normalizeCategory(it) }
        if (reqNorm == null || reqNorm == "الكل" || reqNorm == "all") {
            return enabledOnly
        }
        return enabledOnly.filter { normalizeCategory(it.category) == reqNorm }
    }
}

/**
 * Pure-JVM resolver separating Primary WhatsApp (UserHandle{0}) from App Twin (UserHandle{999}).
 * Ensures PRIMARY always resolves to com.whatsapp first — never com.whatsapp.w4b first.
 */
object WhatsAppProfileResolver {

    enum class Profile { PRIMARY, TWIN }

    data class ResolvedProfile(
        val profile: Profile,
        val packageName: String,
        val userHandleLabel: String
    )

    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    fun resolve(
        accountProfile: String,
        configuredPrimaryPkg: String? = null,
        configuredTwinPkg: String? = null
    ): ResolvedProfile {
        val normalized = accountProfile.trim().uppercase(Locale.ROOT)
        return if (normalized == "TWIN") {
            val twinPkg = configuredTwinPkg?.trim()?.takeIf { it.isNotEmpty() } ?: PKG_WHATSAPP_BUSINESS
            ResolvedProfile(
                profile = Profile.TWIN,
                packageName = twinPkg,
                userHandleLabel = "UserHandle{999}"
            )
        } else {
            val primaryPkg = configuredPrimaryPkg?.trim()?.takeIf { it.isNotEmpty() } ?: PKG_WHATSAPP
            ResolvedProfile(
                profile = Profile.PRIMARY,
                packageName = primaryPkg,
                userHandleLabel = "UserHandle{0}"
            )
        }
    }

    /**
     * Resolves profile packages for devices (e.g., ITEL S686LN) where WhatsApp Business
     * (`com.whatsapp.w4b`) is the PRIMARY account when no explicit override is configured.
     * Existing [resolve] and [candidatePackages] remain unchanged for unit-test compatibility.
     */
    fun resolveForBusinessPrimary(
        accountProfile: String,
        configuredPrimaryPkg: String? = null,
        configuredTwinPkg: String? = null
    ): ResolvedProfile {
        val normalized = accountProfile.trim().uppercase(Locale.ROOT)
        return if (normalized == "TWIN") {
            val twinPkg = configuredTwinPkg?.trim()?.takeIf { it.isNotEmpty() } ?: PKG_WHATSAPP_BUSINESS
            ResolvedProfile(
                profile = Profile.TWIN,
                packageName = twinPkg,
                userHandleLabel = "UserHandle{999}"
            )
        } else {
            val primaryPkg = configuredPrimaryPkg?.trim()?.takeIf { it.isNotEmpty() } ?: PKG_WHATSAPP_BUSINESS
            ResolvedProfile(
                profile = Profile.PRIMARY,
                packageName = primaryPkg,
                userHandleLabel = "UserHandle{0}"
            )
        }
    }

    fun candidatePackages(
        accountProfile: String,
        configuredPrimaryPkg: String? = null,
        configuredTwinPkg: String? = null
    ): List<String> {
        val resolved = resolve(accountProfile, configuredPrimaryPkg, configuredTwinPkg)
        val alternate = if (resolved.packageName == PKG_WHATSAPP) PKG_WHATSAPP_BUSINESS else PKG_WHATSAPP
        return listOf(resolved.packageName, alternate).distinct()
    }
}

/**
 * Programmatic Obsidian Dark 1-page floating campaign setup dialog.
 * Zero XML layout changes required.
 */
object CampaignLaunchDialog {

    data class CampaignSetup(
        val accountProfile: String,
        val brandEntity: String,
        val imageMode: String, // "SINGLE" | "DUAL" | "MULTI"
        val sequentialImageByImage: Boolean,
        val caption: String,
        val delayMinSec: Int,
        val delayMaxSec: Int,
        val categoryFilter: String
    )

    private const val COLOR_BG = "#0B0F17"
    private const val COLOR_SURFACE = "#161E2E"
    private const val COLOR_INPUT = "#0E1420"
    private const val COLOR_BORDER = "#2E3E5C"
    private const val COLOR_ACCENT = "#38BDF8"
    private const val COLOR_TEXT_PRIMARY = "#F8FAFC"
    private const val COLOR_TEXT_SECONDARY = "#94A3B8"
    private const val COLOR_SUCCESS = "#22C55E"

    fun show(
        context: Context,
        defaultProfile: String = "PRIMARY",
        availableCategories: List<String> = listOf("عام"),
        onConfirm: (CampaignSetup) -> Unit
    ) {
        if (context is Activity && (context.isFinishing || context.isDestroyed)) return
        if (context !is Activity && !Settings.canDrawOverlays(context)) return
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        fun roundedBg(fillHex: String, strokeHex: String = COLOR_BORDER, radiusDp: Int = 14): GradientDrawable {
            return GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusDp * density
                setColor(Color.parseColor(fillHex))
                setStroke(dp(1), Color.parseColor(strokeHex))
            }
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(16))
            background = roundedBg(COLOR_BG, COLOR_BORDER, 20)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        fun addLabel(text: String) {
            root.addView(TextView(context).apply {
                this.text = text
                textSize = 12f
                setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
                setPadding(0, dp(10), 0, dp(4))
            })
        }

        fun styledInput(hintText: String, initial: String = "", inputType: Int = InputType.TYPE_CLASS_TEXT): EditText {
            return EditText(context).apply {
                hint = hintText
                setText(initial)
                this.inputType = inputType
                setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
                setHintTextColor(Color.parseColor("#8FA0B8"))
                textSize = 14f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = roundedBg(COLOR_INPUT, COLOR_BORDER, 10)
            }
        }

        // Title
        root.addView(TextView(context).apply {
            text = "إعداد حملة الحالة السريع"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
        })
        root.addView(TextView(context).apply {
            text = "صفحة واحدة • وضع Obsidian Dark"
            textSize = 11f
            setTextColor(Color.parseColor(COLOR_ACCENT))
            setPadding(0, dp(2), 0, dp(8))
        })

        // Profile selector (PRIMARY / TWIN)
        addLabel("حساب واتساب")
        val profileGroup = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            background = roundedBg(COLOR_SURFACE, COLOR_BORDER, 10)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val rbPrimary = RadioButton(context).apply {
            text = "الأساسي (PRIMARY)"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            id = View.generateViewId()
        }
        val rbTwin = RadioButton(context).apply {
            text = "التوأم (TWIN)"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            id = View.generateViewId()
        }
        profileGroup.addView(rbPrimary)
        profileGroup.addView(rbTwin)
        if (defaultProfile.equals("TWIN", ignoreCase = true)) rbTwin.isChecked = true else rbPrimary.isChecked = true
        root.addView(profileGroup)

        // Brand / Entity
        addLabel("العلامة التجارية / الكيان")
        val etBrand = styledInput("مثال: الشركة الأساسية أو متجر إلكتروني")
        root.addView(etBrand)

        // Image mode (1 / 2 / multi) + sequential toggle
        addLabel("نمط الصور")
        val imgGroup = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            background = roundedBg(COLOR_SURFACE, COLOR_BORDER, 10)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val rb1 = RadioButton(context).apply {
            text = "صورة (1)"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            id = View.generateViewId()
            isChecked = true
        }
        val rb2 = RadioButton(context).apply {
            text = "صورتان (2)"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            id = View.generateViewId()
        }
        val rbMulti = RadioButton(context).apply {
            text = "متعددة"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            id = View.generateViewId()
        }
        imgGroup.addView(rb1)
        imgGroup.addView(rb2)
        imgGroup.addView(rbMulti)
        root.addView(imgGroup)

        val cbSequential = CheckBox(context).apply {
            text = "إرسال متتابع (صورة بصورة)"
            setTextColor(Color.parseColor(COLOR_TEXT_PRIMARY))
            isChecked = true
            setPadding(0, dp(6), 0, dp(2))
        }
        root.addView(cbSequential)

        // Category filter
        addLabel("فلتر تصنيف القروبات (${availableCategories.take(4).joinToString(" / ")})")
        val etCategory = styledInput("اتركه فارغاً أو اكتب: عام / الكل", GroupCategoryEngine.DEFAULT_CATEGORY)
        root.addView(etCategory)

        // Caption
        addLabel("النص / الكابشن")
        val etCaption = styledInput("أضف وصف الحالة هنا...")
        etCaption.minLines = 2
        root.addView(etCaption)

        // Custom Delay (min / max sec)
        addLabel("فاصل الأمان بين الدفعات (ثوانٍ)")
        val delayRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etMinDelay = styledInput("الحد الأدنى", "15", InputType.TYPE_CLASS_NUMBER).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        }
        val etMaxDelay = styledInput("الحد الأقصى", "25", InputType.TYPE_CLASS_NUMBER).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        delayRow.addView(etMinDelay)
        delayRow.addView(etMaxDelay)
        root.addView(delayRow)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        val btnLaunch = Button(context).apply {
            text = "إطلاق الحملة"
            setTextColor(Color.parseColor(COLOR_BG))
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(COLOR_SUCCESS, COLOR_SUCCESS, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginEnd = dp(6)
            }
        }
        val btnCancel = Button(context).apply {
            text = "إلغاء"
            setTextColor(Color.parseColor(COLOR_TEXT_SECONDARY))
            background = roundedBg(COLOR_SURFACE, COLOR_BORDER, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                marginStart = dp(6)
            }
        }
        btnRow.addView(btnLaunch)
        btnRow.addView(btnCancel)
        root.addView(btnRow)

        val scroll = ScrollView(context).apply { addView(root) }
        val dialog = AlertDialog.Builder(context)
            .setView(scroll)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        if (context !is Activity) {
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnLaunch.setOnClickListener {
            val profile = if (rbTwin.isChecked) "TWIN" else "PRIMARY"
            val mode = when {
                rb2.isChecked -> "DUAL"
                rbMulti.isChecked -> "MULTI"
                else -> "SINGLE"
            }
            val minD = (etMinDelay.text?.toString()?.toIntOrNull() ?: 15).coerceAtLeast(5)
            val maxD = (etMaxDelay.text?.toString()?.toIntOrNull() ?: 25).coerceAtLeast(minD)
            val setup = CampaignSetup(
                accountProfile = profile,
                brandEntity = etBrand.text?.toString()?.trim().orEmpty(),
                imageMode = mode,
                sequentialImageByImage = cbSequential.isChecked,
                caption = etCaption.text?.toString()?.trim().orEmpty(),
                delayMinSec = minD,
                delayMaxSec = maxD,
                categoryFilter = GroupCategoryEngine.normalizeCategory(etCategory.text?.toString())
            )
            dialog.dismiss()
            onConfirm(setup)
        }

        dialog.show()
    }
}
