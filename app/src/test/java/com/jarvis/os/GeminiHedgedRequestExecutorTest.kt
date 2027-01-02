package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class GeminiHedgedRequestExecutorTest {
    @Test
    fun fallbackPolicyIsBoundedAndDeduplicated() {
        assertEquals(2_200L, GeminiHedgedRequestExecutor.HEDGE_DELAY_MS)
        assertTrue(GeminiTextPolicy.isFallbackStatus(404))
        assertTrue(GeminiTextPolicy.isFallbackStatus(429))
        assertTrue(GeminiTextPolicy.isFallbackStatus(503))
        assertFalse(GeminiTextPolicy.isFallbackStatus(400))
        assertEquals(
            listOf("primary", "default", "fallback"),
            GeminiTextPolicy.fallbackModels("primary", listOf("default", "primary", "fallback"))
        )
        assertEquals(
            listOf("default"),
            GeminiTextPolicy.fallbackModels("default", listOf("default", " "))
        )
    }

    @Test
    fun firstSuccessWinsAndCancelsDelayedHedge() {
        val requests = Executors.newFixedThreadPool(2)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val hedge = GeminiHedgedRequestExecutor(requests, scheduler, hedgeDelayMs = 50L)
            val secondStarted = AtomicBoolean(false)
            val secondCancelled = AtomicBoolean(false)
            val secondRelease = CountDownLatch(1)
            val winners = AtomicInteger()

            val result = hedge.execute(
                model = "primary",
                callFactory = { _, attempt ->
                    object : GeminiHedgedCall {
                        override fun execute(): GeminiHedgedResponse {
                            if (attempt == 0) {
                                Thread.sleep(100L)
                                return GeminiHedgedResponse(200, "first", "primary", 0)
                            }
                            secondStarted.set(true)
                            secondRelease.await(1, TimeUnit.SECONDS)
                            return GeminiHedgedResponse(200, "second", "primary", 1)
                        }

                        override fun cancel() {
                            if (attempt == 1) {
                                secondCancelled.set(true)
                                secondRelease.countDown()
                            }
                        }
                    }
                },
                onWinningResponse = { winners.incrementAndGet() }
            )

            assertEquals("first", result.body)
            assertTrue(secondStarted.get())
            assertTrue(secondCancelled.get())
            assertEquals(1, winners.get())
        } finally {
            requests.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun delayedSecondSuccessWinsAndCancelsFirst() {
        val requests = Executors.newFixedThreadPool(2)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        val firstRelease = CountDownLatch(1)
        try {
            val hedge = GeminiHedgedRequestExecutor(requests, scheduler, hedgeDelayMs = 50L)
            val firstCancelled = AtomicBoolean(false)
            val winners = AtomicInteger()

            val result = hedge.execute(
                model = "primary",
                callFactory = { _, attempt ->
                    object : GeminiHedgedCall {
                        override fun execute(): GeminiHedgedResponse {
                            if (attempt == 0) {
                                firstRelease.await(1, TimeUnit.SECONDS)
                                return GeminiHedgedResponse(200, "first", "primary", 0)
                            }
                            return GeminiHedgedResponse(200, "second", "primary", 1)
                        }

                        override fun cancel() {
                            if (attempt == 0) {
                                firstCancelled.set(true)
                                firstRelease.countDown()
                            }
                        }
                    }
                },
                onWinningResponse = { winners.incrementAndGet() }
            )

            assertEquals("second", result.body)
            assertTrue(firstCancelled.get())
            assertEquals(1, winners.get())
        } finally {
            requests.shutdownNow()
            scheduler.shutdownNow()
            firstRelease.countDown()
        }
    }

    @Test
    fun failuresDoNotCountAsWinningResponses() {
        val requests = Executors.newFixedThreadPool(2)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val hedge = GeminiHedgedRequestExecutor(requests, scheduler, hedgeDelayMs = 10L)
            val winners = AtomicInteger()
            val result = hedge.execute(
                model = "primary",
                callFactory = { _, attempt ->
                    object : GeminiHedgedCall {
                        override fun execute(): GeminiHedgedResponse {
                            if (attempt == 0) Thread.sleep(30L)
                            val code = if (attempt == 0) 404 else 503
                            return GeminiHedgedResponse(code, "failure", "primary", attempt)
                        }

                        override fun cancel() = Unit
                    }
                },
                onWinningResponse = { winners.incrementAndGet() }
            )

            assertTrue(result.code == 404 || result.code == 503)
            assertEquals(0, winners.get())
        } finally {
            requests.shutdownNow()
            scheduler.shutdownNow()
        }
    }
}
