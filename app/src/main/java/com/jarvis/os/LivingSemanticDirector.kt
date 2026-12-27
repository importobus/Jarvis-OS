package com.jarvis.os

/**
 * Presentation-only semantic binding for the CP07 organism.
 * Never executes device actions: the real task engine remains authoritative.
 */
class LivingSemanticDirector(
    private val dynamics: LivingDynamicsEngine = LivingDynamicsEngine()
) {
    enum class Intent {
        IDLE, LISTENING, UNDERSTANDING, PLANNING, EXECUTING,
        PARALLEL_TASKS, WAITING, APPROVAL, COMPLETED, FAILED, EMERGENCY_STOP
    }
    enum class Expression {
        NEUTRAL, CURIOUS, FOCUSED, THINKING, ALERT, JOY, CONCERN
    }
    data class VisualState(
        val intent: Intent,
        val expression: Expression,
        val frame: LivingDynamicsEngine.Frame,
        val requiresApproval: Boolean,
        val isTerminal: Boolean
    )
    private var intent = Intent.IDLE

    fun accept(next: Intent, x: Float = 1.4f, y: Float = -0.35f) {
        if (next == Intent.EMERGENCY_STOP) {
            dynamics.emergencyStop()
            intent = next
            return
        }
        when (next) {
            Intent.EXECUTING, Intent.PARALLEL_TASKS -> {
                if (intent != next) {
                    if (next == Intent.PARALLEL_TASKS &&
                        dynamics.snapshot().phase == LivingDynamicsEngine.Phase.ORBIT) {
                        dynamics.launchParallel(x, y)
                    } else {
                        dynamics.launch(x, y)
                    }
                }
            }
            Intent.COMPLETED, Intent.FAILED, Intent.IDLE -> dynamics.returnHome()
            Intent.APPROVAL, Intent.WAITING -> Unit
            else -> Unit
        }
        intent = next
    }

    /** Each distinct concurrent task may request one additional visual body.
     * Returns false when the bounded orbit is full or is not ready.
     * This method never starts or approves a real device action.
     */
    fun onParallelTaskStarted(x: Float = 1.4f, y: Float = -0.35f): Boolean {
        if (intent != Intent.EXECUTING && intent != Intent.PARALLEL_TASKS) return false
        val added = dynamics.launchParallel(x, y)
        if (added) intent = Intent.PARALLEL_TASKS
        return added
    }

    fun tick(deltaSeconds: Float): VisualState {
        val frame = dynamics.step(deltaSeconds)
        val expression = when (intent) {
            Intent.IDLE -> Expression.NEUTRAL
            Intent.LISTENING -> Expression.CURIOUS
            Intent.UNDERSTANDING, Intent.PLANNING -> Expression.THINKING
            Intent.EXECUTING, Intent.PARALLEL_TASKS -> Expression.FOCUSED
            Intent.WAITING, Intent.APPROVAL -> Expression.ALERT
            Intent.COMPLETED -> Expression.JOY
            Intent.FAILED, Intent.EMERGENCY_STOP -> Expression.CONCERN
        }
        return VisualState(
            intent, expression, frame,
            requiresApproval = intent == Intent.APPROVAL,
            isTerminal = intent == Intent.COMPLETED ||
                intent == Intent.FAILED || intent == Intent.EMERGENCY_STOP
        )
    }

    fun reset() {
        dynamics.emergencyStop()
        intent = Intent.IDLE
    }
}
