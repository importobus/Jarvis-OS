package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07MorphGlyph
import com.jarvis.os.ui.cp07.Cp07SystemState

/**
 * The origin of a Core C7 presentation update. These sources deliberately share one reducer;
 * they do not represent separate animation implementations for Android windows.
 */
enum class CoreC7PresentationSource {
    GESTURE,
    TEXT_COMMAND,
    VOICE_COMMAND,
    SYSTEM_EVENT,
    AUDIO
}

/** Gesture events are transient unless they also change [CoreC7PresentationState.coreExpanded]. */
enum class CoreC7Gesture {
    NONE,
    TOUCH,
    DRAG,
    CLICK,
    LONG_PRESS,
    PULL_UP_VOICE,
    TAB_SWIPE,
    CORE_OPEN,
    CORE_CLOSE
}

/** Presentation-only command intents. Execution remains in the existing command routers. */
enum class CoreC7CommandIntent {
    NONE,
    SUBMIT,
    STOP,
    WAIT,
    CONTINUE,
    SILENCE,
    SPEAK,
    APPROVAL,
    COMPLETE
}

enum class CoreC7VoiceState {
    NONE,
    LISTENING,
    THINKING,
    SPEAKING
}

/**
 * The selected morph host for this pass. STATE_ONLY means that each Android surface applies the
 * same state/expression snapshot; it does not start a cross-window Core/orb-to-Island animation.
 */
enum class CoreC7MorphHost(val id: String) {
    STATE_ONLY("state_only")
}

/** Presentation data travels with the existing organism bus so every surface sees the same event. */
data class CoreC7PresentationState(
    val source: CoreC7PresentationSource = CoreC7PresentationSource.SYSTEM_EVENT,
    val commandIntent: CoreC7CommandIntent = CoreC7CommandIntent.NONE,
    val commandPending: Boolean = false,
    val approvalPending: Boolean = false,
    val gesture: CoreC7Gesture = CoreC7Gesture.NONE,
    val gestureStartedAtMs: Long = 0L,
    val gestureDurationMs: Long = 0L,
    val voiceState: CoreC7VoiceState = CoreC7VoiceState.NONE,
    val coreExpanded: Boolean = false,
    val revision: Long = 0L,
    /** Last visible Island context; HIDDEN is host-specific and never sleeps the in-app Core. */
    val islandState: IslandState? = null,
    /** Internal ownership bit: prevents command completion from erasing an actual TTS/Live voice. */
    val voiceStateFromCommand: Boolean = false
)

/**
 * Immutable, renderer-independent snapshot shared by Core, the floating orb, Compose and Island.
 * `morphHost` is intentionally STATE_ONLY: no continuous cross-window motion is implied.
 */
data class CoreC7PresentationSpec(
    val systemState: Cp07SystemState = Cp07SystemState.IDLE,
    val morphGlyph: Cp07MorphGlyph = Cp07MorphGlyph.NONE,
    val fpsTier: Cp07FpsTier = Cp07FpsTier.IDLE_24,
    val orbNormY: Float = 0f,
    val progress: Float = 0f,
    val audioRms: Float = 0f,
    val source: CoreC7PresentationSource = CoreC7PresentationSource.SYSTEM_EVENT,
    val commandIntent: CoreC7CommandIntent = CoreC7CommandIntent.NONE,
    val gesture: CoreC7Gesture = CoreC7Gesture.NONE,
    val voiceState: CoreC7VoiceState = CoreC7VoiceState.NONE,
    val coreExpanded: Boolean = false,
    val morphHost: CoreC7MorphHost = CoreC7MorphHost.STATE_ONLY,
    val revision: Long = 0L,
    val islandState: IslandState? = null
)

/**
 * Pure-JVM Core C7 presentation reducer.
 *
 * A null [islandState] override uses the shared Island context. HIDDEN sleeps the Island host by
 * default, while [islandHiddenSleepsHost] = false keeps the in-app Core awake. System guards have
 * priority over user interactions, and command/voice/gesture events use the same semantic states.
 */
object CoreC7PresentationPolicy {
    const val SPEECH_RMS_THRESHOLD: Float = 0.08f
    private const val GLYPH_ANCHOR_Y: Float = -0.24f

    /** Exact instant commands only. Prose such as "رجاء وقف" and "وقف الآن" stays SUBMIT. */
    fun commandIntent(raw: String): CoreC7CommandIntent = when (InstantCommandPolicy.parse(raw)) {
        InstantCommand.STOP -> CoreC7CommandIntent.STOP
        InstantCommand.WAIT -> CoreC7CommandIntent.WAIT
        InstantCommand.CONTINUE -> CoreC7CommandIntent.CONTINUE
        InstantCommand.SILENCE -> CoreC7CommandIntent.SILENCE
        InstantCommand.SPEAK -> CoreC7CommandIntent.SPEAK
        null -> CoreC7CommandIntent.SUBMIT
    }

