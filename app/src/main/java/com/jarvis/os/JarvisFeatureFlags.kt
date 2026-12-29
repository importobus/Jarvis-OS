package com.jarvis.os

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

enum class Cp07CoreMode { ON, STATIC_VECTOR, OFF_CLASSIC_NAV }

enum class FeatureFlagKey(val prefKey: String) {
    CP07_CORE_MODE("ff_cp07_core_mode"),
    TYPING_REACTIVE_BAR("ff_typing_reactive_bar"),
    NOW_CONTEXT_STRIP("ff_now_context_strip"),
    FLOATING_AI_CURSOR("ai_cursor_enabled"),          // Bridges existing SecureVault key
    DYNAMIC_ISLAND_MASTER("ff_island_master"),
    CAPSULE_WA_LEADS("ff_capsule_wa_leads"),
    CAPSULE_WA_PERSONAL("ff_capsule_wa_personal"),
    CAPSULE_IG_DM("ff_capsule_ig_dm"),
    CAPSULE_BANK_OTP("ff_capsule_bank_otp"),
    CLIPBOARD_PULSE("ff_clipboard_pulse"),
    BATTERY_CARE_REMINDERS("ff_battery_care_reminders"),
    ROUTINE_REMINDERS("ff_routine_reminders"),
    PHONE_STATE_AUTO_ADAPT("ff_phone_state_adapt"),
    DRIVING_AUTO_PROMPT("ff_driving_bt_prompt"),
    DRIVING_TTS("ff_driving_tts"),
    DRIVING_AUTO_REPLY("ff_driving_auto_reply"),
    ZERO_GPU_OVERRIDE("ff_zero_gpu_override"),
    QUIET_HOURS_MUTE("quiet_enabled"),                // Bridges existing SecureVault key
    OFFLINE_EMERGENCY_LLM("ff_offline_emergency_llm"),
    OFFLINE_ASSISTANT_MODE("ff_offline_assistant_mode")
}

data class FeatureFlagsSnapshot(
    val cp07CoreMode: Cp07CoreMode = Cp07CoreMode.OFF_CLASSIC_NAV,
    val typingReactiveBar: Boolean = true,
    val nowContextStrip: Boolean = false,
    val floatingAiCursor: Boolean = true,
    val dynamicIslandMaster: Boolean = true,
    val capsuleWaBusinessLeads: Boolean = true,
    val capsuleInstagramDm: Boolean = true,
    val capsuleBankOtp: Boolean = true,
    val clipboardCurrencyPulse: Boolean = true,
    val batteryCareReminders: Boolean = true,
    val routineReminders: Boolean = true,
    val phoneStateAutoAdapt: Boolean = true,
    val drivingModeAutoPrompt: Boolean = true,
    val drivingTtsAnnouncements: Boolean = true,
    val drivingAutoReply: Boolean = false,            // STRICT SAFETY DEFAULT: OFF
    val zeroGpuModeOverride: Boolean = false,
    val quietHoursMute: Boolean = true,
    val offlineEmergencyLlm: Boolean = true,
    val capsuleWaPersonal: Boolean = false,
    val offlineAssistantMode: Boolean = true
) {
    fun effectiveCp07Mode(systemReduceMotion: Boolean, powerSaveMode: Boolean): Cp07CoreMode =
        when {
            cp07CoreMode == Cp07CoreMode.OFF_CLASSIC_NAV -> Cp07CoreMode.OFF_CLASSIC_NAV
            zeroGpuModeOverride || systemReduceMotion || powerSaveMode -> Cp07CoreMode.STATIC_VECTOR
            else -> cp07CoreMode
        }

    fun isChannelEnabled(channel: AppAwareIslandRouter.Channel): Boolean {
        if (!dynamicIslandMaster) return false
        return when (channel) {
            AppAwareIslandRouter.Channel.WHATSAPP_BUSINESS -> capsuleWaBusinessLeads
            AppAwareIslandRouter.Channel.WHATSAPP_PERSONAL -> capsuleWaPersonal
            AppAwareIslandRouter.Channel.INSTAGRAM_DM -> capsuleInstagramDm
            AppAwareIslandRouter.Channel.OTP_SMS -> capsuleBankOtp
        }
    }

    fun isClipboardPulseEnabled(): Boolean = dynamicIslandMaster && clipboardCurrencyPulse
}

