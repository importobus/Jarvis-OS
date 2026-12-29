package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstantCommandPolicyTest {
    @Test
    fun exactCommandsAreRecognized() {
        assertEquals(InstantCommand.STOP, InstantCommandPolicy.parse("وقف"))
        assertEquals(InstantCommand.WAIT, InstantCommandPolicy.parse("انتظر"))
        assertEquals(InstantCommand.CONTINUE, InstantCommandPolicy.parse("كمل"))
        assertEquals(InstantCommand.SILENCE, InstantCommandPolicy.parse("اسكت"))
        assertEquals(InstantCommand.SPEAK, InstantCommandPolicy.parse("احكي"))
        assertEquals(InstantCommand.STOP, InstantCommandPolicy.parse("  وقف\n"))
    }

    @Test
    fun commandWordsEmbeddedInProseDoNotTrigger() {
        val prose = listOf(
            "رجاء وقف",
            "وقف الآن",
            "لا توقف",
            "اسكتني",
            "كمل معي",
            "احكي لي"
        )
        for (input in prose) assertNull(input, InstantCommandPolicy.parse(input))
    }
}
