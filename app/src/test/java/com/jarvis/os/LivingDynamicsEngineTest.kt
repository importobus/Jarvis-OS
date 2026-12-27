package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test

class LivingDynamicsEngineTest {
    @Test fun parallelBirthGrowsWithoutMassJumpAndCanRecallEarly() {
        val engine = LivingDynamicsEngine()
        assertTrue(engine.launch(1f, 0f))
        repeat(170) { engine.step(1f / 120f) }
        val before = engine.snapshot().parentRadius
        assertTrue(engine.launchParallel(0f, 1f))
        assertEquals(before, engine.snapshot().parentRadius, 0.0001f)
        assertEquals(0f, engine.snapshot().children[1].radius, 0.0001f)
        repeat(20) { engine.step(1f / 120f) }
        val growing = engine.snapshot().children[1]
        assertTrue(growing.radius > 0f && growing.radius < 0.3083f)
        assertFalse(growing.detached)
        engine.returnHome()
        repeat(250) {
            assertTrue(engine.step(1f / 120f).massError < 0.0001f)
        }
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
        assertEquals(1f, engine.snapshot().parentRadius, 0.0001f)
    }

    @Test fun repeatedRecallCannotPreventSettling() {
        val engine = LivingDynamicsEngine()
        assertTrue(engine.launch(1f, 0f))
        repeat(170) { engine.step(1f / 120f) }
        repeat(240) {
            engine.returnHome()
            engine.step(1f / 120f)
        }
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
        assertTrue(engine.snapshot().children.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidFixedTimestep() {
        LivingDynamicsEngine(fixedDt = 0f)
    }

    @Test fun parallelOrbitBoundsAndMassAreStable() {
        val engine = LivingDynamicsEngine()
        assertTrue(engine.launch(1f, 0f))
        repeat(170) { engine.step(1f / 120f) }
        assertEquals(LivingDynamicsEngine.Phase.ORBIT, engine.snapshot().phase)
        assertTrue(engine.launchParallel(0f, 1f))
        assertTrue(engine.launchParallel(-1f, 0f))
        assertFalse(engine.launchParallel(0f, -1f))
        repeat(50) {
            val frame = engine.step(1f / 120f)
            assertEquals(3, frame.children.size)
            assertTrue(frame.massError < 0.0001f)
            assertTrue(frame.children.all { it.x.isFinite() && it.y.isFinite() })
        }
        engine.returnHome()
        repeat(250) { engine.step(1f / 120f) }
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
        assertEquals(1f, engine.snapshot().parentRadius, 0.0001f)
    }

    @Test fun completeCycleReturnsToIdle() {
        val engine = LivingDynamicsEngine()
        assertTrue(engine.launch(1.8f, -0.6f))
        val visited = mutableSetOf<LivingDynamicsEngine.Phase>()
        repeat(1100) {
            val frame = engine.step(1f / 120f)
            visited += frame.phase
            assertTrue(frame.massError < 0.0001f)
            assertTrue(frame.parentRadius.isFinite())
            frame.children.forEach { child ->
                assertTrue(child.x.isFinite() && child.y.isFinite())
                assertTrue(child.radius.isFinite() && child.radius >= 0f)
            }
        }
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
        assertTrue(visited.contains(LivingDynamicsEngine.Phase.NECK_THINNING))
        assertTrue(visited.contains(LivingDynamicsEngine.Phase.ORBIT))
        assertTrue(visited.contains(LivingDynamicsEngine.Phase.MERGE))
        assertEquals(1f, engine.snapshot().parentRadius, 0.0001f)
    }

    @Test fun noSecondLaunchUntilCycleCompletes() {
        val engine = LivingDynamicsEngine()
        assertTrue(engine.launch(1f, 0f))
        assertFalse(engine.launch(0f, 1f))
        engine.emergencyStop()
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
        assertTrue(engine.launch(0f, 1f))
    }

    @Test fun reducedMotionDisablesAnimation() {
        val engine = LivingDynamicsEngine(reducedMotion = true)
        engine.launch(2f, 0f)
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.step(0.016f).phase)
    }

    @Test fun rejectsInvalidTargetsAndTime() {
        val engine = LivingDynamicsEngine()
        assertFalse(engine.launch(Float.NaN, 1f))
        assertTrue(engine.launch(1f, 1f))
        val before = engine.snapshot()
        assertEquals(before, engine.step(Float.NaN))
        assertEquals(before, engine.step(-1f))
    }

    @Test fun manualReturnAndStopAreDeterministic() {
        val engine = LivingDynamicsEngine()
        engine.launch(2f, 0f)
        repeat(180) { engine.step(1f / 120f) }
        engine.returnHome()
        assertEquals(LivingDynamicsEngine.Phase.RETURN, engine.snapshot().phase)
        repeat(240) { engine.step(1f / 120f) }
        assertEquals(LivingDynamicsEngine.Phase.IDLE, engine.snapshot().phase)
    }
}
