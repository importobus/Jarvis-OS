package com.jarvis.os.ui.cp07

import com.jarvis.os.LivingDynamicsEngine
import org.junit.Assert.*
import org.junit.Test

class CoreContinuityEngineTest {
    private fun snapshot(d: LivingDynamicsEngine) = CoreContinuitySnapshot(
        d.checkpoint(), Cp07SystemState.THINKING, Cp07MorphGlyph.NONE,
        Cp07SocialExpression.ATTENTIVE, Cp07EyeMotion.Pose(), .5f, 0f, 0f,
        .01f, -.01f, 0f, 0f, .4f, .2f, .1f, 0f, 2f
    )

    @Test fun namedTaskCheckpointContinuesExactly() {
        val a = LivingDynamicsEngine()
        assertTrue(a.launchTask("A", 1f, -.4f))
        assertTrue(a.launchTask("B", -1f, .4f))
        repeat(100) { a.step(.016f) }
        assertFalse(a.launchParallel(1f, 1f))
        val b = LivingDynamicsEngine()
        assertTrue(b.restore(a.checkpoint()))
        assertEquals(a.checkpoint(), b.checkpoint())
        repeat(100) { assertEquals(a.step(.016f), b.step(.016f)) }
        assertTrue(b.completeTask("A"))
        repeat(140) { b.step(.016f) }
        assertEquals(listOf("B"), b.snapshot().children.map { it.taskId })
        assertTrue(b.snapshot().massError < .0001f)
    }

    @Test fun legacyAndReducedMotion() {
        val a = LivingDynamicsEngine()
        assertTrue(a.launch(1f, -.4f))
        repeat(100) { a.step(.016f) }
        val b = LivingDynamicsEngine()
        assertTrue(b.restore(a.checkpoint()))
        repeat(200) { assertEquals(a.step(.016f), b.step(.016f)) }
        assertFalse(LivingDynamicsEngine(reducedMotion = true).restore(a.checkpoint()))
    }

    @Test fun invalidCheckpointLeavesStateUntouched() {
        val d = LivingDynamicsEngine()
        d.launchTask("A", 1f, 0f)
        val s = d.checkpoint()
        assertFalse(d.restore(s.copy(carry = Float.NaN)))
        assertEquals(s, d.checkpoint())
    }

    @Test fun spatialProjectionIsBoundedAndYIsUp() {
        val destination = CoreScreenAnchor(100f,100f,80f,40f)
        assertEquals(Pair(.25f,-.25f), destination.offsetFrom(CoreScreenAnchor(500f,500f,80f,40f)))
        assertEquals(Pair(.1f,.1f), destination.offsetFrom(CoreScreenAnchor(102f,98f,80f,40f)))
    }

    @Test fun classicNavigationNeverSwitchesOffVoiceOrIsland() {
        val classic = com.jarvis.os.Cp07CoreMode.OFF_CLASSIC_NAV
        assertFalse(CoreContinuityPolicy.allowsGpu(CoreSurface.HOME, classic, false, false))
        assertTrue(CoreContinuityPolicy.allowsGpu(CoreSurface.VOICE, classic, false, false))
        assertTrue(CoreContinuityPolicy.allowsGpu(CoreSurface.ISLAND, classic, false, false))
        for (surface in CoreSurface.values()) {
            assertFalse(CoreContinuityPolicy.allowsGpu(surface, com.jarvis.os.Cp07CoreMode.STATIC_VECTOR, false, false))
            assertFalse(CoreContinuityPolicy.allowsGpu(surface, com.jarvis.os.Cp07CoreMode.ON, true, false))
            assertFalse(CoreContinuityPolicy.allowsGpu(surface, com.jarvis.os.Cp07CoreMode.ON, false, true))
        }
    }

