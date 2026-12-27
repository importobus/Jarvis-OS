package com.jarvis.os.ai

import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class ChatGptAuthorizationRequestTest {
    private fun query(url: String): Map<String, String> =
        URI(url).rawQuery.split('&').associate {
            val pair = it.split('=', limit = 2)
            URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair[1], "UTF-8")
        }

    @Test fun initialRegistrationHasCorrectScopeAndIdentity() {
        val t = ChatGptOAuthTransaction.begin(1000)
        val q = query(ChatGptAuthorizationRequest.url(
            t, ChatGptAuthorizationRequest.DYNAMIC_CLIENT_ID,
            "http://127.0.0.1:32100/auth/callback",
            "urn:uuid:aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        ))
        assertEquals("dynamic_agent_client", q["client_id"])
        assertEquals("JARVIS OS", q["agent_name_hint"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals(t.challenge, q["code_challenge"])
        assertEquals(t.state, q["state"])
        assertEquals(t.nonce, q["nonce"])
        assertTrue(q["scope"]!!.contains("chatgpt.tokens.use.direct"))
        assertEquals("https://api.openai.com/v1", q["resource"])
    }

    @Test fun returningClientDoesNotReregister() {
        val t = ChatGptOAuthTransaction.begin(1000)
        val q = query(ChatGptAuthorizationRequest.url(
            t, "oaiapp_registered",
            "http://127.0.0.1:32100/auth/callback",
            "urn:uuid:aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            "previous_id_token"
        ))
        assertEquals("oaiapp_registered", q["client_id"])
        assertFalse(q.containsKey("agent_name_hint"))
        assertEquals("previous_id_token", q["id_token_hint"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectNonLoopbackRedirect() {
        ChatGptAuthorizationRequest.url(
            ChatGptOAuthTransaction.begin(), "oaiapp_test",
            "https://example.org/auth/callback", "urn:uuid:abc"
        )
    }
}
