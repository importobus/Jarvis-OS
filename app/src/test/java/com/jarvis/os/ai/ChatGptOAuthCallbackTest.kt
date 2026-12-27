package com.jarvis.os.ai

import org.junit.Assert.*
import org.junit.Test

class ChatGptOAuthCallbackTest {
    @Test fun dynamicRegistrationReturnsIssuedClient() {
        val t = ChatGptOAuthTransaction.begin(1000)
        val r = ChatGptOAuthCallback.parse(
            "state=${t.state}&code=abc&client_id=oaiapp_test",
            t, ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID, 1001
        )
        assertEquals("oaiapp_test", r.issuedClientId)
        assertEquals("abc", r.code)
    }

    @Test fun returningClientCanOmitClientId() {
        val t = ChatGptOAuthTransaction.begin(1000)
        val r = ChatGptOAuthCallback.parse("state=${t.state}&code=abc", t, "oaiapp_test", 1001)
        assertEquals("oaiapp_test", r.issuedClientId)
    }

    @Test fun rejectMismatchedClientAndReplay() {
        val t = ChatGptOAuthTransaction.begin(1000)
        assertFails { ChatGptOAuthCallback.parse(
            "state=${t.state}&code=abc&client_id=wrong", t, "oaiapp_test", 1001
        ) }
        assertFails { ChatGptOAuthCallback.parse(
            "state=${t.state}&code=abc", t, "oaiapp_test", 1002
        ) }
    }

    @Test fun rejectDuplicateState() {
        val t = ChatGptOAuthTransaction.begin(1000)
        assertFails { ChatGptOAuthCallback.parse(
            "state=${t.state}&state=${t.state}&code=abc", t, "oaiapp_test", 1001
        ) }
    }

    private inline fun assertFails(block: () -> Unit) {
        try { block(); fail("Expected rejection") }
        catch (_: IllegalArgumentException) { /* expected */ }
    }
}
