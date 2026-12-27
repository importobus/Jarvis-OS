package com.jarvis.os.ui.cp07

/**
 * Clean adapter connecting JARVIS OS v2.3.4 subsystems (OrganismStateBus, OverlayCoordinator,
 * CallStateObserver, ThermalCampaignGovernor, ConsentEnforcementGuard) to CP07 without
 * modifying legacy R.id.* layouts or adding Gradle dependencies.
 */
class Cp07OrganismBridge(
    private val onStateChanged: (Cp07SystemState, Cp07FpsTier) -> Unit,
    private val onOverlayAlphaClamped: (Float) -> Unit
) {
    private var isScreenOn = true
    private var isCallYieldActive = false
    private var isUserInteracting = false
    private var hasActiveAnimation = false
    private var currentState = Cp07SystemState.IDLE
    private var workConsentActive = false

    fun onScreenStateChanged(screenOn: Boolean) {
        isScreenOn = screenOn
        recompute()
    }

    /**
     * Triggered by v2.3.4 CallStateObserver (READ_PHONE_STATE guarded).
     * Forces immediate 0 FPS hibernation during phone calls.
     */
    fun onCallStateChanged(inCall: Boolean) {
        isCallYieldActive = inCall
        recompute()
    }

    /**
     * Triggered by v2.3.4 OverlayCoordinator Volume-Down 0ms killAll().
     */
    fun onEmergencyKillAll() {
        isUserInteracting = false
        hasActiveAnimation = false
        currentState = Cp07SystemState.SLEEP_TUCKED
        recompute()
    }

    /**
     * Triggered by v2.3.4 ThermalCampaignGovernor telemetry.
     */
    fun onThermalTelemetry(tempCelsius: Float, voltageV: Float, isCharging: Boolean) {
        if (Cp07PowerGovernor.shouldEnterThermalGuard(tempCelsius, voltageV)) {
            currentState = Cp07SystemState.THERMAL_GUARD
        } else if (currentState == Cp07SystemState.THERMAL_GUARD &&
            Cp07PowerGovernor.shouldExitThermalGuard(tempCelsius, isCharging)
        ) {
            currentState = Cp07SystemState.IDLE
        }
        recompute()
    }

    /**
     * Enforces v2.3.4 ConsentEnforcementGuard: X-Ray Lens requires active WORK-only 15m consent.
     */
    fun setWorkConsentActive(active: Boolean) {
        workConsentActive = active
        if (!active && currentState == Cp07SystemState.XRAY_LENS) {
            currentState = Cp07SystemState.IDLE
            recompute()
        }
    }

    fun requestState(target: Cp07SystemState): Boolean {
        if (target == Cp07SystemState.XRAY_LENS && !workConsentActive) {
            return false
        }
        currentState = target
        recompute()
        return true
    }

    /**
     * Enforces v2.3.4 OverlayCoordinator alpha <= 0.78f contract.
     */
    fun applyOverlayAlpha(requestedAlpha: Float): Float {
        val clamped = requestedAlpha.coerceIn(0f, Cp07DesignTokens.MAX_OVERLAY_ALPHA)
        onOverlayAlphaClamped(clamped)
        return clamped
    }

    fun setInteractionActive(interacting: Boolean, animating: Boolean = hasActiveAnimation) {
        isUserInteracting = interacting
        hasActiveAnimation = animating
        recompute()
    }

    private fun recompute() {
        val tier = Cp07PowerGovernor.resolveFpsTier(
            isScreenOn = isScreenOn,
            isCallYieldActive = isCallYieldActive,
            isUserInteracting = isUserInteracting,
            hasActiveAnimation = hasActiveAnimation,
            systemState = currentState
        )
        onStateChanged(currentState, tier)
    }
}
