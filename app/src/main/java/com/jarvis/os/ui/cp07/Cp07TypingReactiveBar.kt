package com.jarvis.os.ui.cp07

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.jarvis.os.OrganismHaptics

/**
 * Layer 0 local typing intent classifier (0 tokens, 0 API calls, Pure-JVM testable).
 */
enum class Cp07TypingIntent(
    val colorInt: Int,
    val arabicBadge: String,
    val targetModule: String
) {
    WHATSAPP_COMMERCE(0xFF22C55E.toInt(), "واتساب • عملاء", "WaCommerceController"),
    CURRENCY_SOURCING(0xFF818CF8.toInt(), "عملات • موردين", "CurrencyAndUnitParser"),
    REMINDER_SCHEDULE(0xFFF59E0B.toInt(), "تذكير • موعد", "SchedulerManager"),
    LOCAL_ACTION(0xFF38BDF8.toInt(), "تنفيذ محلي", "ActionEngine"),
    NEUTRAL(0xFF94A3B8.toInt(), "", "")
}

object Cp07TypingIntentClassifier {

    private val waKeywords = listOf(
        "واتساب", "واتس", "عميل", "عملاء", "حملة", "حملات", "زبون", "عطر", "عطور", "y-shop", "yshop", "whatsapp"
    )
    private val currencyKeywords = listOf(
        "سعر", "اسعار", "أسعار", "يوان", "دولار", "ريال", "مورد", "موردين", "صرف", "شحن", "الصين",
        "importo", "امبورتو", "إمبورتو", "cny", "rmb", "usd", "sar", "yer", "¥", "$"
    )
    private val reminderKeywords = listOf(
        "ذكّرني", "ذكرني", "تنبيه", "موعد", "تذكير", "منبه", "الساعة", "غدا", "غداً", "بكرة", "remind", "alarm"
    )
    private val localActionKeywords = listOf(
        "اتصل", "افتح", "شغّل", "شغل", "اطفئ", "أطفئ", "فعّل", "فعل", "ابحث", "ارسال", "أرسل", "call", "open"
    )

    fun classify(rawInput: String): Cp07TypingIntent {
        val text = rawInput.trim().lowercase()
        if (text.isEmpty()) return Cp07TypingIntent.NEUTRAL
        if (reminderKeywords.any { text.contains(it) }) return Cp07TypingIntent.REMINDER_SCHEDULE
        if (waKeywords.any { text.contains(it) }) return Cp07TypingIntent.WHATSAPP_COMMERCE
        if (currencyKeywords.any { text.contains(it) }) return Cp07TypingIntent.CURRENCY_SOURCING
        if (localActionKeywords.any { text.contains(it) }) return Cp07TypingIntent.LOCAL_ACTION
        return Cp07TypingIntent.NEUTRAL
    }
}

/**
 * Compact 22dp-24dp typing-reactive liquid pulse bar bound to IME visibility & EditText.
 * Automatically settles to 0 FPS after 420ms of typing idle and respects ANIMATOR_DURATION_SCALE == 0.
 */
