package com.jarvis.os

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic elapsed-realtime clock immune to NTP / carrier wall-clock jumps.
 * Injectable for deterministic pure-JVM JUnit 4 tests.
 */
interface MonotonicClock {
    fun elapsedRealtimeMs(): Long
}

object MonotonicTtlClock {
    private val defaultClock = object : MonotonicClock {
        override fun elapsedRealtimeMs(): Long {
            return try {
                val ms = SystemClock.elapsedRealtime()
                if (ms > 0L) ms else System.nanoTime() / 1_000_000L
            } catch (_: Throwable) {
                System.nanoTime() / 1_000_000L
            }
        }
    }

    @Volatile
    private var activeClock: MonotonicClock = defaultClock

    fun nowMs(): Long = activeClock.elapsedRealtimeMs()

    fun isExpired(startedMs: Long, ttlMs: Long, nowMs: Long = nowMs()): Boolean {
        if (ttlMs <= 0L) return true
        return (nowMs - startedMs) > ttlMs
    }

    fun remainingMs(startedMs: Long, ttlMs: Long, nowMs: Long = nowMs()): Long {
        val elapsed = (nowMs - startedMs).coerceAtLeast(0L)
        return (ttlMs - elapsed).coerceAtLeast(0L)
    }

    fun installForTesting(clock: MonotonicClock) {
        activeClock = clock
    }

    fun resetToDefault() {
        activeClock = defaultClock
    }
}

class FakeMonotonicClock(initialMs: Long = 10_000L) : MonotonicClock {
    private val current = AtomicLong(initialMs)
    override fun elapsedRealtimeMs(): Long = current.get()
    fun advanceBy(deltaMs: Long): Long = current.addAndGet(deltaMs)
    fun set(ms: Long) { current.set(ms) }
}

/**
 * Monotonic run-generation token that eliminates AtomicBoolean un-cancel races
 * and ensures stale workers cannot mutate state after a newer run or cancellation.
 */
class RunGenerationToken {
    private val generation = AtomicLong(0L)

    fun startNewRun(): Long = generation.incrementAndGet()

    fun cancelAll(): Long = generation.incrementAndGet()

    fun current(): Long = generation.get()

    fun isActive(token: Long): Boolean = token > 0L && generation.get() == token
}

/**
 * Arabic safety normalizer that strips proclitic prefixes (ال، و، ف، ب، ل، ك، وال، بال، كال، فال، لل)
 * and diacritics/tatweel so words like "الدفع", "الإعلان", "البث", "الحذف" cannot bypass safety filters.
 */
object ArabicSafetyNormalizer {
    private val diacriticsRegex = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")
    private val wordSplitRegex = Regex("[^\\p{L}\\p{N}_]+")
    private val procliticPrefixes = listOf("وال", "بال", "كال", "فال", "لل", "ال", "و", "ف", "ب", "ل", "ك")

    fun normalizeToken(raw: String): String {
        return raw.trim()
            .replace("\u0640", "")
            .replace(diacriticsRegex, "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .lowercase(Locale.ROOT)
    }

    fun expandStemVariants(word: String): Set<String> {
        val norm = normalizeToken(word)
        if (norm.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        out.add(norm)
        // Iterative 2-pass proclitic stripping catches stacked forms like "وبالترويج", "فبالدفع", "وللإعلان"
        var frontier = listOf(norm)
        repeat(2) {
            val next = ArrayList<String>()
            for (cur in frontier) {
                for (prefix in procliticPrefixes) {
                    if (cur.startsWith(prefix) && cur.length - prefix.length >= 2) {
                        val stripped = cur.substring(prefix.length)
                        if (out.add(stripped)) {
                            next.add(stripped)
                        }
                    }
                }
            }
            frontier = next
        }
        return out
    }

    fun matchesBlockedTerms(raw: String, blockedTerms: List<String>): Boolean {
        if (raw.isBlank()) return false
        val normalizedBlocked = blockedTerms.map { normalizeToken(it) }.filter { it.isNotEmpty() }
        val normalizedFull = normalizeToken(raw)

        // Check multi-word phrases directly on normalized string
        for (term in normalizedBlocked) {
            if (term.contains(' ')) {
                if (normalizedFull.contains(term)) return true
            }
        }

        // Check single-word terms against every stem variant of every token
        val singleTerms = normalizedBlocked.filterNot { it.contains(' ') }.toSet()
        val tokens = wordSplitRegex.split(normalizedFull).filter { it.isNotEmpty() }
        for (token in tokens) {
            val variants = expandStemVariants(token)
            for (v in variants) {
                if (v in singleTerms) return true
            }
        }
        return false
    }
}

/**
 * Centralized network reachability check (NET_CAPABILITY_VALIDATED) + 30s hysteresis circuit breaker
 * so flaky Yemen cellular links fail fast instead of starving cloudNet for 43-53 seconds.
 */
object NetworkCircuitBreaker {
    private const val CIRCUIT_OPEN_MS = 30_000L
    private const val FAILURES_TO_TRIP = 2

    private val consecutiveFailures = AtomicInteger(0)
    private val openUntilMs = AtomicLong(0L)
    @Volatile
    private var lastTripReason: String = ""

    fun isNetworkValidated(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } else {
                true
            }
            hasInternet && isValidated
        } catch (_: Throwable) {
            false
        }
    }

