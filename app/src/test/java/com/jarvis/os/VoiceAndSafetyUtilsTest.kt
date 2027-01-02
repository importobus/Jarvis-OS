package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAndSafetyUtilsTest {
    @Test
    fun voiceErrorMapperCloseCodesAndSilence() {
        assertEquals(VoiceErrorMapper.RecoveryAction.RETRY_BACKOFF, VoiceErrorMapper.mapWebSocketCloseCode(1006).second)
        assertEquals(VoiceErrorMapper.RecoveryAction.RETRY_BACKOFF, VoiceErrorMapper.mapWebSocketCloseCode(1011).second)
        assertEquals(VoiceErrorMapper.RecoveryAction.FALLBACK_MODEL, VoiceErrorMapper.mapWebSocketCloseCode(1008).second)
        assertEquals(VoiceErrorMapper.RecoveryAction.USER_STOP, VoiceErrorMapper.mapWebSocketCloseCode(1000).second)
        assertTrue(VoiceErrorMapper.isSpeechSilence(6))
        assertTrue(VoiceErrorMapper.isSpeechSilence(7))
        assertFalse(VoiceErrorMapper.isSpeechSilence(9))
    }

    @Test
    fun repoSlugValidationRejectsTraversalAndAcceptsValid() {
        assertTrue(SecureVault.isValidGithubRepoSlug("importobus/Jarvis-OS"))
        assertFalse(SecureVault.isValidGithubRepoSlug("../evil/repo"))
        assertFalse(SecureVault.isValidGithubRepoSlug("onlyone"))
        assertFalse(SecureVault.isValidGithubRepoSlug("a/b/c"))
    }

    @Test
    fun smartPhotoCleanerFormatBytes() {
        assertEquals("0 B", SmartPhotoCleaner.formatBytes(0L))
        assertEquals("512 B", SmartPhotoCleaner.formatBytes(512L))
        assertTrue(SmartPhotoCleaner.formatBytes(1024L * 1024L).contains("MB"))
    }
}
