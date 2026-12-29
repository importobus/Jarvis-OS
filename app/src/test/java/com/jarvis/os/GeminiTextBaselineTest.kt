package com.jarvis.os

import android.content.Context
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong
import sun.misc.Unsafe

/**
 * Deterministic local baseline for the existing text HTTP path. This is not a cloud or
 * physical-device benchmark: the interceptor supplies delayed headers and body reads.
 */
class GeminiTextBaselineTest {
    private var delegateField: java.lang.reflect.Field? = null
    private var originalDelegate: Any? = null

    @After
    fun restoreClient() {
        if (delegateField == null) return
        setDelegate(originalDelegate)
        delegateField = null
        originalDelegate = null
    }

    /** JVM-only test hook; production code remains unchanged. */
    private fun setDelegate(value: Any?) {
        val field = delegateField ?: return
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").run {
            isAccessible = true
            get(null) as Unsafe
        }
        unsafe.putObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), value)
    }

    @Test
    fun baselineFirstAndFullTextResponse() {
        val headersAt = AtomicLong(0L)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val response = Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(DelayedResponseBody("{\"ok\":true}", 80L, 120L))
                    .build()
                headersAt.set(System.nanoTime())
                response
            })
            .build()
        installClient(client)

        val method = GeminiClient::class.java.declaredMethods.first {
            it.name == "postGenerateContentBody" && it.parameterTypes.size == 5
        }
        method.isAccessible = true
        val requestBody = JSONObject()
            .put("contents", JSONArray())
            .toString()
            .toRequestBody("application/json; charset=UTF-8".toMediaType())

        repeat(3) { index ->
            headersAt.set(0L)
            val started = System.nanoTime()
            @Suppress("UNCHECKED_CAST")
            val result = method.invoke(
                GeminiClient,
                "test-key",
                "test-model",
                requestBody,
                35_000,
                null as Context?
            ) as Pair<Int, String>
            val finished = System.nanoTime()
            val firstMs = (headersAt.get() - started) / 1_000_000.0
            val fullMs = (finished - started) / 1_000_000.0
            assertEquals(200, result.first)
            assertTrue(result.second.contains("true"))
            println("JARVIS_BASELINE run=${index + 1} first_response_ms=${"%.1f".format(firstMs)} full_response_ms=${"%.1f".format(fullMs)}")
        }
    }

    private fun installClient(client: OkHttpClient) {
        val field = GeminiClient::class.java.declaredFields.first {
            it.name.contains("httpClient") && Lazy::class.java.isAssignableFrom(it.type)
        }
        field.isAccessible = true
        delegateField = field
        originalDelegate = field.get(GeminiClient)
        setDelegate(
            object : Lazy<OkHttpClient> {
                override val value: OkHttpClient get() = client
                override fun isInitialized(): Boolean = true
            }
        )
    }

    private class DelayedResponseBody(
        payload: String,
        private val firstReadDelayMs: Long,
        private val laterReadDelayMs: Long
    ) : ResponseBody() {
        private val bytes = payload.toByteArray(Charsets.UTF_8)
        private var offset = 0
        private var firstRead = true
        private val delegate = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset >= bytes.size) return -1L
                if (firstRead) {
                    Thread.sleep(firstReadDelayMs)
                    firstRead = false
                } else {
                    Thread.sleep(laterReadDelayMs)
                }
                val count = minOf(byteCount, (bytes.size - offset).toLong()).toInt()
                sink.write(bytes, offset, count)
                offset += count
                return count.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        private val buffered = delegate.buffer()

        override fun contentType() = "application/json; charset=UTF-8".toMediaType()
        override fun contentLength(): Long = bytes.size.toLong()
        override fun source(): BufferedSource = buffered
    }
}