    @Test fun sharedOwnerPreventsDoubleClaim() {
        val e = CoreContinuityEngine({ 100L })
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.activate(CoreSurface.HOME))
        assertFalse(e.activate(CoreSurface.ISLAND))
        assertFalse(e.offer(CoreSurface.ISLAND, CoreSurface.VOICE, s, true, 0L))
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.VOICE, s, true, 0L))
        assertFalse(e.activate(CoreSurface.HOME))
        assertEquals(s, e.take(CoreSurface.VOICE, true, 0L))
        assertFalse(e.activate(CoreSurface.HOME))
        e.deactivate(CoreSurface.VOICE)
        assertTrue(e.activate(CoreSurface.HOME))
    }

    @Test fun handoffIsDirectedSingleUseAndRevocable() {
        var clock = 100L
        val e = CoreContinuityEngine({ clock }, 500L)
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.VOICE, s, true, 0L))
        assertNull(e.take(CoreSurface.ISLAND, true, 0L))
        assertEquals(s, e.take(CoreSurface.VOICE, true, 0L))
        assertNull(e.take(CoreSurface.VOICE, true, 0L))
        e.offer(CoreSurface.VOICE, CoreSurface.ISLAND, s, true, 0L)
        assertNull(e.take(CoreSurface.ISLAND, true, 1L))
        e.offer(CoreSurface.ISLAND, CoreSurface.HOME, s, true, 1L)
        clock += 501
        assertNull(e.take(CoreSurface.HOME, true, 1L))
        e.offer(CoreSurface.VOICE, CoreSurface.VOICE, s, true, 1L)
        assertNull(e.take(CoreSurface.VOICE, false, 1L))
    }

    @Test fun oldInstanceCannotReleaseNewOwnerAfterRecreation() {
        val e = CoreContinuityEngine({ 10L })
        val old = Any()
        val new = Any()
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.activate(CoreSurface.HOME, 8L, old))
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.HOME, s, true, 8L, old))
        assertEquals(s,e.take(CoreSurface.HOME,true,8L,new))
        e.deactivate(CoreSurface.HOME,old)
        assertFalse(e.activate(CoreSurface.ISLAND,8L,Any()))
        assertTrue(e.activate(CoreSurface.HOME,8L,new))
        assertFalse(e.offer(CoreSurface.HOME,CoreSurface.VOICE,s,true,8L,old))
    }

    @Test fun unrelatedBlockedWindowCannotConsumeDirectedTransfer() {
        val e = CoreContinuityEngine({ 10L })
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.offer(CoreSurface.VOICE,CoreSurface.ISLAND,s,true,5L))
        assertNull(e.take(CoreSurface.HOME,false,5L))
        assertTrue(e.hasPendingFor(CoreSurface.ISLAND,5L))
        assertEquals(s,e.take(CoreSurface.ISLAND,true,5L))
    }

    @Test fun emergencyThenResumeCannotReplayPendingOrRetainOldOwner() {
        val e = CoreContinuityEngine({ 10L })
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.activate(CoreSurface.HOME,3L))
        assertTrue(e.offer(CoreSurface.HOME,CoreSurface.VOICE,s,true,3L))
        assertFalse(e.hasPendingFor(CoreSurface.VOICE,4L))
        assertNull(e.take(CoreSurface.VOICE,true,4L))
        assertTrue(e.activate(CoreSurface.ISLAND,4L))
        assertTrue(e.activate(CoreSurface.VOICE,5L))
    }

    @Test fun rapidReversalRetainsTravelAnchorAndVelocity() {
        val e = CoreContinuityEngine({ 10L })
        val s = snapshot(LivingDynamicsEngine())
        assertTrue(e.offer(CoreSurface.HOME,CoreSurface.VOICE,s,true,2L))
        assertEquals(s,e.take(CoreSurface.VOICE,true,2L))
        val mid = s.copy(screenAnchor=CoreScreenAnchor(120f,400f,200f,120f), travelVelocityX=500f, travelVelocityY=-200f)
        assertTrue(e.offer(CoreSurface.VOICE,CoreSurface.ISLAND,mid,true,2L))
        assertEquals(mid,e.take(CoreSurface.ISLAND,true,2L))
        assertNull(e.take(CoreSurface.ISLAND,true,2L))
    }

    @Test fun actualEmergencyLatchAndBusEpochsRevokeTransfersAfterRecovery() {
        val wasStopped = com.jarvis.os.EmergencyLatch.isStopped()
        val previous = com.jarvis.os.OrganismStateBus.current()
        val bus = com.jarvis.os.OrganismStateBus
        val s = snapshot(LivingDynamicsEngine())
        fun assertRevoked(block: () -> Unit, recover: () -> Unit) {
            val e = CoreContinuityEngine({ 10L })
            val before = SharedCoreContinuity.safetyEpoch()
            assertTrue(e.offer(CoreSurface.HOME,CoreSurface.ISLAND,s,true,before))
            block()
            recover()
            val after = SharedCoreContinuity.safetyEpoch()
            assertTrue(after > before)
            assertNull(e.take(CoreSurface.ISLAND,true,after))
        }
        try {
            com.jarvis.os.EmergencyLatch.resume()
            assertRevoked({ com.jarvis.os.EmergencyLatch.stop() }, { com.jarvis.os.EmergencyLatch.resume() })
            fun safe() { bus.update { it.copy(screenOffHibernated=false,callYieldActive=false,thermalWarning=false,lowVoltageAlert=false) } }
            safe()
            assertRevoked({ bus.update { it.copy(screenOffHibernated=true) } }, { safe() })
            assertRevoked({ bus.update { it.copy(callYieldActive=true) } }, { safe() })
            assertRevoked({ bus.update { it.copy(thermalWarning=true) } }, { safe() })
            assertRevoked({ bus.update { it.copy(lowVoltageAlert=true) } }, { safe() })
        } finally {
            bus.update { previous }
            if (wasStopped) com.jarvis.os.EmergencyLatch.stop() else com.jarvis.os.EmergencyLatch.resume()
        }
    }
    @Test fun passiveReturnRetainsSpatialMarkerAndReleasesOwner() {
        val e = CoreContinuityEngine({ 100L })
        val token = Any()
        val home = Any()
        val s = snapshot(LivingDynamicsEngine()).copy(
            spatialOnly = true, screenAnchor = CoreScreenAnchor(100f, 200f, 36f, 36f))
        assertTrue(e.offer(CoreSurface.ISLAND, CoreSurface.HOME, s, true, 7L, token))
        val received = e.take(CoreSurface.HOME, true, 7L, home)!!
        assertTrue(received.spatialOnly)
        assertEquals(s.screenAnchor, received.screenAnchor)
        assertNull(e.take(CoreSurface.HOME, true, 7L, home))
        e.deactivate(CoreSurface.HOME, home)
        assertTrue(e.activate(CoreSurface.VOICE, 7L, Any()))
    }

    @Test fun passiveCheckpointCannotReplayAfterEmergency() {
        val e = CoreContinuityEngine({ 100L })
        val s = snapshot(LivingDynamicsEngine()).copy(spatialOnly = true)
        assertTrue(e.offer(CoreSurface.ISLAND, CoreSurface.HOME, s, true, 7L))
        assertNull(e.take(CoreSurface.HOME, true, 8L))
        assertFalse(e.hasPending(8L))
    }
    @Test fun passiveRoundTripDoesNotStealActiveOwnerOrBlockVoice() {
        val e = CoreContinuityEngine({ 100L })
        val home = Any()
        val island = Any()
        val voice = Any()
        val full = snapshot(LivingDynamicsEngine())
        val visual = full.copy(spatialOnly = true)
        assertTrue(e.activate(CoreSurface.HOME, 7L, home))
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.ISLAND, visual, true, 7L, home))
        assertTrue(e.activate(CoreSurface.HOME, 7L, home))
        assertEquals(visual, e.take(CoreSurface.ISLAND, true, 7L, island, allowRuntime = false))
        assertFalse(e.activate(CoreSurface.ISLAND, 7L, island))
        assertTrue(e.offer(CoreSurface.ISLAND, CoreSurface.HOME, visual, true, 7L, island))
        assertTrue(e.activate(CoreSurface.HOME, 7L, home))
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.VOICE, full, true, 7L, home))
        assertNull(e.take(CoreSurface.HOME, true, 7L, home))
        assertEquals(full, e.take(CoreSurface.VOICE, true, 7L, voice))
    }

    @Test fun passiveDestinationCannotConsumeOrClearRuntimeTransfer() {
        val e = CoreContinuityEngine({ 100L })
        val full = snapshot(LivingDynamicsEngine())
        val visual = full.copy(spatialOnly = true)
        assertTrue(e.offer(CoreSurface.VOICE, CoreSurface.ISLAND, full, true, 7L))
        assertFalse(e.hasPendingFor(CoreSurface.ISLAND, 7L, allowRuntime = false))
        assertNull(e.take(CoreSurface.ISLAND, false, 7L, allowRuntime = false))
        assertTrue(e.offer(CoreSurface.HOME, CoreSurface.ISLAND, visual, true, 7L))
        assertEquals(visual, e.take(CoreSurface.ISLAND, true, 7L, allowRuntime = false))
        assertTrue(e.hasPendingFor(CoreSurface.ISLAND, 7L))
        assertEquals(full, e.take(CoreSurface.ISLAND, true, 7L))
    }

    @Test fun spatialCueAloneCannotReserveRuntimeOwner() {
        val e = CoreContinuityEngine({ 100L })
        val visual = snapshot(LivingDynamicsEngine()).copy(spatialOnly = true)
        assertTrue(e.offer(CoreSurface.ISLAND, CoreSurface.HOME, visual, true, 7L))
        assertFalse(e.hasRuntimePending(7L))
        assertTrue(e.activate(CoreSurface.VOICE, 7L))
        assertEquals(visual, e.take(CoreSurface.HOME, true, 7L))
        assertTrue(e.activate(CoreSurface.VOICE, 7L))
        assertFalse(e.activate(CoreSurface.HOME, 7L))
    }
}
