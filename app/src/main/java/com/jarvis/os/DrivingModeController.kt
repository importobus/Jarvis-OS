package com.jarvis.os

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import jarvis.core.TextNorm
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class DrivingVoiceCommand {
    NONE,
    ACTIVATE_CAR,
    ACTIVATE_BIKE,
    DEACTIVATE,
    BIKE_QUICK_STATUS,
    READ_UNREAD
}

data class DrivingState(
    val profile: DrivingProfile = DrivingProfile.OFF,
    val sessionId: Long = 0L,
    val startedAtMs: Long = 0L,
    val keepScreenOnAllowed: Boolean = true,
    val earpieceConnected: Boolean = false
)

/**
 * Pure-JVM Driving Mode policy core (Car Mode & Bicycle/Motorcycle Mode).
 * Enforces zero distraction, strict 1:1-only auto-reply (never groups/broadcasts/OTPs),
 * 1-reply-per-sender session dedup, 3-minute repeated urgent call detection, and dashboard sun thermal hysteresis.
 */
object DrivingModePolicy {
    const val CAR_SCREEN_TEMP_OFF_C = 43.0f
    const val CAR_SCREEN_TEMP_ON_C = 40.5f
    const val REPEATED_CALL_WINDOW_MS = 180_000L
    const val DEFAULT_CAR_AUTO_REPLY = "أنا أسوق حالياً، سأتصل بك أو أرد عليك فور توقفي."
    const val DEFAULT_BIKE_QUICK_STATUS = "أنا على السيكل حالياً، سأرد عليك فور توقفي."

    private val BROADCAST_OR_GROUP_HINTS = listOf(
        "قائمة بث", "broadcast", "قروب", "مجموعة", "group"
    )

    fun parseLayer0ArabicCommand(raw: String): DrivingVoiceCommand {
        val norm = TextNorm.key(raw)
        if (norm.isBlank()) return DrivingVoiceCommand.NONE
        return when {
            norm.contains("اوقف وضع القياد") || norm.contains("ايقاف وضع القياد") ||
                norm.contains("خروج من وضع القياد") || norm.contains("اقفل وضع القياد") ||
                norm.contains("stop driving") -> DrivingVoiceCommand.DEACTIVATE
            norm.contains("وضع السيار") || norm.contains("فعل السيار") ||
                norm.contains("وضع القياد") || norm.contains("car mode") -> DrivingVoiceCommand.ACTIVATE_CAR
            norm.contains("وضع السيكل") || norm.contains("وضع الدراج") ||
                norm.contains("فعل السيكل") || norm.contains("bike mode") -> DrivingVoiceCommand.ACTIVATE_BIKE
            norm.contains("انا على السيكل") || norm.contains("انا ع السيكل") ||
                norm.contains("رد انا على السيكل") -> DrivingVoiceCommand.BIKE_QUICK_STATUS
            norm.contains("اقرا الرسائل") || norm.contains("اقراء الرسائل") -> DrivingVoiceCommand.READ_UNREAD
            else -> DrivingVoiceCommand.NONE
        }
    }

    fun shouldKeepCarScreenOn(
        profile: DrivingProfile,
        tempC: Float,
        currentlyOn: Boolean,
        lowVoltageLatched: Boolean
    ): Boolean {
        if (profile != DrivingProfile.CAR || lowVoltageLatched) return false
        return if (currentlyOn) tempC < CAR_SCREEN_TEMP_OFF_C else tempC <= CAR_SCREEN_TEMP_ON_C
    }

    fun shouldShowIslandCapsule(profile: DrivingProfile, channel: AppAwareIslandRouter.Channel): Boolean {
        return when (profile) {
            DrivingProfile.OFF -> true
            DrivingProfile.BIKE -> false
            DrivingProfile.CAR -> false // Suppresses IG DM, WA leads, OTP popups & clipboard during Car driving
        }
    }

    fun shouldAllowAutoReply(
        profile: DrivingProfile,
        autoReplyEnabled: Boolean,
        isGroup: Boolean,
        isBroadcast: Boolean,
        hasMultipleSenders: Boolean,
        isOtpOrSecret: Boolean,
        isAmbiguousTwin: Boolean,
        senderName: String,
        sessionKey: String,
        repliedSenders: MutableMap<String, Long>,
        nowMs: Long
    ): Boolean {
        if (profile != DrivingProfile.CAR || !autoReplyEnabled) return false
        if (isGroup || isBroadcast || hasMultipleSenders || isOtpOrSecret || isAmbiguousTwin) return false
        val low = senderName.lowercase(Locale.ROOT)
        if (low.isBlank() || BROADCAST_OR_GROUP_HINTS.any { low.contains(it) }) return false
        if (repliedSenders.containsKey(sessionKey)) return false
        repliedSenders[sessionKey] = nowMs
        return true
    }