    fun resolve(
        organism: OrganismStateBus.State,
        islandState: IslandState? = null,
        progressPct: Int? = null,
        audioRms: Float = 0f,
        isReducedMotionOrPowerSave: Boolean = false,
        renderFpsCap: Int = 60,
        nowMs: Long = MonotonicTtlClock.nowMs(),
        islandHiddenSleepsHost: Boolean = true
    ): CoreC7PresentationSpec {
        val presentation = organism.presentation
        val hostIslandState = islandState ?: presentation.islandState
        val safeAudio = boundedAudio(audioRms)
        val rawProgress = progressPct?.let { boundedProgress(it / 100f) }
            ?: organism.orbitProgress?.let(::boundedProgress)
            ?: 0f
        val gestureActive = isGestureActive(presentation, nowMs)
        val islandHidden = islandHiddenSleepsHost && hostIslandState == IslandState.HIDDEN
        val hibernated = organism.screenOffHibernated || organism.callYieldActive || islandHidden

        val state: Cp07SystemState
        val glyph: Cp07MorphGlyph
        var activeMotion: Boolean

        when {
            hibernated -> {
                state = Cp07SystemState.SLEEP_TUCKED
                glyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
            // Voltage is a hardware guard, not merely a low-battery badge. This keeps Core and
            // Island on the same zero-FPS guard instead of disagreeing about lowVoltageAlert.
            organism.thermalWarning || organism.lowVoltageAlert -> {
                state = Cp07SystemState.THERMAL_GUARD
                glyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = false
            }
            organism.lowBatteryAlert -> {
                state = Cp07SystemState.LOW_BATTERY
                glyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = false
            }
            organism.reminderActive || hostIslandState == IslandState.TIMER_ALARM -> {
                state = Cp07SystemState.REMINDER_ALERT
                glyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = true
            }
            organism.xRayActive -> {
                state = Cp07SystemState.XRAY_LENS
                glyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            presentation.approvalPending || hostIslandState == IslandState.AI_CONSENT_SESSION -> {
                state = Cp07SystemState.APPROVAL
                glyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            presentation.commandPending -> {
                val actualSpeech = presentation.voiceState == CoreC7VoiceState.SPEAKING &&
                    !presentation.voiceStateFromCommand &&
                    presentation.commandIntent != CoreC7CommandIntent.STOP &&
                    presentation.commandIntent != CoreC7CommandIntent.WAIT &&
                    presentation.commandIntent != CoreC7CommandIntent.SILENCE
                if (actualSpeech) {
                    state = Cp07SystemState.SPEAKING
                    glyph = Cp07MorphGlyph.NONE
                } else {
                    when (presentation.commandIntent) {
                        CoreC7CommandIntent.STOP,
                        CoreC7CommandIntent.WAIT,
                        CoreC7CommandIntent.SILENCE,
                        CoreC7CommandIntent.COMPLETE -> {
                            state = Cp07SystemState.IDLE
                            glyph = Cp07MorphGlyph.NONE
                        }
                        CoreC7CommandIntent.CONTINUE -> {
                            state = Cp07SystemState.LISTENING
                            glyph = Cp07MorphGlyph.NONE
                        }
                        CoreC7CommandIntent.SPEAK -> {
                            state = Cp07SystemState.SPEAKING
                            glyph = Cp07MorphGlyph.NONE
                        }
                        CoreC7CommandIntent.APPROVAL -> {
                            state = Cp07SystemState.APPROVAL
                            glyph = Cp07MorphGlyph.QUESTION_AR
                        }
                        CoreC7CommandIntent.SUBMIT,
                        CoreC7CommandIntent.NONE -> {
                            state = Cp07SystemState.THINKING
                            glyph = Cp07MorphGlyph.QUESTION_AR
                        }
                    }
                }
                activeMotion = state != Cp07SystemState.IDLE
            }
            presentation.voiceState != CoreC7VoiceState.NONE -> {
                when (presentation.voiceState) {
                    CoreC7VoiceState.LISTENING -> {
                        state = Cp07SystemState.LISTENING
                        glyph = Cp07MorphGlyph.NONE
                    }
                    CoreC7VoiceState.THINKING -> {
                        state = Cp07SystemState.THINKING
                        glyph = Cp07MorphGlyph.QUESTION_AR
                    }
                    CoreC7VoiceState.SPEAKING -> {
                        state = Cp07SystemState.SPEAKING
                        glyph = Cp07MorphGlyph.NONE
                    }
                    CoreC7VoiceState.NONE -> {
                        state = Cp07SystemState.IDLE
                        glyph = Cp07MorphGlyph.NONE
                    }
                }
                activeMotion = true
            }
            hostIslandState == IslandState.LIVE_VOICE -> {
                state = if (safeAudio >= SPEECH_RMS_THRESHOLD) {
                    Cp07SystemState.SPEAKING
                } else {
                    Cp07SystemState.LISTENING
                }
                glyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            hostIslandState == IslandState.MEDIA_COMPANION -> {
                state = Cp07SystemState.SPEAKING
                glyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            hostIslandState == IslandState.CALIBRATION_MODE -> {
                state = Cp07SystemState.THINKING
                glyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            hostIslandState == IslandState.CAMPAIGN_PROGRESS -> {
                state = Cp07SystemState.APPROVAL
                glyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            hostIslandState == IslandState.ACTIVE_TASK -> {
                state = if (organism.localTaskActive) {
                    Cp07SystemState.THINKING
                } else {
                    Cp07SystemState.APPROVAL
                }
                glyph = if (state == Cp07SystemState.THINKING) {
                    Cp07MorphGlyph.QUESTION_AR
                } else {
                    Cp07MorphGlyph.NONE
                }
                activeMotion = true
            }
            gestureActive -> {
                when (presentation.gesture) {
                    CoreC7Gesture.PULL_UP_VOICE,
                    CoreC7Gesture.TOUCH,
                    CoreC7Gesture.DRAG,
                    CoreC7Gesture.CLICK -> {
                        state = Cp07SystemState.LISTENING
                        glyph = Cp07MorphGlyph.NONE
                    }
                    CoreC7Gesture.LONG_PRESS,
                    CoreC7Gesture.TAB_SWIPE -> {
                        state = Cp07SystemState.APPROVAL
                        glyph = Cp07MorphGlyph.QUESTION_AR
                    }
                    CoreC7Gesture.CORE_OPEN,
                    CoreC7Gesture.CORE_CLOSE,
                    CoreC7Gesture.NONE -> {
                        state = Cp07SystemState.IDLE
                        glyph = Cp07MorphGlyph.NONE
                    }
                }
                activeMotion = state != Cp07SystemState.IDLE
            }
            organism.localTaskActive || organism.emotion == OrganismStateBus.Emotion.WAITING -> {
                state = Cp07SystemState.THINKING
                glyph = Cp07MorphGlyph.QUESTION_AR
                activeMotion = true
            }
            organism.emotion == OrganismStateBus.Emotion.SURPRISED -> {
                state = Cp07SystemState.REMINDER_ALERT
                glyph = Cp07MorphGlyph.EXCLAMATION
                activeMotion = true
            }
            organism.emotion == OrganismStateBus.Emotion.HAPPY -> {
                state = Cp07SystemState.SPEAKING
                glyph = Cp07MorphGlyph.NONE
                activeMotion = true
            }
            organism.offlineQueueCount > 0 -> {
                state = Cp07SystemState.OFFLINE_LOCAL
                glyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
            else -> {
                state = Cp07SystemState.IDLE
                glyph = Cp07MorphGlyph.NONE
                activeMotion = false
            }
        }

        val fpsTier = when {
            hibernated || isReducedMotionOrPowerSave || renderFpsCap <= 0 ||
                state == Cp07SystemState.SLEEP_TUCKED || state == Cp07SystemState.THERMAL_GUARD ->
                Cp07FpsTier.STATIC_SLEEP_0
            activeMotion || safeAudio > 0.02f || presentation.coreExpanded -> Cp07FpsTier.ACTIVE_60
            else -> Cp07FpsTier.IDLE_24
        }

        return CoreC7PresentationSpec(
            systemState = state,
            morphGlyph = glyph,
            fpsTier = fpsTier,
            orbNormY = if (glyph == Cp07MorphGlyph.NONE) 0f else GLYPH_ANCHOR_Y,
            progress = boundedProgress(rawProgress),
            audioRms = safeAudio,
            source = presentation.source,
            commandIntent = presentation.commandIntent,
            gesture = presentation.gesture,
            voiceState = presentation.voiceState,
            coreExpanded = presentation.coreExpanded,
            morphHost = CoreC7MorphHost.STATE_ONLY,
            revision = presentation.revision,
            islandState = hostIslandState
        )
    }

    /** Rebinds a dashboard-derived state without leaving a stale glyph from the previous state. */
    fun withSystemState(
        spec: CoreC7PresentationSpec,
        state: Cp07SystemState,
        fpsTier: Cp07FpsTier = spec.fpsTier
    ): CoreC7PresentationSpec {
        val glyph = if (state == spec.systemState) spec.morphGlyph else when (state) {
            Cp07SystemState.THINKING,
            Cp07SystemState.APPROVAL -> Cp07MorphGlyph.QUESTION_AR
            Cp07SystemState.LOW_BATTERY,
            Cp07SystemState.REMINDER_ALERT,
            Cp07SystemState.THERMAL_GUARD -> Cp07MorphGlyph.EXCLAMATION
            else -> Cp07MorphGlyph.NONE
        }
        return spec.copy(
            systemState = state,
            morphGlyph = glyph,
            fpsTier = fpsTier,
            orbNormY = if (glyph == Cp07MorphGlyph.NONE) 0f else GLYPH_ANCHOR_Y
        )
    }

    fun boundedAudio(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    fun boundedProgress(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private fun isGestureActive(state: CoreC7PresentationState, nowMs: Long): Boolean {
        if (state.gesture == CoreC7Gesture.NONE || state.gestureDurationMs <= 0L) return false
        val elapsed = nowMs - state.gestureStartedAtMs
        return elapsed >= 0L && elapsed <= state.gestureDurationMs
    }
}
