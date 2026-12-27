package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test

class LivingSemanticDirectorTest {
    @Test fun parallelTaskTransitionAddsOneOrbitalBody() {
        val director = LivingSemanticDirector()
        director.accept(LivingSemanticDirector.Intent.EXECUTING)
        repeat(170) { director.tick(1f / 120f) }
        assertEquals(1, director.tick(0f).frame.children.size)
        director.accept(LivingSemanticDirector.Intent.PARALLEL_TASKS, -1f, 0.5f)
        assertEquals(2, director.tick(0f).frame.children.size)
        director.accept(LivingSemanticDirector.Intent.COMPLETED)
        assertEquals(LivingDynamicsEngine.Phase.RETURN, director.tick(0f).frame.phase)
    }

    @Test fun executionDrivesOrganismAndCompletionReturnsIt() {
        val director = LivingSemanticDirector()
        director.accept(LivingSemanticDirector.Intent.EXECUTING)
        var state = director.tick(0.016f)
        assertEquals(LivingSemanticDirector.Expression.FOCUSED, state.expression)
        assertFalse(state.frame.children.isEmpty())
        director.accept(LivingSemanticDirector.Intent.COMPLETED)
        state = director.tick(0.016f)
        assertTrue(state.isTerminal)
        assertEquals(LivingDynamicsEngine.Phase.RETURN, state.frame.phase)
    }

    @Test fun approvalIsOnlyPresentationFlag() {
        val director = LivingSemanticDirector()
        director.accept(LivingSemanticDirector.Intent.APPROVAL)
        val state = director.tick(0.016f)
        assertTrue(state.requiresApproval)
        assertEquals(LivingDynamicsEngine.Phase.IDLE, state.frame.phase)
    }

    @Test fun emergencyStopImmediatelyRemovesChildren() {
        val director = LivingSemanticDirector()
        director.accept(LivingSemanticDirector.Intent.EXECUTING)
        director.tick(0.1f)
        director.accept(LivingSemanticDirector.Intent.EMERGENCY_STOP)
        val state = director.tick(0.016f)
        assertEquals(LivingDynamicsEngine.Phase.IDLE, state.frame.phase)
        assertTrue(state.frame.children.isEmpty())
        assertTrue(state.isTerminal)
    }
}