    fun isCircuitOpen(nowMs: Long = MonotonicTtlClock.nowMs()): Boolean {
        val until = openUntilMs.get()
        return until > 0L && nowMs < until
    }

    fun remainingOpenSec(nowMs: Long = MonotonicTtlClock.nowMs()): Long {
        val rem = (openUntilMs.get() - nowMs).coerceAtLeast(0L)
        return (rem + 999L) / 1000L
    }

    fun canAttemptCloud(context: Context, nowMs: Long = MonotonicTtlClock.nowMs()): Boolean {
        if (isCircuitOpen(nowMs)) return false
        return isNetworkValidated(context)
    }

    fun recordSuccess() {
        consecutiveFailures.set(0)
        openUntilMs.set(0L)
        lastTripReason = ""
    }

    fun recordFailure(reason: String, nowMs: Long = MonotonicTtlClock.nowMs()): Boolean {
        val count = consecutiveFailures.incrementAndGet()
        lastTripReason = reason.take(120)
        if (count >= FAILURES_TO_TRIP) {
            openUntilMs.set(nowMs + CIRCUIT_OPEN_MS)
            return true
        }
        return false
    }

    fun lastReason(): String = lastTripReason

    fun reset() {
        consecutiveFailures.set(0)
        openUntilMs.set(0L)
        lastTripReason = ""
    }
}

/**
 * Bounded in-memory byte sink preventing OOM on 8 GB RAM devices when reading audio/HTTP streams.
 */
class BoundedByteSink(
    private val maxBytes: Int,
    private val maxDurationMs: Long = 30_000L
) {
    private val out = ByteArrayOutputStream(minOf(maxBytes, 65_536))
    private val startedMs = MonotonicTtlClock.nowMs()

    @Throws(IOException::class)
    fun write(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size) {
        if (length <= 0) return
        val elapsed = MonotonicTtlClock.nowMs() - startedMs
        if (maxDurationMs > 0L && elapsed > maxDurationMs) {
            throw IOException("BoundedByteSink duration limit exceeded (${elapsed}ms > ${maxDurationMs}ms)")
        }
        if (out.size() + length > maxBytes) {
            throw IOException("BoundedByteSink size limit exceeded (${out.size() + length} > $maxBytes bytes)")
        }
        out.write(buffer, offset, length)
    }

    fun size(): Int = out.size()

    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Offline Voice-Memo Action Queue:
 * Buffers spoken commands when Yemen cellular trips the 30s circuit breaker,
 * showing "طابور أوفلاين (N)" on the Island for 1-tap flush on reconnect via GlobalAiConsentGate.
 */
object OfflineVoiceActionQueue {
    data class QueuedCommand(
        val id: Long,
        val transcript: String,
        val createdAtMs: Long,
        val source: String = "VOICE"
    )

    private const val MAX_ITEMS = 12
    private val nextId = AtomicLong(1L)
    private val queue = CopyOnWriteArrayList<QueuedCommand>()

    fun enqueue(transcript: String, source: String = "VOICE"): QueuedCommand? {
        val clean = transcript.trim()
        if (clean.isEmpty()) return null
        while (queue.size >= MAX_ITEMS) {
            queue.removeAt(0)
        }
        val item = QueuedCommand(
            id = nextId.getAndIncrement(),
            transcript = clean,
            createdAtMs = MonotonicTtlClock.nowMs(),
            source = source
        )
        queue.add(item)
        return item
    }

    fun size(): Int = queue.size

    fun peekAll(): List<QueuedCommand> = queue.toList()

    fun drainAll(): List<QueuedCommand> {
        val snapshot = queue.toList()
        queue.clear()
        return snapshot
    }

    fun clear() {
        queue.clear()
    }
}
