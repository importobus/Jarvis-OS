package com.jarvis.os

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.WindowManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * CP07 Liquid Organism State Bus (v2.3.4):
 * Unified state channel between Campaign Engine, Voice Router, Health Guard, Call Observer,
 * and JarvisDynamicIslandOverlay with 0-FPS hibernation on screen-off / active phone call.
 */
object OrganismStateBus {
    enum class Emotion { NEUTRAL, SURPRISED, SAD, HAPPY, WAITING }

    data class State(
        val emotion: Emotion = Emotion.NEUTRAL,
        val statusText: String = "",
        val orbitProgress: Float? = null,      // 0f..1f e.g. 14/50
        val orbitLabel: String = "",           // e.g. "14/50"
        val lowVoltageAlert: Boolean = false,  // 3 pulses (1.8s) then solid amber 0 FPS
        val lowBatteryAlert: Boolean = false,  // batteryPct <= 15 && !charging
        val thermalWarning: Boolean = false,   // tempC >= 45.0f || hardStop
        val reminderActive: Boolean = false,
        val xRayActive: Boolean = false,
        val callYieldActive: Boolean = false,  // 0 FPS during phone calls
        val screenOffHibernated: Boolean = false,
        val offlineQueueCount: Int = 0,
        val unknownChunkCount: Int = 0,
        val updatedAtMs: Long = MonotonicTtlClock.nowMs(),
        val localTaskActive: Boolean = false,
        val localTaskId: String? = null
    )

    private val currentState = AtomicReference(State())
    private val continuityEpoch = java.util.concurrent.atomic.AtomicLong(0)
    fun visualEpoch(): Long = continuityEpoch.get()
    private fun blocksVisualRestore(s: State) = s.screenOffHibernated || s.callYieldActive ||
        s.thermalWarning || s.lowVoltageAlert
    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    fun current(): State = currentState.get()

    fun update(transform: (State) -> State): State {
        while (true) {
            val prev = currentState.get()
            val next = transform(prev).copy(updatedAtMs = MonotonicTtlClock.nowMs())
            if (currentState.compareAndSet(prev, next)) {
                if (blocksVisualRestore(next) && !blocksVisualRestore(prev)) continuityEpoch.incrementAndGet()
                for (listener in listeners) {
                    try { listener(next) } catch (_: Throwable) {}
                }
                return next
            }
        }
    }

    fun addListener(listener: (State) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners.remove(listener)
    }

    fun reset() {
        currentState.set(State())
        continuityEpoch.incrementAndGet()
    }
}

/**
 * Centralized 8-Overlay Coordinator (v2.3.4):
 * - Single registry for all WindowManager overlays (Island, TouchShield, ScreenXRay,
 *   VisualCalibration, AiCursor, SkydivePill, AppTeachRecorder, AppUiMapper).
 * - Enforces LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS & Android 12+ Untrusted Touch alpha <= 0.78f.
 * - Reference-counted Dynamic Island ownership so VisualCalibrationOverlay.stop() never wipes
 *   another owner's Island session.
 * - Non-blocking killAll() for 0ms Hardware Volume-Down Kill-Switch.
 * - Screen-Off Zero-Work Hibernation & Unlock Glance Summary.
 */
object OverlayCoordinator {
    const val MAX_UNTRUSTED_TOUCH_ALPHA = 0.78f

    enum class OverlayId {
        DYNAMIC_ISLAND,
        TOUCH_SHIELD,
        SCREEN_XRAY,
        VISUAL_CALIBRATION,
        AI_CURSOR,
        SKYDIVE_PILL,
        TEACH_RECORDER,
        UI_MAPPER
    }

    private val teardownHooks = ConcurrentHashMap<OverlayId, () -> Unit>()
    private val islandOwners = ConcurrentHashMap.newKeySet<String>()
    private val hibernated = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var screenReceiverRegistered = false

    fun applyStandardParams(
        lp: WindowManager.LayoutParams,
        clampAlphaForTouchPassthrough: Boolean = true
    ): WindowManager.LayoutParams {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        if (clampAlphaForTouchPassthrough && lp.alpha > MAX_UNTRUSTED_TOUCH_ALPHA) {
            lp.alpha = MAX_UNTRUSTED_TOUCH_ALPHA
        }
        return lp
    }

    fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
    }

    fun registerTeardown(id: OverlayId, onTeardown: () -> Unit) {
        teardownHooks[id] = onTeardown
    }

    fun unregisterTeardown(id: OverlayId) {
        teardownHooks.remove(id)
    }

    fun acquireIslandOwner(ownerTag: String): Int {
        islandOwners.add(ownerTag)
        return islandOwners.size
    }

    /**
     * Releases an Island owner. Returns true ONLY when the last owner has released
     * and the Island can safely dismiss/idle without wiping another owner's queue.
     */
    fun releaseIslandOwner(ownerTag: String): Boolean {
        islandOwners.remove(ownerTag)
        return islandOwners.isEmpty()
    }

    fun activeIslandOwners(): Set<String> = islandOwners.toSet()

    fun isHibernated(): Boolean = hibernated.get()

    fun onScreenOff() {
        hibernated.set(true)
        OrganismStateBus.update { it.copy(screenOffHibernated = true) }
    }

    fun onUserPresent(context: Context? = null): String? {
        hibernated.set(false)
        val state = OrganismStateBus.update { it.copy(screenOffHibernated = false) }
        val alerts = ArrayList<String>()
        if (state.unknownChunkCount > 0) alerts.add("حزم غير مؤكدة: ${state.unknownChunkCount}")
        if (state.lowVoltageAlert) alerts.add("تحذير جهد البطارية")
        if (state.offlineQueueCount > 0) alerts.add("أوامر أوفلاين: ${state.offlineQueueCount}")
        return if (alerts.isEmpty()) null else alerts.joinToString(" • ")
    }

    fun ensureScreenLifecycleReceiver(context: Context) {
        if (screenReceiverRegistered) return
        synchronized(this) {
            if (screenReceiverRegistered) return
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        when (intent?.action) {
                            Intent.ACTION_SCREEN_OFF -> onScreenOff()
                            Intent.ACTION_USER_PRESENT -> {
                                val summary = onUserPresent(ctx)
                                if (!summary.isNullOrBlank() && ctx != null) {
                                    try {
                                        JarvisDynamicIslandOverlay.showNotice(ctx, summary, durationMs = 2000L)
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.applicationContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    context.applicationContext.registerReceiver(receiver, filter)
                }
                screenReceiverRegistered = true
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Deterministic, non-blocking teardown of all registered overlays (for 0ms Kill-Switch).
     * Returns the list of overlay IDs whose teardown was invoked in priority order.
     */
    fun killAll(runSynchronously: Boolean = false): List<OverlayId> {
        val order = listOf(
            OverlayId.TOUCH_SHIELD,
            OverlayId.AI_CURSOR,
            OverlayId.VISUAL_CALIBRATION,
            OverlayId.SCREEN_XRAY,
            OverlayId.SKYDIVE_PILL,
            OverlayId.TEACH_RECORDER,
            OverlayId.UI_MAPPER,
            OverlayId.DYNAMIC_ISLAND
        )
        islandOwners.clear()
        val invoked = ArrayList<OverlayId>()
        val runner = Runnable {
            com.jarvis.os.ui.cp07.Cp08TravelOverlay.cancelAll("emergency teardown")
            for (id in order) {
                val hook = teardownHooks[id]
                if (hook != null) {
                    invoked.add(id)
                    try { hook() } catch (_: Throwable) {}
                }
            }
        }
        if (runSynchronously) {
            runner.run()
        } else {
            try {
                mainHandler.post(runner)
                for (id in order) {
                    if (teardownHooks.containsKey(id)) invoked.add(id)
                }
            } catch (_: Throwable) {
                runner.run()
            }
        }
        return invoked
    }

    fun resetForTesting() {
        teardownHooks.clear()
        islandOwners.clear()
        hibernated.set(false)
    }
}

/**
 * Call-Yield 0 FPS Observer guarded strictly by READ_PHONE_STATE permission.
 */
object CallStateObserver {
    private val started = AtomicBoolean(false)
    @Volatile private var activeCall = false

    fun isInCall(): Boolean = activeCall

    fun startIfPermitted(context: Context) {
        if (started.get()) return
        val appCtx = context.applicationContext
        val granted = try {
            appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        if (!granted) return
        if (!started.compareAndSet(false, true)) return

        try {
            val tm = appCtx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        val busy = state != TelephonyManager.CALL_STATE_IDLE
                        activeCall = busy
                        OrganismStateBus.update { it.copy(callYieldActive = busy) }
                    }
                }
                tm.registerTelephonyCallback(appCtx.mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        val busy = state != TelephonyManager.CALL_STATE_IDLE
                        activeCall = busy
                        OrganismStateBus.update { it.copy(callYieldActive = busy) }
                    }
                }
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
        } catch (_: Throwable) {
            started.set(false)
        }
    }
}

