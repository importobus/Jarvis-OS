package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class JarvisAccessibilityService : AccessibilityService() {

    private var lastVolDownMs = 0L
    private var contextMonitorStarted = false
    private val snapshotQueued = AtomicBoolean(false)
    private val snapshotExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JarvisA11ySnapshot").apply { isDaemon = true }
    }
    private val killSwitchExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JarvisKillSwitch").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        JarvisState.a11yLiveConnected = true
        ActionEngine.attachService(this)
        JarvisDynamicIslandOverlay.attachAccessibilityService(this)
        AiCursorOverlay.syncFromVault(this)
        AppCalibrationStore.init(this)
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.DYNAMIC_ISLAND) {
            JarvisDynamicIslandOverlay.hide()
        }
        OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.VISUAL_CALIBRATION) {
            VisualCalibrationOverlay.stop()
        }
        OverlayCoordinator.ensureScreenLifecycleReceiver(this)
        CallStateObserver.startIfPermitted(this)
        if (!contextMonitorStarted && runCatching { DeviceContextMonitor.start(this) }.isSuccess) {
            contextMonitorStarted = true
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null) {
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                    if (ActionEngine.isAwaitingUserTap()) {
                        ActionEngine.onUserAssistedTap(this, event)
                    }
                }
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                        event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
                    ) {
                        UniversalCardParser.clearCache()
                    }
                    val pkg = event.packageName?.toString()
                    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !pkg.isNullOrBlank()) {
                        runCatching { DeviceContextMonitor.onForegroundPackageChanged(pkg) }
                    }
                    if (snapshotQueued.compareAndSet(false, true)) {
                        snapshotExecutor.execute {
                            try {
                                ActionEngine.updateExternalSnapshot(this, null, pkg)
                            } catch (_: Throwable) {
                            } finally {
                                snapshotQueued.set(false)
                            }
                        }
                    }
                }
            }
        }
        if (AppTeachRecorder.isRecording) {
            AppTeachRecorder.onAccessibilityEvent(this, event)
        }
        if (WaUiProbe.isArmed()) {
            WaUiProbe.onAccessibilityEvent(this, event)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        UniversalCardParser.clearCache()
        if (JarvisDynamicIslandOverlay.isVisible()) {
            val offsets = AppCalibrationStore.loadIslandOffsets(this)
            JarvisDynamicIslandOverlay.applyCalibrationOffset(this, offsets.first, offsets.second)
        }
    }

    override fun onInterrupt() {
        AppTeachRecorder.stopAll("توقفت جلسة التعليم بسبب مقاطعة النظام.")
        WaUiProbe.disarm()
        ActionEngine.stopAll("توقفت الأتمتة بسبب مقاطعة النظام.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanupOverlaysAndState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupOverlaysAndState()
        try { snapshotExecutor.shutdownNow() } catch (_: Throwable) {}
        try { killSwitchExecutor.shutdownNow() } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun cleanupOverlaysAndState() {
        AppTeachRecorder.stopAll("انفصلت خدمة الوصول.")
        WaUiProbe.disarm()
        AiCursorOverlay.hideNow()
        SkydiveOverlayPill.hide()
        TouchShieldOverlay.hideAny()
        JarvisDynamicIslandOverlay.hide()
        JarvisDynamicIslandOverlay.attachAccessibilityService(null)
        if (SkydiveEngine.isSessionActive()) {
            SkydiveEngine.stopSession(this, "انفصلت خدمة الوصول — تم إغلاق Skydive.")
        }
        if (contextMonitorStarted) {
            contextMonitorStarted = false
            runCatching { DeviceContextMonitor.stop() }
        }
        ActionEngine.detachService()
        JarvisState.a11yLiveConnected = false
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null &&
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            val now = MonotonicTtlClock.nowMs()
            if (now - lastVolDownMs in 50..650) {
                val delta = now - lastVolDownMs
                lastVolDownMs = 0L
                EmergencyLatch.stop()
                JarvisState.lastKillEvent = "إيقاف فوري (${delta}ms)"
                // Non-blocking 0ms hardware Kill-Switch across all overlays + engines on dedicated MAX_PRIORITY executor
                OverlayCoordinator.killAll(runSynchronously = false)
                killSwitchExecutor.execute {
                    try { DrivingModeController.stop(this@JarvisAccessibilityService, reason = "kill_switch") } catch (_: Throwable) {}
                    try { AppTeachRecorder.stopAll("إيقاف فوري بزر خفض الصوت مرتين (Kill Switch).") } catch (_: Throwable) {}
                    try { WaUiProbe.disarm() } catch (_: Throwable) {}
                    try { ActionEngine.stopAll("إيقاف فوري بزر خفض الصوت مرتين (Kill Switch).") } catch (_: Throwable) {}
                    try { SentinelForegroundService.stop(this@JarvisAccessibilityService) } catch (_: Throwable) {}
                }
            } else {
                lastVolDownMs = now
            }
        }
        return false
    }
}
