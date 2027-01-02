package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07MorphGlyph
import com.jarvis.os.ui.cp07.Cp07SystemState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CoreC7PresentationContractTest {

    @Before
    fun setUp() {
        OrganismStateBus.reset()
        MonotonicTtlClock.resetToDefault()
    }

    @After
    fun tearDown() {
        OrganismStateBus.reset()
        MonotonicTtlClock.resetToDefault()
    }

    @Test
    fun exactCommandsAreTheOnlyInstantCommandMatches() {
        val expected = mapOf(
            "وقف" to CoreC7CommandIntent.STOP,
            "انتظر" to CoreC7CommandIntent.WAIT,
            "كمل" to CoreC7CommandIntent.CONTINUE,
            "اسكت" to CoreC7CommandIntent.SILENCE,
            "احكي" to CoreC7CommandIntent.SPEAK
        )
        expected.forEach { (raw, intent) ->
            assertEquals(intent, CoreC7PresentationPolicy.commandIntent(raw))
            assertEquals(intent, CoreC7PresentationPolicy.commandIntent("  $raw  "))
        }
        assertEquals(CoreC7CommandIntent.SUBMIT, CoreC7PresentationPolicy.commandIntent("رجاء وقف"))
        assertEquals(CoreC7CommandIntent.SUBMIT, CoreC7PresentationPolicy.commandIntent("وقف الآن"))
    }

    @Test
    fun voltageGuardHasTheSameStateAndPowerTierOnCoreAndIsland() {
        val organism = OrganismStateBus.State(lowVoltageAlert = true)
        val core = CoreC7PresentationPolicy.resolve(organism, islandState = null)
        val island = CoreC7PresentationPolicy.resolve(
            organism,
            islandState = IslandState.INCOMING_NOTIFICATION
        )

        assertEquals(Cp07SystemState.THERMAL_GUARD, core.systemState)
        assertEquals(core.systemState, island.systemState)
        assertEquals(core.morphGlyph, island.morphGlyph)
        assertEquals(Cp07FpsTier.STATIC_SLEEP_0, core.fpsTier)
        assertEquals(core.fpsTier, island.fpsTier)
    }

    @Test
    fun commandSubmissionUsesOneSharedSnapshotAndCompletesWithoutCancellation() {
        assertTrue(
            CoreC7PresentationCommands.submit(
                "اكتب لي ملخصًا",
                CoreC7PresentationSource.TEXT_COMMAND
            )
        )
        val organism = OrganismStateBus.current()
        val core = CoreC7PresentationPolicy.resolve(organism, islandState = null)
        val island = CoreC7PresentationPolicy.resolve(
            organism,
            islandState = IslandState.INCOMING_NOTIFICATION
        )

        assertEquals(Cp07SystemState.THINKING, core.systemState)
        assertEquals(core.systemState, island.systemState)
        assertEquals(Cp07MorphGlyph.QUESTION_AR, core.morphGlyph)
        assertEquals(CoreC7PresentationSource.TEXT_COMMAND, core.source)
        assertEquals(CoreC7MorphHost.STATE_ONLY, core.morphHost)
        assertEquals("state_only", core.morphHost.id)

        CoreC7PresentationCommands.complete(approvalPending = false)
        assertEquals(
            Cp07SystemState.IDLE,
            CoreC7PresentationPolicy.resolve(OrganismStateBus.current()).systemState
        )
    }

    @Test
    fun gestureExpressionExpiresWithoutStartingCrossWindowMotion() {
        CoreC7PresentationCommands.onGesture(CoreC7Gesture.DRAG)
        val presentation = OrganismStateBus.current().presentation
        val active = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.current(),
            nowMs = presentation.gestureStartedAtMs
        )
        val expired = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.current(),
            nowMs = presentation.gestureStartedAtMs + presentation.gestureDurationMs + 1L
        )

        assertEquals(CoreC7PresentationSource.GESTURE, active.source)
        assertEquals(Cp07SystemState.LISTENING, active.systemState)
        assertEquals(Cp07SystemState.IDLE, expired.systemState)
        assertEquals(CoreC7MorphHost.STATE_ONLY, expired.morphHost)
    }

    @Test
    fun liveAudioAndHiddenIslandStayInTheirOwnHostContext() {
        val speaking = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.State(),
            islandState = IslandState.LIVE_VOICE,
            audioRms = 0.45f
        )
        val listening = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.State(),
            islandState = IslandState.LIVE_VOICE,
            audioRms = 0.01f
        )
        val hiddenIsland = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.State(),
            islandState = IslandState.HIDDEN
        )
        val sharedHidden = OrganismStateBus.State().copy(
            presentation = CoreC7PresentationState(islandState = IslandState.HIDDEN)
        )
        val coreWithHiddenIsland = CoreC7PresentationPolicy.resolve(
            sharedHidden,
            islandState = sharedHidden.presentation.islandState,
            islandHiddenSleepsHost = false
        )
        val core = CoreC7PresentationPolicy.resolve(OrganismStateBus.State(), islandState = null)

        assertEquals(Cp07SystemState.SPEAKING, speaking.systemState)
        assertEquals(Cp07SystemState.LISTENING, listening.systemState)
        assertEquals(Cp07SystemState.SLEEP_TUCKED, hiddenIsland.systemState)
        assertNotEquals(Cp07SystemState.SLEEP_TUCKED, coreWithHiddenIsland.systemState)
        assertNotEquals(Cp07SystemState.SLEEP_TUCKED, core.systemState)
    }

    @Test
    fun commandCompletionPreservesActualSpeechButClearsCommandOwnedSpeech() {
        CoreC7PresentationCommands.submit("اكتب لي ملخصًا", CoreC7PresentationSource.TEXT_COMMAND)
        CoreC7PresentationCommands.setVoiceState(CoreC7VoiceState.SPEAKING)
        assertEquals(
            Cp07SystemState.SPEAKING,
            CoreC7PresentationPolicy.resolve(OrganismStateBus.current()).systemState
        )
        CoreC7PresentationCommands.complete(approvalPending = false)
        assertEquals(
            CoreC7VoiceState.SPEAKING,
            OrganismStateBus.current().presentation.voiceState
        )

        OrganismStateBus.reset()
        CoreC7PresentationCommands.submit("احكي", CoreC7PresentationSource.VOICE_COMMAND)
        assertEquals(
            CoreC7VoiceState.SPEAKING,
            OrganismStateBus.current().presentation.voiceState
        )
        CoreC7PresentationCommands.complete(approvalPending = false)
        assertEquals(
            CoreC7VoiceState.NONE,
            OrganismStateBus.current().presentation.voiceState
        )
        assertEquals(
            Cp07SystemState.IDLE,
            CoreC7PresentationPolicy.resolve(OrganismStateBus.current()).systemState
        )
    }

    @Test
    fun commandOwnedOrbThinkingDoesNotSurviveCompletion() {
        CoreC7PresentationCommands.submit("اكتب لي ملخصًا", CoreC7PresentationSource.TEXT_COMMAND)
        CoreC7PresentationCommands.setCommandOwnedVoiceState(
            CoreC7VoiceState.THINKING,
            commandOwned = true
        )
        CoreC7PresentationCommands.complete(approvalPending = false)

        assertEquals(
            CoreC7VoiceState.NONE,
            OrganismStateBus.current().presentation.voiceState
        )
        assertEquals(
            Cp07SystemState.IDLE,
            CoreC7PresentationPolicy.resolve(OrganismStateBus.current()).systemState
        )
    }

    @Test
    fun progressAndAudioAreFiniteAndBounded() {
        val spec = CoreC7PresentationPolicy.resolve(
            OrganismStateBus.State(orbitProgress = Float.NaN),
            progressPct = 140,
            audioRms = Float.POSITIVE_INFINITY
        )
        assertEquals(1f, spec.progress, 1e-6f)
        assertEquals(0f, spec.audioRms, 1e-6f)
        assertEquals(
            0f,
            CoreC7PresentationPolicy.resolve(
                OrganismStateBus.State(orbitProgress = Float.NaN)
            ).progress,
            1e-6f
        )
    }

    @Test
    fun visibleIslandContextIsSharedWithCoreWithoutHidingIt() {
        val organism = OrganismStateBus.State().copy(
            presentation = CoreC7PresentationState(islandState = IslandState.LIVE_VOICE)
        )
        val core = CoreC7PresentationPolicy.resolve(
            organism,
            islandState = organism.presentation.islandState,
            islandHiddenSleepsHost = false,
            audioRms = 0.45f
        )
        val island = CoreC7PresentationPolicy.resolve(
            organism,
            islandState = IslandState.LIVE_VOICE,
            audioRms = 0.45f
        )

        assertEquals(island.systemState, core.systemState)
        assertEquals(island.morphGlyph, core.morphGlyph)
        assertEquals(IslandState.LIVE_VOICE, core.islandState)
    }
}
