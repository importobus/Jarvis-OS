package com.jarvis.os.ai

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class ChatGptOAuthTransactionTest {
    @Test fun pkceUsesSha256AndUniqueRandomSecrets() {
        val a = ChatGptOAuthTransaction.begin(1000)
        val b = ChatGptOAuthTransaction.begin(1000)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(a.verifier.toByteArray(Charsets.US_ASCII))
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        assertEquals(expected, a.challenge)
        assertNotEquals(a.state, b.state)
        assertNotEquals(a.verifier, b.verifier)
        assertNotEquals(a.nonce, b.nonce)
    }

    @Test fun callbackIsSingleUseEvenIfFirstAttemptInvalid() {
        val t = ChatGptOAuthTransaction.begin(1000)
        assertFalse(t.consumeCallback("incorrect", 1001))
        assertFalse(t.consumeCallback(t.state, 1002))
    }

    @Test fun validCallbackAcceptedOnlyOnce() {
        val t = ChatGptOAuthTransaction.begin(1000)
        assertTrue(t.consumeCallback(t.state, 1001))
        assertFalse(t.consumeCallback(t.state, 1002))
    }

    @Test fun expiredOrClockRollbackRejected() {
        val expired = ChatGptOAuthTransaction.begin(1000)
        assertFalse(expired.consumeCallback(expired.state, 1000 + ChatGptOAuthTransaction.EXPIRY_MS + 1))
        val rollback = ChatGptOAuthTransaction.begin(1000)
        assertFalse(rollback.consumeCallback(rollback.state, 999))
    }
}