class Cp07TypingReactiveBar(
    private val context: Context,
    private val commandInput: EditText,
    private val onIntentChipClick: (Cp07TypingIntent, String) -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var imeVisible = false
    private var currentIntent = Cp07TypingIntent.NEUTRAL

    private val pulseDotBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Cp07TypingIntent.NEUTRAL.colorInt)
    }

    private val badgeBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 12f * density
        setColor(Color.parseColor("#161E2E"))
        setStroke((1f * density).toInt(), Cp07TypingIntent.NEUTRAL.colorInt)
    }

    private val pulseDot = View(context).apply {
        background = pulseDotBg
    }

    private val intentBadge = TextView(context).apply {
        textSize = 11f
        setTextColor(Color.parseColor("#E2E8F0"))
        setPadding((10f * density).toInt(), (4f * density).toInt(), (10f * density).toInt(), (4f * density).toInt())
        background = badgeBg
        visibility = View.GONE
        setOnClickListener {
            if (currentIntent != Cp07TypingIntent.NEUTRAL) {
                OrganismHaptics.play(context, OrganismHaptics.Stage.TAB_CONFIRM, this)
                onIntentChipClick(currentIntent, commandInput.text?.toString().orEmpty())
            }
        }
    }

    val containerView: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setPadding((8f * density).toInt(), (4f * density).toInt(), (8f * density).toInt(), (4f * density).toInt())
        visibility = View.GONE

        val dotPx = (22f * density).toInt()
        addView(pulseDot, LinearLayout.LayoutParams(dotPx, dotPx).apply {
            marginEnd = (8f * density).toInt()
        })
        addView(intentBadge, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private val settleRunnable = Runnable {
        pulseDot.animate().cancel()
        pulseDot.scaleX = 1f
        pulseDot.scaleY = 1f
        pulseDot.alpha = 0.78f
    }

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            val raw = s?.toString().orEmpty()
            val intent = Cp07TypingIntentClassifier.classify(raw)
            applyIntent(intent)
            if (imeVisible && raw.isNotEmpty()) {
                triggerTypingPulse()
            }
        }
    }

    fun attachAboveCommandInput() {
        val directParent = commandInput.parent as? ViewGroup ?: return
        if (containerView.parent != null) return
        val isHorizontal = directParent is LinearLayout && directParent.orientation == LinearLayout.HORIZONTAL
        val anchor: View = if (isHorizontal && directParent.parent is ViewGroup) directParent else commandInput
        val targetParent = (anchor.parent as? ViewGroup) ?: return
        if (targetParent is android.widget.ScrollView) return
        val idx = targetParent.indexOfChild(anchor).coerceAtLeast(0)
        targetParent.addView(
            containerView,
            idx,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4f * density).toInt() }
        )
        commandInput.addTextChangedListener(watcher)
    }

    fun onImeVisibilityChanged(visible: Boolean) {
        imeVisible = visible
        containerView.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) {
            handler.removeCallbacks(settleRunnable)
            pulseDot.animate().cancel()
            pulseDot.scaleX = 1f
            pulseDot.scaleY = 1f
        } else {
            applyIntent(Cp07TypingIntentClassifier.classify(commandInput.text?.toString().orEmpty()))
        }
    }

    private fun applyIntent(intent: Cp07TypingIntent) {
        currentIntent = intent
        pulseDotBg.setColor(intent.colorInt)
        badgeBg.setStroke((1f * density).toInt(), intent.colorInt)
        if (intent == Cp07TypingIntent.NEUTRAL) {
            intentBadge.visibility = View.GONE
        } else {
            intentBadge.text = "● ${intent.arabicBadge}"
            intentBadge.setTextColor(intent.colorInt)
            intentBadge.visibility = View.VISIBLE
        }
    }

    private fun triggerTypingPulse() {
        handler.removeCallbacks(settleRunnable)
        if (OrganismHaptics.isReduceMotionEnabled(context)) {
            pulseDot.scaleX = 1f
            pulseDot.scaleY = 1f
            pulseDot.alpha = 1f
            return
        }
        pulseDot.animate().cancel()
        pulseDot.alpha = 1f
        pulseDot.animate()
            .scaleX(1.22f)
            .scaleY(1.22f)
            .setDuration(90L)
            .withEndAction {
                pulseDot.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(140L)
                    .start()
            }
            .start()
        // Auto-settle back to 0 FPS after 420ms of typing inactivity
        handler.postDelayed(settleRunnable, IDLE_SETTLE_MS)
    }

    fun release() {
        handler.removeCallbacks(settleRunnable)
        commandInput.removeTextChangedListener(watcher)
        pulseDot.animate().cancel()
        containerView.visibility = View.GONE
        (containerView.parent as? ViewGroup)?.removeView(containerView)
    }

    companion object {
        const val IDLE_SETTLE_MS = 420L
    }
}