    fun recordAndCheckRepeatedUrgentCall(
        callerKey: String,
        nowMs: Long,
        ringBuffer: MutableMap<String, ArrayDeque<Long>>
    ): Boolean {
        val key = callerKey.trim().lowercase(Locale.ROOT).ifBlank { "unknown_caller" }
        val q = ringBuffer.getOrPut(key) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && (nowMs - q.first()) > REPEATED_CALL_WINDOW_MS) {
                q.removeFirst()
            }
            q.addLast(nowMs)
            return q.size >= 2
        }
    }

    fun shouldAnnounceInBikeMode(
        isVipContact: Boolean,
        isRepeatedUrgentCall: Boolean,
        isCriticalBattery: Boolean,
        earpieceConnected: Boolean
    ): Boolean {
        if (!earpieceConnected) return false // Never leak private announcements onto loud speaker mid-ride
        return isVipContact || isRepeatedUrgentCall || isCriticalBattery
    }
}

/**
 * Android Driving Mode Controller supporting Car Mode (giant >=64dp Obsidian HUD)
 * and Bicycle/Motorcycle Mode (eyes-free audio-first + earpiece disconnect protection).
 */
object DrivingModeController {
    private val sessionSeq = AtomicLong(1L)
    private val stateRef = AtomicReference(DrivingState())
    private val listeners = CopyOnWriteArrayList<(DrivingState) -> Unit>()
    private val repliedSenders = ConcurrentHashMap<String, Long>()
    private val callRingBuffer = ConcurrentHashMap<String, ArrayDeque<Long>>()

    @Volatile private var activeHudDialog: BottomSheetDialog? = null

    fun currentState(): DrivingState = stateRef.get()
    fun currentProfile(): DrivingProfile = stateRef.get().profile
    fun isActive(): Boolean = stateRef.get().profile != DrivingProfile.OFF

    fun addListener(listener: (DrivingState) -> Unit) = listeners.addIfAbsent(listener)
    fun removeListener(listener: (DrivingState) -> Unit) = listeners.remove(listener)

    fun start(context: Context, profile: DrivingProfile) {
        if (profile == DrivingProfile.OFF) {
            stop(context, "manual_off")
            return
        }
        val appCtx = context.applicationContext
        val sid = sessionSeq.incrementAndGet()
        repliedSenders.clear()
        callRingBuffer.clear()

        val earpiece = VoiceOutputManager.isHeadsetConnected(appCtx)
        val snap = DrivingState(
            profile = profile,
            sessionId = sid,
            startedAtMs = System.currentTimeMillis(),
            keepScreenOnAllowed = profile == DrivingProfile.CAR,
            earpieceConnected = earpiece
        )
        stateRef.set(snap)
        DeviceContextMonitor.setDrivingProfile(profile)

        // Register kill-switch teardown hook so 0ms Volume-Down double-press exits Driving Mode cleanly
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.SKYDIVE_PILL) {
            if (isActive()) stop(appCtx, "kill_switch")
        }

        if (profile == DrivingProfile.BIKE) {
            // Eyes-free: hide visual overlays immediately
            JarvisDynamicIslandOverlay.hide()
            if (earpiece && JarvisFeatureFlags.ensureLoaded(appCtx).drivingTtsAnnouncements) {
                VoiceOutputManager.speakAlways(appCtx, "تم تفعيل وضع السيكل. سأنطق فقط مكالمات ورسائل المهمين والطوارئ.")
            } else {
                Toast.makeText(appCtx, "وضع السيكل مفعّل (وصّل سماعة للنطق الصوتي)", Toast.LENGTH_SHORT).show()
            }
        } else {
            JarvisDynamicIslandOverlay.hide()
            if (JarvisFeatureFlags.ensureLoaded(appCtx).drivingTtsAnnouncements) {
                VoiceOutputManager.speakAlways(appCtx, "تم تفعيل وضع السيارة. القيادة الآمنة أولاً.")
            }
        }

