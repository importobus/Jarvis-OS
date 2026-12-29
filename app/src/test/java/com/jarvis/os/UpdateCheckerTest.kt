package com.jarvis.os

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun isNewerVersion_handlesSemverAndPrefix() {
        assertTrue(UpdateChecker.isNewerVersion("2.0.0", "v2.1.0"))
        assertTrue(UpdateChecker.isNewerVersion("2.1.0.5", "2.1.0.12"))
        assertTrue(UpdateChecker.isNewerVersion("1.9.9", "2.0.0"))
        assertFalse(UpdateChecker.isNewerVersion("2.1.0", "v2.1.0"))
        assertFalse(UpdateChecker.isNewerVersion("2.1.0", "2.0.9"))
        assertFalse(UpdateChecker.isNewerVersion("2.1.0", ""))
    }
}