/**
 * Single source of truth for runtime modular feature toggles across JARVIS OS v2.5.0.
 * Zero new dependencies; bridges existing SecureVault keys without duplication.
 */
object JarvisFeatureFlags {
    private const val PREFS_NAME = "jarvis_ai_config"
    private val state = AtomicReference(FeatureFlagsSnapshot())
    private val listeners = CopyOnWriteArrayList<(FeatureFlagKey, FeatureFlagsSnapshot) -> Unit>()

    @Volatile private var loaded = false

    fun current(): FeatureFlagsSnapshot = state.get()

    fun load(context: Context): FeatureFlagsSnapshot {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMode = sp.getString(FeatureFlagKey.CP07_CORE_MODE.prefKey, Cp07CoreMode.OFF_CLASSIC_NAV.name)
        val mode = runCatching { Cp07CoreMode.valueOf(rawMode ?: Cp07CoreMode.OFF_CLASSIC_NAV.name) }
            .getOrDefault(Cp07CoreMode.OFF_CLASSIC_NAV)
        val snap = FeatureFlagsSnapshot(
            cp07CoreMode = mode,
            typingReactiveBar = sp.getBoolean(FeatureFlagKey.TYPING_REACTIVE_BAR.prefKey, true),
            nowContextStrip = sp.getBoolean(FeatureFlagKey.NOW_CONTEXT_STRIP.prefKey, false),
            floatingAiCursor = sp.getBoolean(FeatureFlagKey.FLOATING_AI_CURSOR.prefKey, true),
            dynamicIslandMaster = sp.getBoolean(FeatureFlagKey.DYNAMIC_ISLAND_MASTER.prefKey, true),
            capsuleWaBusinessLeads = sp.getBoolean(FeatureFlagKey.CAPSULE_WA_LEADS.prefKey, true),
            capsuleInstagramDm = sp.getBoolean(FeatureFlagKey.CAPSULE_IG_DM.prefKey, true),
            capsuleBankOtp = sp.getBoolean(FeatureFlagKey.CAPSULE_BANK_OTP.prefKey, true),
            clipboardCurrencyPulse = sp.getBoolean(FeatureFlagKey.CLIPBOARD_PULSE.prefKey, true),
            batteryCareReminders = sp.getBoolean(FeatureFlagKey.BATTERY_CARE_REMINDERS.prefKey, true),
            routineReminders = sp.getBoolean(FeatureFlagKey.ROUTINE_REMINDERS.prefKey, true),
            phoneStateAutoAdapt = sp.getBoolean(FeatureFlagKey.PHONE_STATE_AUTO_ADAPT.prefKey, true),
            drivingModeAutoPrompt = sp.getBoolean(FeatureFlagKey.DRIVING_AUTO_PROMPT.prefKey, true),
            drivingTtsAnnouncements = sp.getBoolean(FeatureFlagKey.DRIVING_TTS.prefKey, true),
            drivingAutoReply = sp.getBoolean(FeatureFlagKey.DRIVING_AUTO_REPLY.prefKey, false),
            zeroGpuModeOverride = sp.getBoolean(FeatureFlagKey.ZERO_GPU_OVERRIDE.prefKey, false),
            quietHoursMute = sp.getBoolean(FeatureFlagKey.QUIET_HOURS_MUTE.prefKey, true),
            offlineEmergencyLlm = sp.getBoolean(FeatureFlagKey.OFFLINE_EMERGENCY_LLM.prefKey, true),
            capsuleWaPersonal = sp.getBoolean(FeatureFlagKey.CAPSULE_WA_PERSONAL.prefKey, false),
            offlineAssistantMode = sp.getBoolean(FeatureFlagKey.OFFLINE_ASSISTANT_MODE.prefKey, true)
        )
        state.set(snap)
        loaded = true
        return snap
    }

    fun ensureLoaded(context: Context): FeatureFlagsSnapshot =
        if (loaded) state.get() else load(context)

    fun setBoolean(context: Context, key: FeatureFlagKey, enabled: Boolean) {
        if (key == FeatureFlagKey.CP07_CORE_MODE) return
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(key.prefKey, enabled).apply()
        val next = applyBooleanInMemory(key, enabled)
        notify(key, next)
    }