        notifyListeners(snap)
    }

    fun stop(context: Context, reason: String = "manual") {
        val prev = stateRef.get()
        if (prev.profile == DrivingProfile.OFF) return
        val appCtx = context.applicationContext
        repliedSenders.clear()
        callRingBuffer.clear()
        val off = DrivingState(profile = DrivingProfile.OFF)
        stateRef.set(off)
        DeviceContextMonitor.setDrivingProfile(DrivingProfile.OFF)
        runCatching { activeHudDialog?.dismiss() }
        activeHudDialog = null
        clearCommunicationDeviceSafe(appCtx)
        if (reason != "kill_switch" && JarvisFeatureFlags.ensureLoaded(appCtx).drivingTtsAnnouncements) {
            VoiceOutputManager.speakIfHeadset(appCtx, "تم إيقاف وضع القيادة.")
        }
        notifyListeners(off)
    }

    fun onAudioRouteChanged(context: Context, route: AudioOutputRoute, addedDevices: Array<out AudioDeviceInfo>?) {
        val cur = stateRef.get()
        val earpieceNow = route != AudioOutputRoute.SPEAKER
        if (cur.profile == DrivingProfile.BIKE && cur.earpieceConnected && !earpieceNow) {
            // Earpiece disconnected mid-ride: cut TTS immediately to prevent speaker leak
            VoiceOutputManager.stop()
            clearCommunicationDeviceSafe(context.applicationContext)
        }
        if (cur.earpieceConnected != earpieceNow) {
            val updated = cur.copy(earpieceConnected = earpieceNow)
            stateRef.set(updated)
            notifyListeners(updated)
        }

        // Non-intrusive BT Car suggestion banner (never forces activation automatically)
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        if (cur.profile == DrivingProfile.OFF &&
            flags.drivingModeAutoPrompt &&
            flags.dynamicIslandMaster &&
            route == AudioOutputRoute.BT_CAR &&
            addedDevices != null && addedDevices.isNotEmpty()
        ) {
            JarvisDynamicIslandOverlay.showAppAwareCapsule(
                context = context,
                title = "اتصلت ببلوتوث السيارة",
                subtitle = "هل تريد تفعيل وضع السيارة؟",
                accentColor = Color.parseColor("#38BDF8"),
                actionLabel = "تفعيل",
                autoHideMs = 7_000L,
                pendingIntent = null,
                onAction = { start(context, DrivingProfile.CAR) }
            )
        }
    }

    fun handleIncomingNotification(
        context: Context,
        pkg: String,
        sender: String,
        text: String,
        isGroup: Boolean,
        isCallNotification: Boolean
    ) {
        val st = stateRef.get()
        if (st.profile == DrivingProfile.OFF) return
        if (CallStateObserver.isInCall()) return
        val flags = JarvisFeatureFlags.ensureLoaded(context)
        val isOtp = AppAwareIslandRouter.extractOtpCode("", text) != null
        if (isOtp) return // Never speak or auto-reply to bank OTPs

        val isVip = runCatching {
            val normSender = TextNorm.key(sender)
            JarvisDb.getInstance(context).getAllVipContacts().any {
                TextNorm.key(it.displayNameRaw) == normSender || it.phone.endsWith(normSender.takeLast(7))
            }
        }.getOrDefault(false)

        if (st.profile == DrivingProfile.BIKE) {
            val repeated = if (isCallNotification) {
                DrivingModePolicy.recordAndCheckRepeatedUrgentCall(sender, System.currentTimeMillis(), callRingBuffer)
            } else false
            if (DrivingModePolicy.shouldAnnounceInBikeMode(isVip, repeated, false, st.earpieceConnected) &&
                flags.drivingTtsAnnouncements
            ) {
                val msg = if (repeated) "مكالمة متكررة عاجلة من $sender" else "رسالة مهمة من $sender: ${text.take(90)}"
                VoiceOutputManager.speakAlways(context, msg)
            }
            return
        }

        // CAR mode: hands-free TTS readout + optional 1:1-only safe auto-reply
        if (flags.drivingTtsAnnouncements && !isGroup) {
            val prefix = if (isCallNotification) "مكالمة من" else "رسالة من"
            VoiceOutputManager.speakAlways(context, "$prefix $sender. ${text.take(110)}")
        }
        val sessionKey = "${st.sessionId}|$pkg|${TextNorm.key(sender)}"
        val allowAutoReply = DrivingModePolicy.shouldAllowAutoReply(
            profile = st.profile,
            autoReplyEnabled = flags.drivingAutoReply,
            isGroup = isGroup,
            isBroadcast = false,
            hasMultipleSenders = false,
            isOtpOrSecret = isOtp,
            isAmbiguousTwin = false,
            senderName = sender,
            sessionKey = sessionKey,
            repliedSenders = repliedSenders,
            nowMs = System.currentTimeMillis()
        )
        if (allowAutoReply) {
            JarvisExecutors.uiDb.execute {
                runCatching {
                    JarvisNotificationService.replySilently(
                        context = context,
                        targetQuery = sender,
                        messageText = DrivingModePolicy.DEFAULT_CAR_AUTO_REPLY
                    )
                }
            }
        }
    }

    /**
     * Giant >= 64dp touch-target Obsidian HUD Sheet for Car Mode & Bike Mode launcher/control.
     */
    fun showDrivingHudSheet(context: Context, onVoiceTap: () -> Unit) {
        runCatching { activeHudDialog?.dismiss() }
        val dialog = BottomSheetDialog(context)
        activeHudDialog = dialog
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(18), dp(20), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0B0F17"))
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), Color.parseColor("#2E3E5C"))
            }
        }

        val cur = currentProfile()
        val titleTv = TextView(context).apply {
            text = when (cur) {
                DrivingProfile.CAR -> "وضع السيارة نشط"
                DrivingProfile.BIKE -> "وضع السيكل نشط (صوت فقط)"
                DrivingProfile.OFF -> "اختر وضع القيادة الآمن"
            }
            textSize = 20f
            setTextColor(Color.parseColor("#F1F5F9"))
            setPadding(0, 0, 0, dp(6))
        }
        val subTv = TextView(context).apply {
            text = "أزرار عملاقة بدون تشتيت — الضغط المزدوج على خفض الصوت يوقف كل شيء فوراً."
            textSize = 13f
            setTextColor(Color.parseColor("#8FA0B8"))
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(titleTv)
        root.addView(subTv)

        fun giantButton(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 17f
                gravity = Gravity.CENTER
                minimumHeight = dp(68)
                setTextColor(Color.parseColor(fgHex))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(bgHex))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.parseColor("#2E3E5C"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
                setOnClickListener { onClick() }
            }

        if (cur == DrivingProfile.OFF) {
            root.addView(giantButton("تفعيل وضع السيارة (شاشة قيادة + صوت)", "#38BDF8", "#06101B") {
                start(context, DrivingProfile.CAR)
                dialog.dismiss()
                showDrivingHudSheet(context, onVoiceTap)
            })
            root.addView(giantButton("تفعيل وضع السيكل / الدراجة (صوت فقط عبر السماعة)", "#22C55E", "#06101B") {
                start(context, DrivingProfile.BIKE)
                dialog.dismiss()
            })
        } else {
            // Respect dashboard thermal hysteresis for keep-screen-on in Car Mode
            val tempC = DeviceContextMonitor.currentSnapshot().batteryTempC
            if (DrivingModePolicy.shouldKeepCarScreenOn(cur, tempC, true, false)) {
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            root.addView(giantButton("تكلم مع جارفيس (أمر صوتي)", "#38BDF8", "#06101B") {
                dialog.dismiss()
                onVoiceTap()
            })
            root.addView(giantButton("اقرأ آخر الرسائل غير المقروءة", "#1E293B", "#F1F5F9") {
                JarvisExecutors.uiDb.execute {
                    val unread = runCatching { JarvisDb.getInstance(context).getUnhandledInbox(null, 3) }.getOrDefault(emptyList())
                    val speech = if (unread.isEmpty()) {
                        "لا توجد رسائل جديدة غير مقروءة."
                    } else {
                        unread.joinToString(". ") { "من ${it.senderRaw}: ${it.text.take(80)}" }
                    }
                    VoiceOutputManager.speakAlways(context, speech)
                }
            })
            root.addView(giantButton("اتصال سريع بأول جهة VIP", "#1E293B", "#22C55E") {
                JarvisExecutors.uiDb.execute {
                    val vip = runCatching { JarvisDb.getInstance(context).getAllVipContacts().firstOrNull() }.getOrNull()
                    if (vip != null) {
                        DualSimCallManager.placeCall(context, vip.phone, null)
                    } else {
                        VoiceOutputManager.speakAlways(context, "لم تضف جهة طوارئ أو VIP بعد.")
                    }
                }
            })
            root.addView(giantButton("إيقاف وضع القيادة", "#281118", "#FB7185") {
                stop(context, "manual_hud")
                dialog.dismiss()
            })
        }

        dialog.setOnDismissListener {
            if (activeHudDialog === dialog) activeHudDialog = null
        }
        dialog.setContentView(root)
        dialog.show()
    }

    private fun clearCommunicationDeviceSafe(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.clearCommunicationDevice()
            }
        }
    }

    private fun notifyListeners(st: DrivingState) {
        for (l in listeners) {
            try { l(st) } catch (_: Throwable) {}
        }
    }
}
