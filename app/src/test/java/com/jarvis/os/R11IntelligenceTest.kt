package com.jarvis.os

import org.junit.Test
import org.junit.Assert.*
import org.json.JSONObject
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

class R11IntelligenceTest {
    @Test fun normalizedArabicRecall() {
        val items=listOf(RecallCandidate(1,"سعر العبوة ١٢","decision",1),RecallCandidate(2,"تسعير آخر","general",2))
        assertEquals(listOf(1L),RecallPolicy.rank("سِعْر العبوه 12",items).map{it.id})
        assertTrue(RecallPolicy.rank("%%",items).isEmpty())
        assertEquals(listOf(1L),RecallPolicy.rank("سعر",items).map{it.id})
    }
    @Test fun exactPhraseWinsOverPartial() {
        val items=listOf(RecallCandidate(1,"قرار الشحن اليوم","decision",1),RecallCandidate(2,"الشحن بعد قرار","general",100))
        assertEquals(listOf(1L,2L),RecallPolicy.rank("قرار الشحن",items).map{it.id})
    }
    @Test fun jniStubNotSelectable(){assertFalse(LocalLlmJniStubBackend.isAvailable())}
    @Test fun ollamaProtocolAndConfirmedUnload() {
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val seen=mutableListOf<Pair<String,JSONObject>>()
        server.createContext("/") { e ->
            val path=e.requestURI.path
            val raw=e.requestBody.bufferedReader().use{it.readText()}
            if(raw.isNotBlank()) synchronized(seen){seen.add(path to JSONObject(raw))}
            val (code,data)=when(path){
                "/api/tags" -> 200 to """{"models":[]}"""
                "/api/chat" -> 200 to """{"message":{"content":"جواب محلي"}}"""
                "/api/generate" -> 200 to """{"done_reason":"unload"}"""
                else -> 404 to "{}"
            }
            val bytes=data.toByteArray();e.sendResponseHeaders(code,bytes.size.toLong());e.responseBody.use{it.write(bytes)}
        }
        server.start()
        try {
            val backend=LocalLlmHttpBridge{"http://127.0.0.1:${server.address.port}"}
            assertTrue(backend.isAvailable())
            val result=backend.infer(LocalLlmRequest("اختبار")) as LocalLlmResult.Success
            assertEquals("جواب محلي",result.text)
            assertEquals("HTTP_BRIDGE/ollama",result.backendName)
            assertTrue(result.unloadedImmediately)
            assertEquals(listOf("/api/chat","/api/generate"),seen.map{it.first})
            assertEquals(LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M.ollamaTag,seen[1].second.getString("model"))
            assertEquals(0,seen[0].second.getInt("keep_alive"))
        } finally { server.stop(0) }
    }
    @Test fun openAiBridgeDoesNotClaimRamUnloaded() {
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") { e ->
            val (code,data)=when(e.requestURI.path){
                "/health" -> 200 to "{}"
                "/v1/chat/completions" -> 200 to """{"choices":[{"message":{"content":"ok"}}]}"""
                else -> 404 to "{}"
            }
            e.requestBody.close()
            val b=data.toByteArray();e.sendResponseHeaders(code,b.size.toLong());e.responseBody.use{it.write(b)}
        }
        server.start()
        try {
            val backend=LocalLlmHttpBridge{"http://127.0.0.1:${server.address.port}"}
            assertTrue(backend.isAvailable())
            val result=backend.infer(LocalLlmRequest("test")) as LocalLlmResult.Success
            assertFalse(result.unloadedImmediately)
            assertFalse(backend.unload())
        } finally {server.stop(0)}
    }
    @Test fun whisperUsesSeparatePort(){assertEquals("http://127.0.0.1:8081/inference",LocalWhisperBridgeClient.INFERENCE_URL)}
    @Test fun rejectsNonLoopback(){assertFalse(LocalLlmHttpBridge{"https://example.com"}.isAvailable())}
}
