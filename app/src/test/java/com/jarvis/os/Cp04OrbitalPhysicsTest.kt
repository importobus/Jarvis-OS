package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp04OrbitalPhysics
import org.junit.Assert.*
import org.junit.Test

class Cp04OrbitalPhysicsTest {
    @Test fun completesAndReturnsToIdle() {
        val motion = Cp04OrbitalPhysics()
        assertTrue(motion.launch(1f, 0.5f))
        val visited = mutableSetOf<Cp04OrbitalPhysics.Phase>()
        repeat(200) {
            val frame = motion.step(0.05f)
            visited.add(frame.phase)
            assertTrue(frame.radius >= 0f && frame.radius.isFinite())
            assertTrue(frame.neck in 0f..1f)
            assertTrue(frame.x.isFinite() && frame.y.isFinite())
        }
        assertEquals(Cp04OrbitalPhysics.Phase.IDLE, motion.snapshot().phase)
        assertTrue(visited.contains(Cp04OrbitalPhysics.Phase.PINCH_OFF))
        assertTrue(visited.contains(Cp04OrbitalPhysics.Phase.MERGE))
    }
    @Test fun rejectsInvalidAndConcurrentLaunch() {
        val motion = Cp04OrbitalPhysics()
        assertFalse(motion.launch(Float.NaN, 1f))
        assertFalse(motion.launch(0f, 0f))
        assertTrue(motion.launch(100f, 0f))
        assertFalse(motion.launch(1f, 1f))
        assertTrue(motion.snapshot().x <= 2.5f)
        motion.cancel()
        assertEquals(Cp04OrbitalPhysics.Phase.IDLE, motion.snapshot().phase)
    }
    @Test fun invalidTimeDoesNotAdvance() {
        val motion = Cp04OrbitalPhysics()
        motion.launch(1f, 1f)
        val before = motion.snapshot()
        assertEquals(before, motion.step(Float.NaN))
        assertEquals(before, motion.step(-1f))
    }
}
