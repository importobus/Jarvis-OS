package com.jarvis.os

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/** Executes instant commands without starting a Gemini request. */
object InstantCommandRuntime {
    private val approvalCancellationListeners = CopyOnWriteArrayList<() -> Unit>()

    /** Returns an unregister function so controllers do not leak across lifecycle changes. */
    fun registerApprovalCancellation(listener: () -> Unit): () -> Unit {
        approvalCancellationListeners.addIfAbsent(listener)
        return { approvalCancellationListeners.remove(listener) }
    }

    fun cancelPendingApprovals() {
        CommandGrammar.cancelPendingApprovals()
        for (listener in approvalCancellationListeners) {
            runCatching { listener() }
        }
    }

    fun handle(context: Context, input: String): CommandResponse? {
        val command = InstantCommandPolicy.parse(input) ?: return null
        return execute(command)
    }

    internal fun execute(command: InstantCommand): CommandResponse {
        when (command) {
            InstantCommand.STOP -> {
                cancelPendingApprovals()
                if (SkydiveEngine.isSessionActive()) runCatching { SkydiveEngine.stopSession() }
                runCatching { GeminiLiveClient.stop("تم إيقاف البث الحي بأمر المستخدم.") }
                runCatching { VoiceOutputManager.stop() }
            }
            InstantCommand.WAIT, InstantCommand.SILENCE -> {
                runCatching { VoiceOutputManager.stop() }
            }
            InstantCommand.CONTINUE, InstantCommand.SPEAK -> Unit
        }
        return CommandResponse(command.message, uiAction = command.uiAction)
    }
}
