package com.jarvis.os

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class NotificationDedupTest {
    @Test fun duplicatesDoNotExtendWindow() {
        val entries = ConcurrentHashMap<String, Long>()
        assertFalse(claimNotificationDedup(entries, "a", 1000, 100))
        assertTrue(claimNotificationDedup(entries, "a", 1099, 100))
        assertFalse(claimNotificationDedup(entries, "a", 1100, 100))
        assertFalse(claimNotificationDedup(entries, "b", 1100, 100))
    }

    @Test fun concurrentClaimsAcceptExactlyOne() {
        val entries = ConcurrentHashMap<String, Long>()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val results = (1..32).map {
                pool.submit<Boolean> {
                    start.await()
                    claimNotificationDedup(entries, "same", 1000, 100)
                }
            }
            start.countDown()
            assertEquals(1, results.count { !it.get(5, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun burstKeepsL1BoundedWithoutExtendingSuppression() {
        val entries = ConcurrentHashMap<String, Long>()
        repeat(1000) { index ->
            assertFalse(claimBoundedNotificationDedup(entries, "key-$index", index.toLong(), 100L, 32))
            assertTrue(entries.size <= 32)
        }
        assertTrue(claimBoundedNotificationDedup(entries, "key-999", 1000L, 100L, 32))
        assertFalse(claimBoundedNotificationDedup(entries, "key-999", 1099L, 100L, 32))
        assertEquals(32, entries.size)
    }
}
