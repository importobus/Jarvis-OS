package com.jarvis.os

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class GeminiHedgedResponse(
    val code: Int,
    val body: String,
    val model: String,
    val attempt: Int
)

/** A cancellable blocking request; implementations may use OkHttp Call.cancel(). */
interface GeminiHedgedCall {
    fun execute(): GeminiHedgedResponse
    fun cancel()
}

/**
 * Runs a primary request and one delayed hedge. Only the winning response is exposed and
 * reported to onWinningResponse; losing calls are cancelled. No coroutines are involved.
 */
class GeminiHedgedRequestExecutor(
    private val requestExecutor: ExecutorService,
    private val scheduler: ScheduledExecutorService,
    private val hedgeDelayMs: Long = HEDGE_DELAY_MS
) {
    companion object {
        const val HEDGE_DELAY_MS = 2_200L
    }

    init {
        require(hedgeDelayMs >= 0L) { "hedgeDelayMs must be non-negative" }
    }

    fun execute(
        model: String,
        callFactory: (String, Int) -> GeminiHedgedCall,
        onWinningResponse: (GeminiHedgedResponse) -> Unit = {}
    ): GeminiHedgedResponse {
        require(model.isNotBlank()) { "model must not be blank" }
        return Session(model, callFactory, onWinningResponse).run()
    }

    private inner class Session(
        private val model: String,
        private val callFactory: (String, Int) -> GeminiHedgedCall,
        private val onWinningResponse: (GeminiHedgedResponse) -> Unit
    ) {
        private val winner = CompletableFuture<GeminiHedgedResponse>()
        private val winnerSelected = AtomicBoolean(false)
        private val stopped = AtomicBoolean(false)
        private val remaining = AtomicInteger(2)
        private val lastFailure = AtomicReference<GeminiHedgedResponse?>()
        private val calls = ConcurrentHashMap.newKeySet<GeminiHedgedCall>()
        private val secondFuture = AtomicReference<ScheduledFuture<*>>()

        fun run(): GeminiHedgedResponse {
            try {
                requestExecutor.execute { runAttempt(0) }
            } catch (error: Throwable) {
                lastFailure.set(failure(error, 0))
                stopped.set(true)
                winner.complete(lastFailure.get())
            }

            if (!stopped.get()) {
                try {
                    val future = scheduler.schedule(
                        { startSecond() },
                        hedgeDelayMs,
                        TimeUnit.MILLISECONDS
                    )
                    secondFuture.set(future)
                    if (stopped.get()) future.cancel(false)
                } catch (error: Throwable) {
                    lastFailure.set(failure(error, 1))
                    startSecond()
                }
            }
            return await()
        }

        private fun startSecond() {
            if (stopped.get() || winner.isDone) {
                finishAttempt()
                return
            }
            try {
                requestExecutor.execute { runAttempt(1) }
            } catch (error: Throwable) {
                lastFailure.set(failure(error, 1))
                finishAttempt()
            }
        }

        private fun runAttempt(attempt: Int) {
            if (stopped.get() || winner.isDone) {
                finishAttempt()
                return
            }
            val call = try {
                callFactory(model, attempt)
            } catch (error: Throwable) {
                lastFailure.set(failure(error, attempt))
                finishAttempt()
                return
            }
            calls.add(call)
            if (stopped.get() || winner.isDone) {
                // The other attempt may have won between callFactory and registration.
                runCatching { call.cancel() }
                calls.remove(call)
                finishAttempt()
                return
            }
            try {
                val response = call.execute()
                if (response.code in 200..299) {
                    if (winnerSelected.compareAndSet(false, true) && !winner.isDone) {
                        try {
                            onWinningResponse(response)
                        } catch (_: Throwable) {
                            // A telemetry/usage callback must not change the winning response.
                        }
                        cancelAll()
                        winner.complete(response)
                    }
                } else {
                    lastFailure.set(response)
                }
            } catch (error: Throwable) {
                if (!winner.isDone) lastFailure.set(failure(error, attempt))
            } finally {
                calls.remove(call)
                finishAttempt()
            }
        }

        private fun finishAttempt() {
            val left = remaining.decrementAndGet()
            if (left == 0 && !winner.isDone) {
                winner.complete(lastFailure.get() ?: GeminiHedgedResponse(0, "no_response", model, 0))
            }
        }

        private fun cancelAll() {
            stopped.set(true)
            secondFuture.get()?.cancel(false)
            for (call in calls) {
                runCatching { call.cancel() }
            }
        }

        private fun failure(error: Throwable, attempt: Int): GeminiHedgedResponse =
            GeminiHedgedResponse(0, error.message ?: error.javaClass.simpleName, model, attempt)

        private fun await(): GeminiHedgedResponse {
            try {
                return winner.get()
            } catch (error: InterruptedException) {
                cancelAll()
                Thread.currentThread().interrupt()
                throw error
            } catch (error: ExecutionException) {
                cancelAll()
                throw error
            }
        }
    }
}
