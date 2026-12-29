package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAssistantPolicyTest {
    @Test
    fun ordinaryQuestion_isBlockedOnlyInOfflineMode() {
        assertTrue(OfflineAssistantPolicy.shouldBlockCloudFallback(true, "ما سعر الصرف؟"))
        assertFalse(OfflineAssistantPolicy.shouldBlockCloudFallback(false, "ما سعر الصرف؟"))
    }

    @Test
    fun explicitCloudPrefix_isTheOnlyOrdinaryCloudOptIn() {
        assertEquals("ما سعر الصرف؟", OfflineAssistantPolicy.extractCloudPrompt("سحابي: ما سعر الصرف؟"))
        assertEquals("today's weather", OfflineAssistantPolicy.extractCloudPrompt("Cloud: today's weather"))
        assertFalse(
            OfflineAssistantPolicy.shouldBlockCloudFallback(
                true,
                "سحابي: ما سعر الصرف؟",
                explicitLocalPrompt = false
            )
        )
        assertEquals("ما سعر الصرف؟", OfflineAssistantPolicy.withoutCloudPrefix("سحابي: ما سعر الصرف؟"))
    }

    @Test
    fun emptyOrPrefixedLookalike_doesNotGrantCloudAccess() {
        assertNull(OfflineAssistantPolicy.extractCloudPrompt("سحابي:"))
        assertNull(OfflineAssistantPolicy.extractCloudPrompt("سحابي"))
        assertTrue(OfflineAssistantPolicy.shouldBlockCloudFallback(true, "سحابي:"))
        assertTrue(OfflineAssistantPolicy.shouldBlockCloudFallback(true, "سحاب: مرحبا"))
    }

    @Test
    fun explicitLocalPrompt_isNotMistakenForCloudFallback() {
        assertFalse(
            OfflineAssistantPolicy.shouldBlockCloudFallback(
                true,
                "محلي: رتب مهام اليوم",
                explicitLocalPrompt = true
            )
        )
    }
}