    fun setCp07CoreMode(context: Context, mode: Cp07CoreMode) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(FeatureFlagKey.CP07_CORE_MODE.prefKey, mode.name).apply()
        val next = state.updateAndGet { it.copy(cp07CoreMode = mode) }
        notify(FeatureFlagKey.CP07_CORE_MODE, next)
    }

    fun resetDefaults(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val def = FeatureFlagsSnapshot()
        sp.edit()
            .putString(FeatureFlagKey.CP07_CORE_MODE.prefKey, def.cp07CoreMode.name)
            .putBoolean(FeatureFlagKey.TYPING_REACTIVE_BAR.prefKey, def.typingReactiveBar)
            .putBoolean(FeatureFlagKey.NOW_CONTEXT_STRIP.prefKey, def.nowContextStrip)
            .putBoolean(FeatureFlagKey.FLOATING_AI_CURSOR.prefKey, def.floatingAiCursor)
            .putBoolean(FeatureFlagKey.DYNAMIC_ISLAND_MASTER.prefKey, def.dynamicIslandMaster)
            .putBoolean(FeatureFlagKey.CAPSULE_WA_LEADS.prefKey, def.capsuleWaBusinessLeads)
            .putBoolean(FeatureFlagKey.CAPSULE_WA_PERSONAL.prefKey, def.capsuleWaPersonal)
            .putBoolean(FeatureFlagKey.CAPSULE_IG_DM.prefKey, def.capsuleInstagramDm)
            .putBoolean(FeatureFlagKey.CAPSULE_BANK_OTP.prefKey, def.capsuleBankOtp)
            .putBoolean(FeatureFlagKey.CLIPBOARD_PULSE.prefKey, def.clipboardCurrencyPulse)
            .putBoolean(FeatureFlagKey.BATTERY_CARE_REMINDERS.prefKey, def.batteryCareReminders)
            .putBoolean(FeatureFlagKey.ROUTINE_REMINDERS.prefKey, def.routineReminders)
            .putBoolean(FeatureFlagKey.PHONE_STATE_AUTO_ADAPT.prefKey, def.phoneStateAutoAdapt)
            .putBoolean(FeatureFlagKey.DRIVING_AUTO_PROMPT.prefKey, def.drivingModeAutoPrompt)
            .putBoolean(FeatureFlagKey.DRIVING_TTS.prefKey, def.drivingTtsAnnouncements)
            .putBoolean(FeatureFlagKey.DRIVING_AUTO_REPLY.prefKey, def.drivingAutoReply)
            .putBoolean(FeatureFlagKey.ZERO_GPU_OVERRIDE.prefKey, def.zeroGpuModeOverride)
            .putBoolean(FeatureFlagKey.QUIET_HOURS_MUTE.prefKey, def.quietHoursMute)
            .putBoolean(FeatureFlagKey.OFFLINE_EMERGENCY_LLM.prefKey, def.offlineEmergencyLlm)
            .putBoolean(FeatureFlagKey.OFFLINE_ASSISTANT_MODE.prefKey, def.offlineAssistantMode)
            .apply()
        state.set(def)
        notify(FeatureFlagKey.CP07_CORE_MODE, def)
    }

    fun addListener(listener: (FeatureFlagKey, FeatureFlagsSnapshot) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (FeatureFlagKey, FeatureFlagsSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    internal fun setSnapshotForTesting(snap: FeatureFlagsSnapshot) {
        state.set(snap)
        loaded = true
    }

    internal fun resetForTesting() {
        state.set(FeatureFlagsSnapshot())
        listeners.clear()
        loaded = false
    }

    internal fun applyBooleanInMemory(key: FeatureFlagKey, v: Boolean): FeatureFlagsSnapshot =
        state.updateAndGet { s ->
            when (key) {
                FeatureFlagKey.TYPING_REACTIVE_BAR -> s.copy(typingReactiveBar = v)
                FeatureFlagKey.NOW_CONTEXT_STRIP -> s.copy(nowContextStrip = v)
                FeatureFlagKey.FLOATING_AI_CURSOR -> s.copy(floatingAiCursor = v)
                FeatureFlagKey.DYNAMIC_ISLAND_MASTER -> s.copy(dynamicIslandMaster = v)
                FeatureFlagKey.CAPSULE_WA_LEADS -> s.copy(capsuleWaBusinessLeads = v)
                FeatureFlagKey.CAPSULE_WA_PERSONAL -> s.copy(capsuleWaPersonal = v)
                FeatureFlagKey.CAPSULE_IG_DM -> s.copy(capsuleInstagramDm = v)
                FeatureFlagKey.CAPSULE_BANK_OTP -> s.copy(capsuleBankOtp = v)
                FeatureFlagKey.CLIPBOARD_PULSE -> s.copy(clipboardCurrencyPulse = v)
                FeatureFlagKey.BATTERY_CARE_REMINDERS -> s.copy(batteryCareReminders = v)
                FeatureFlagKey.ROUTINE_REMINDERS -> s.copy(routineReminders = v)
                FeatureFlagKey.PHONE_STATE_AUTO_ADAPT -> s.copy(phoneStateAutoAdapt = v)
                FeatureFlagKey.DRIVING_AUTO_PROMPT -> s.copy(drivingModeAutoPrompt = v)
                FeatureFlagKey.DRIVING_TTS -> s.copy(drivingTtsAnnouncements = v)
                FeatureFlagKey.OFFLINE_EMERGENCY_LLM -> s.copy(offlineEmergencyLlm = v)
                FeatureFlagKey.OFFLINE_ASSISTANT_MODE -> s.copy(offlineAssistantMode = v)
                FeatureFlagKey.DRIVING_AUTO_REPLY -> s.copy(drivingAutoReply = v)
                FeatureFlagKey.ZERO_GPU_OVERRIDE -> s.copy(zeroGpuModeOverride = v)
                FeatureFlagKey.QUIET_HOURS_MUTE -> s.copy(quietHoursMute = v)
                FeatureFlagKey.CP07_CORE_MODE -> s
            }
        }

    private fun notify(key: FeatureFlagKey, snap: FeatureFlagsSnapshot) {
        for (l in listeners) {
            try {
                l(key, snap)
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Programmatic Obsidian Dark collapsible Feature Toggles Hub injected at top of panelSysMain
     * (preserves 136/136 R.id.* with zero XML deletions).
     */
    fun attachFeatureTogglesCard(context: Context, hostPanel: ViewGroup): View? {
        val targetContainer: ViewGroup = if (hostPanel is android.widget.ScrollView) {
            (hostPanel.getChildAt(0) as? ViewGroup) ?: return null
        } else {
            hostPanel
        }
        if (targetContainer.findViewWithTag<View>("jarvis_feature_toggles_hub") != null) return null
        val snap = ensureLoaded(context)
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(context).apply {
            tag = "jarvis_feature_toggles_hub"
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161E2E"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1).coerceAtLeast(1), Color.parseColor("#232F46"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        val titleTv = TextView(context).apply {
            text = "وحدات جارفيس (تشغيل / إيقاف مرن)"
            textSize = 15f
            setTextColor(Color.parseColor("#F1F5F9"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val chevronTv = TextView(context).apply {
            text = "عرض ▾"
            textSize = 13f
            setTextColor(Color.parseColor("#38BDF8"))
        }
        headerRow.addView(titleTv)
        headerRow.addView(chevronTv)
        card.addView(headerRow)

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }

        // CP07 3-way mode selector pill row
        val cp07Row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(0, dp(4), 0, dp(8))
        }
        val cp07Label = TextView(context).apply {
            text = "نواة CP07 السائلة"
            textSize = 14f
            setTextColor(Color.parseColor("#F1F5F9"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cp07CycleBtn = TextView(context).apply {
            fun labelFor(m: Cp07CoreMode) = when (m) {
                Cp07CoreMode.ON -> "مفعّلة (سائلة)"
                Cp07CoreMode.STATIC_VECTOR -> "ثابتة (0% GPU)"
                Cp07CoreMode.OFF_CLASSIC_NAV -> "شريط كلاسيكي"
            }
            text = labelFor(snap.cp07CoreMode)
            textSize = 13f
            setTextColor(Color.parseColor("#06101B"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minimumHeight = dp(40)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#38BDF8"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                val cur = current().cp07CoreMode
                val next = when (cur) {
                    Cp07CoreMode.ON -> Cp07CoreMode.STATIC_VECTOR
                    Cp07CoreMode.STATIC_VECTOR -> Cp07CoreMode.OFF_CLASSIC_NAV
                    Cp07CoreMode.OFF_CLASSIC_NAV -> Cp07CoreMode.ON
                }
                setCp07CoreMode(context, next)
                text = labelFor(next)
            }
        }
        cp07Row.addView(cp07Label)
        cp07Row.addView(cp07CycleBtn)
        body.addView(cp07Row)

        fun addToggle(label: String, subtitle: String, key: FeatureFlagKey, initial: Boolean) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(0, dp(4), 0, dp(4))
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = label
                textSize = 14f
                setTextColor(Color.parseColor("#F1F5F9"))
            })
            textCol.addView(TextView(context).apply {
                text = subtitle
                textSize = 12f
                setTextColor(Color.parseColor("#8FA0B8"))
            })
            val sw = SwitchCompat(context).apply {
                isChecked = initial
                minimumWidth = dp(48)
                minimumHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    setBoolean(context, key, checked)
                }
            }
            row.addView(textCol)
            row.addView(sw)
            body.addView(row)
        }

        addToggle("المساعد الأوفلاين (افتراضي)", "الذاكرة والمهام محليًا؛ لا سحابة إلا بطلب صريح «سحابي:»", FeatureFlagKey.OFFLINE_ASSISTANT_MODE, snap.offlineAssistantMode)
        addToggle("الجزيرة الديناميكية (رئيسي)", "إظهار الكبسولات السائلة أعلى الشاشة", FeatureFlagKey.DYNAMIC_ISLAND_MASTER, snap.dynamicIslandMaster)
        addToggle("كبسولة عملاء واتساب أعمال", "كشف نية الشراء وحفظ الصفقات السريع", FeatureFlagKey.CAPSULE_WA_LEADS, snap.capsuleWaBusinessLeads)
        addToggle("كبسولة واتساب العادي", "اختياري • فتح الرسالة فقط دون الرد التلقائي أو حفظ صفقات", FeatureFlagKey.CAPSULE_WA_PERSONAL, snap.capsuleWaPersonal)
        addToggle("كبسولة خاص إنستقرام فقط", "تجاهل الإعجابات والمتابعات تلقائياً", FeatureFlagKey.CAPSULE_IG_DM, snap.capsuleInstagramDm)
        addToggle("كبسولة أكواد التحقق OTP", "نسخ بلمسة واحدة وإخفاء بعد 8 ثوانٍ", FeatureFlagKey.CAPSULE_BANK_OTP, snap.capsuleBankOtp)
        addToggle("الحافظة الذكية للعملات", "تحويل اليوان/الدولار للريال فور النسخ", FeatureFlagKey.CLIPBOARD_PULSE, snap.clipboardCurrencyPulse)
        addToggle("شريط الكتابة التفاعلي", "نبضة النية المحلية فوق لوحة المفاتيح", FeatureFlagKey.TYPING_REACTIVE_BAR, snap.typingReactiveBar)
        addToggle("شريط اللحظة الحالية", "عرض حالة الجهاز والحملات في الرئيسية", FeatureFlagKey.NOW_CONTEXT_STRIP, snap.nowContextStrip)
        addToggle("تذكيرات عناية البطارية والحرارة", "تنبيه 20%، فصل الشاحن 85%، حرارة 42.5°C", FeatureFlagKey.BATTERY_CARE_REMINDERS, snap.batteryCareReminders)
        addToggle("التذكيرات الشخصية والروتينية", "الماء، الدراسة، متابعات Y-SHOP وIMPORTO", FeatureFlagKey.ROUTINE_REMINDERS, snap.routineReminders)
        addToggle("التفاعل التلقائي مع وضع الجوال", "التكيّف مع الصامت، الألعاب، المكالمات، الشحن", FeatureFlagKey.PHONE_STATE_AUTO_ADAPT, snap.phoneStateAutoAdapt)
        addToggle("نطق الإشعارات أثناء القيادة", "قراءة الرسائل والمكالمات صوتياً بدون لمس", FeatureFlagKey.DRIVING_TTS, snap.drivingTtsAnnouncements)
        addToggle("الرد التلقائي أثناء القيادة (سيارة)", "مُغلق افتراضياً — فردي 1:1 فقط بدون مجموعات", FeatureFlagKey.DRIVING_AUTO_REPLY, snap.drivingAutoReply)
        addToggle("فرض وضع 0% GPU", "أقصى توفير للبطارية بتعطيل حركة OpenGL", FeatureFlagKey.ZERO_GPU_OVERRIDE, snap.zeroGpuModeOverride)

        card.addView(body)
        headerRow.setOnClickListener {
            val open = body.visibility == View.VISIBLE
            body.visibility = if (open) View.GONE else View.VISIBLE
            chevronTv.text = if (open) "عرض ▾" else "إخفاء ▴"
        }

        if (targetContainer !is android.widget.ScrollView) {
            targetContainer.addView(card, 0)
        }
        return card
    }
}
