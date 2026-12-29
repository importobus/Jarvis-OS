package com.jarvis.os

/**
 * Android-bus adapter for presentation events. It does not execute commands or cancel requests;
 * the existing InstantCommandRuntime/CommandGrammar/GeminiClient paths remain authoritative.
 */
object CoreC7PresentationCommands {

    /** Marks a submitted text/voice command for the shared expression reducer. */
    @Synchronized
    fun submit(raw: String, source: CoreC7PresentationSource): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val intent = CoreC7PresentationPolicy.commandIntent(trimmed)
        updatePresentation { current ->
            val nextVoice = when (intent) {
                CoreC7CommandIntent.STOP,
                CoreC7CommandIntent.WAIT,
                CoreC7CommandIntent.SILENCE -> CoreC7VoiceState.NONE
                CoreC7CommandIntent.CONTINUE -> CoreC7VoiceState.LISTENING
                CoreC7CommandIntent.SPEAK -> CoreC7VoiceState.SPEAKING
                else -> current.voiceState
            }
            val voiceFromCommand = when (intent) {
                CoreC7CommandIntent.SUBMIT,
                CoreC7CommandIntent.NONE,
                CoreC7CommandIntent.APPROVAL -> current.voiceStateFromCommand
                else -> nextVoice != current.voiceState || current.voiceStateFromCommand
            }
            current.copy(
                source = source,
                commandIntent = intent,
                commandPending = true,
                gesture = CoreC7Gesture.NONE,
                gestureStartedAtMs = 0L,
                gestureDurationMs = 0L,
                voiceState = nextVoice,
                voiceStateFromCommand = voiceFromCommand,
                revision = current.revision + 1L
            )
        }
        return true
    }

    /** Completes only the presentation phase; it does not cancel any HTTP request. */
    @Synchronized
    fun complete(approvalPending: Boolean = OrganismStateBus.current().presentation.approvalPending) {
        updatePresentation { current ->
            if (!current.commandPending && current.approvalPending == approvalPending) return@updatePresentation current
            val completedIntent = if (current.commandPending) {
                CoreC7CommandIntent.COMPLETE
            } else {
                current.commandIntent
            }
            val clearCommandVoice = current.commandPending && current.voiceStateFromCommand
            current.copy(
                commandIntent = completedIntent,
                commandPending = false,
                approvalPending = approvalPending,
                // Only a command-owned transient expression is cleared here. Actual TTS/Live
                // publication remains authoritative until its own listener reports completion.
                voiceState = if (clearCommandVoice) CoreC7VoiceState.NONE else current.voiceState,
                voiceStateFromCommand = false,
                revision = current.revision + 1L
            )
        }
    }

    @Synchronized
    fun setApprovalPending(pending: Boolean) {
        updatePresentation { current ->
            if (current.approvalPending == pending) current else current.copy(
                approvalPending = pending,
                revision = current.revision + 1L
            )
        }
    }

    /** Publishes the visible Island context without changing the in-app Core's sleep guard. */
    @Synchronized
    fun setIslandState(state: IslandState?) {
        updatePresentation { current ->
            if (current.islandState == state && current.source == CoreC7PresentationSource.SYSTEM_EVENT) {
                current
            } else {
                current.copy(
                    source = CoreC7PresentationSource.SYSTEM_EVENT,
                    islandState = state,
                    revision = current.revision + 1L
                )
            }
        }
    }

    /** Publishes voice/Live presentation without changing command execution or audio routing. */
    @Synchronized
    fun setVoiceState(
        state: CoreC7VoiceState,
        source: CoreC7PresentationSource = CoreC7PresentationSource.SYSTEM_EVENT
    ) {
        updateVoiceState(state, source, commandOwned = false)
    }

    /** Publishes an Orb transient expression while retaining its command ownership. */
    @Synchronized
    fun setCommandOwnedVoiceState(
        state: CoreC7VoiceState,
        commandOwned: Boolean,
        source: CoreC7PresentationSource = CoreC7PresentationSource.SYSTEM_EVENT
    ) {
        updateVoiceState(state, source, commandOwned)
    }

    private fun updateVoiceState(
        state: CoreC7VoiceState,
        source: CoreC7PresentationSource,
        commandOwned: Boolean
    ) {
        updatePresentation { current ->
            if (current.voiceState == state && current.source == source &&
                current.voiceStateFromCommand == commandOwned
            ) {
                current
            } else current.copy(
                source = source,
                voiceState = state,
                voiceStateFromCommand = commandOwned,
                revision = current.revision + 1L
            )
        }
    }

    /** Updates only the persistent expansion bit without replacing a transient gesture. */
    @Synchronized
    fun setCoreExpanded(expanded: Boolean) {
        updatePresentation { current ->
            if (current.coreExpanded == expanded) current else current.copy(
                coreExpanded = expanded,
                revision = current.revision + 1L
            )
        }
    }

    /**
     * Records a gesture in the same bus as commands and automatic system events. Short gestures
     * expire by timestamp in the pure reducer; open/close also updates the persistent expanded bit.
     */
    @Synchronized
    fun onGesture(gesture: CoreC7Gesture) {
        val nowMs = MonotonicTtlClock.nowMs()
        val durationMs = when (gesture) {
            CoreC7Gesture.TOUCH -> 180L
            CoreC7Gesture.DRAG -> 250L
            CoreC7Gesture.CLICK -> 220L
            CoreC7Gesture.LONG_PRESS -> 500L
            CoreC7Gesture.PULL_UP_VOICE -> 600L
            CoreC7Gesture.TAB_SWIPE -> 350L
            CoreC7Gesture.NONE,
            CoreC7Gesture.CORE_OPEN,
            CoreC7Gesture.CORE_CLOSE -> 0L
        }
        updatePresentation { current ->
            val expanded = when (gesture) {
                CoreC7Gesture.CORE_OPEN -> true
                CoreC7Gesture.CORE_CLOSE -> false
                else -> current.coreExpanded
            }
            current.copy(
                source = if (gesture == CoreC7Gesture.NONE) current.source else CoreC7PresentationSource.GESTURE,
                gesture = gesture,
                gestureStartedAtMs = if (gesture == CoreC7Gesture.NONE) 0L else nowMs,
                gestureDurationMs = durationMs,
                coreExpanded = expanded,
                revision = if (gesture == CoreC7Gesture.NONE && current.gesture == CoreC7Gesture.NONE) {
                    current.revision
                } else {
                    current.revision + 1L
                }
            )
        }
    }

    private fun updatePresentation(transform: (CoreC7PresentationState) -> CoreC7PresentationState) {
        val before = OrganismStateBus.current().presentation
        if (transform(before) == before) return
        OrganismStateBus.update { state ->
            val next = transform(state.presentation)
            if (next == state.presentation) state else state.copy(presentation = next)
        }
    }
}
