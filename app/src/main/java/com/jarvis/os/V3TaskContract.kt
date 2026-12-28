package com.jarvis.os

/**
 * Unified Task Orchestrator contract (S02 / G02) wired to UnifiedTaskRuntime.
 * Enforces Architectural Rules #1-#3:
 *  - All tasks route through a single state machine
 *  - External write operations require explicit approval
 *  - Terminal state is COMPLETED only when Outcome == VERIFIED
 */
internal object V3TaskContract {
    enum class Mode { ASK, ASSIST, ACT, COPILOT, AGENT, TEACH }
    enum class State { CREATED, PLANNED, VALIDATED, EXECUTING, VERIFYING, COMPLETED, FAILED, CANCELLED, WAITING_APPROVAL }
    enum class Outcome { VERIFIED, NOT_ACHIEVED, UNKNOWN, CANCELLED }

    fun terminal(outcome: Outcome): State = when (outcome) {
        Outcome.VERIFIED -> State.COMPLETED
        Outcome.CANCELLED -> State.CANCELLED
        else -> State.FAILED
    }

    fun canExecute(mode: Mode, externalWrite: Boolean, approved: Boolean): Boolean =
        mode != Mode.ASK && mode != Mode.TEACH && (!externalWrite || approved)

    /** A queued run may not start under a revoked emergency epoch or a replacement lease. */
    fun executionPermit(validatedEpoch: Long, currentEpoch: Long, stopped: Boolean,
                        leaseToken: Long, activeToken: Long?): Boolean =
        !stopped && validatedEpoch == currentEpoch && activeToken == leaseToken

    fun mapLocalState(state: LocalRunState): State = when (state) {
        LocalRunState.CREATED -> State.CREATED
        LocalRunState.WAITING_APPROVAL -> State.WAITING_APPROVAL
        LocalRunState.EXECUTING -> State.EXECUTING
        LocalRunState.COMPLETED -> State.COMPLETED
        LocalRunState.FAILED -> State.FAILED
        LocalRunState.CANCELLED -> State.CANCELLED
        LocalRunState.INTERRUPTED -> State.FAILED
    }

    fun outcomeFor(ok: Boolean, cancelled: Boolean = false): Outcome = when {
        cancelled -> Outcome.CANCELLED
        ok -> Outcome.VERIFIED
        else -> Outcome.NOT_ACHIEVED
    }
}
