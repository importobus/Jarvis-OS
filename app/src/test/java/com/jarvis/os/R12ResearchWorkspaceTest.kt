package com.jarvis.os

import org.junit.Test
import org.junit.Assert.*
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest

class R12ResearchWorkspaceTest {
    private val key=SecretKeySpec(ByteArray(32){it.toByte()},"AES")
    @Test fun encryptedRoundTrip(){
        val input=WorkspaceSnapshot("قرار ١٢","English 😀",true,1234)
        val bytes=WorkspaceCheckpointCodec.encode(input,key)
        assertEquals(input,WorkspaceCheckpointCodec.decode(bytes,key))
        assertFalse(bytes.toString(Charsets.UTF_8).contains(input.first))
        assertFalse(bytes.contentEquals(WorkspaceCheckpointCodec.encode(input,key)))
    }
    @Test fun tamperRejected(){
        val bytes=WorkspaceCheckpointCodec.encode(WorkspaceSnapshot("a","b",false,1),key)
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        assertTrue(runCatching{WorkspaceCheckpointCodec.decode(bytes,key)}.isFailure)
    }
    @Test fun wrongKeyAndTruncationRejected(){
        val bytes=WorkspaceCheckpointCodec.encode(WorkspaceSnapshot("a","b",false,1),key)
        assertTrue(runCatching{WorkspaceCheckpointCodec.decode(bytes,SecretKeySpec(ByteArray(32),"AES"))}.isFailure)
        assertTrue(runCatching{WorkspaceCheckpointCodec.decode(bytes.copyOf(20),key)}.isFailure)
    }
    @Test fun lengthBounds(){
        assertTrue(runCatching{WorkspaceCheckpointCodec.encode(WorkspaceSnapshot("a".repeat(8001),"",false,1),key)}.isFailure)
        val max=WorkspaceSnapshot("ع".repeat(8000),"界".repeat(8000),true,1)
        assertEquals(max,WorkspaceCheckpointCodec.decode(WorkspaceCheckpointCodec.encode(max,key),key))
        assertNull(WorkspacePolicy.append("a".repeat(7999),"b"))
        assertEquals("a\nb",WorkspacePolicy.append("a","b"))
        assertNull(WorkspacePolicy.append("a"," "))
    }
    @Test fun evidenceContainsExactSourceAndExcerptDigest(){
        val t="نص مختار"
        val result=ResearchEvidence("https://example.com/a","A\nB","full text",1000,"stateless HTTPS read").export(t)!!
        val hash=MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
        assertTrue(result.contains("Source: https://example.com/a"))
        assertTrue(result.contains("Title: A B"))
        assertTrue(result.contains("selected/edited by user"))
        assertTrue(result.contains(hash))
        assertTrue(result.endsWith(t))
    }
    @Test fun badEvidenceRejected(){
        assertNull(ResearchEvidence("http://example.com","x","t",1,"test").export("t"))
        assertNull(ResearchEvidence("https://example.com","x","t",1,"test").export(" "))
        assertNull(ResearchEvidence("https://example.com","x","t",1,"test").export("a".repeat(8000)))
    }
    @Test fun staticMimeAndMarkup(){
        assertTrue(ResearchReadPolicy.allowedMime("text/html; charset=utf-8"))
        assertTrue(ResearchReadPolicy.allowedMime("text/plain"))
        assertFalse(ResearchReadPolicy.allowedMime("application/pdf"))
        assertFalse(ResearchReadPolicy.allowedMime(null))
        val cleaned=ResearchReadPolicy.removeActiveMarkup("<p>Keep</p><script>secret()</script><style>css</style><!--comment-->")
        assertTrue(cleaned.contains("Keep"));assertFalse(cleaned.contains("secret"));assertFalse(cleaned.contains("css"));assertFalse(cleaned.contains("comment"))
    }
    @Test fun independentRequestPolicy(){
        assertNull(ResearchTextReader.request("http://example.com"))
        assertNull(ResearchTextReader.request("https://user:pass@example.com"))
        val request=ResearchTextReader.request("https://example.com")!!.request()
        assertNull(request.header("Cookie"));assertNull(request.header("Authorization"))
        assertEquals("no-store",request.header("Cache-Control"))
    }
}
