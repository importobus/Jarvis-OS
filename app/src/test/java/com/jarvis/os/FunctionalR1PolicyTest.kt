package com.jarvis.os

import org.junit.Test
import org.junit.Assert.*
import com.jarvis.os.LocalRecipePolicy.State
import com.jarvis.os.LocalRecipePolicy.Verb
import com.jarvis.os.LocalRecipePolicy.Step

class FunctionalR1PolicyTest {
    private fun valid(text: String) = (LocalRecipePolicy.parse(text) as LocalRecipePolicy.Parsed.Valid).command
    @Test fun teachParsesArabicDiacritics() {
        val cmd = valid("علّم وصفة صباح: حالة الجوال؛ الردود المعلقة؛ التذكيرات")
        assertEquals(Verb.TEACH, cmd.verb)
        assertEquals(listOf(Step.HEALTH, Step.PENDING_REPLIES, Step.REMINDERS), cmd.steps)
    }
    @Test fun arbitraryExternalActionRejected() {
        assertTrue(LocalRecipePolicy.parse("علّم وصفة س: حالة الجوال؛ ارسل إلى أحمد: مرحبا") is LocalRecipePolicy.Parsed.Invalid)
    }
    @Test fun rawCommandNotRoute() {
        assertSame(LocalRecipePolicy.Parsed.Other, LocalRecipePolicy.parse("كيف أشغل وصفة؟"))
    }
    @Test fun missingDefinitionRejected() {
        assertTrue(LocalRecipePolicy.parse("علّم وصفة صباح") is LocalRecipePolicy.Parsed.Invalid)
    }
    @Test fun stateTransitions() {
        assertFalse(LocalRecipePolicy.canApprove(State.DRAFT))
        assertTrue(LocalRecipePolicy.canApprove(State.DRY_RUN))
        assertFalse(LocalRecipePolicy.canRun(State.DRY_RUN))
        assertTrue(LocalRecipePolicy.canRun(State.VERIFIED))
        assertFalse(LocalRecipePolicy.canTest(State.VERIFIED))
    }
    @Test fun runCannotOverrideDefinition() {
        assertTrue(LocalRecipePolicy.parse("شغل وصفة صباح: الحملة") is LocalRecipePolicy.Parsed.Invalid)
    }
    @Test fun storedUnknownStepRejected() {
        assertNull(LocalRecipePolicy.decode("HEALTH|SEND_MESSAGE"))
        assertEquals(listOf(Step.HEALTH), LocalRecipePolicy.decode("HEALTH"))
    }
    @Test fun listAndEnglishRun() {
        assertEquals(Verb.LIST, valid("قائمة الوصفات").verb)
        assertEquals(Verb.RUN, valid("run recipe daily").verb)
    }
    private val now = 100000L
    private val ttl = 1000L
    private fun target(key: String, handle: String = "0", name: String = "أحمد", time: Long = now) =
        FunctionalSafetyPolicy.ReplyTarget(key, name, handle, time)
    private fun choose(items: List<FunctionalSafetyPolicy.ReplyTarget>, handle: String? = null, name: String = "أحمد") =
        FunctionalSafetyPolicy.selectReply(items, name, handle, now, ttl)
    @Test fun exactFreshTarget() = assertEquals("a", choose(listOf(target("a"))))
    @Test fun profileNeverFallsBack() = assertNull(choose(listOf(target("a", "1")), "0"))
    @Test fun ambiguityAcrossKeysBlocked() = assertNull(choose(listOf(target("a"), target("b"))))
    @Test fun profileScopedTarget() = assertEquals("a", choose(listOf(target("a"), target("b","1")), "0"))
    @Test fun staleAndFutureTargetsBlocked() = assertNull(choose(listOf(target("a",time=now-ttl-1), target("b",time=now+1))))
    @Test fun partialNameBlocked() = assertNull(choose(listOf(target("a",name="أحمد علي"))))
    @Test fun loopbackAllowed() {
        assertEquals("http://127.0.0.1:8080", FunctionalSafetyPolicy.localBridgeUrl("http://127.0.0.1:8080/"))
        assertEquals("http://[::1]:8080", FunctionalSafetyPolicy.localBridgeUrl("http://[::1]:8080"))
    }
    @Test fun remoteAndMalformedRejected() {
        listOf("http://10.0.0.2:8080", "http://localhost:8080", "http://127.0.0.1:8080/api",
            "http://127.0.0.1:8080?x=y", "http://u@127.0.0.1:8080", "http://127.0.0.1",
            "http://127.0.0.1:8080#x", "https://127.0.0.1:8080").forEach { assertNull(it, FunctionalSafetyPolicy.localBridgeUrl(it)) }
    }
    @Test fun campaignCannotRestartTerminalState() {
        assertFalse(FunctionalSafetyPolicy.canStartCampaign("DONE"))
        assertFalse(FunctionalSafetyPolicy.canStartCampaign("CANCELLED"))
        assertTrue(FunctionalSafetyPolicy.canStartCampaign("PAUSED"))
    }

    @Test fun replyTargetsRemainScopedToAppAndAccount() {
        val wa = FunctionalSafetyPolicy.ReplyTarget("wa", "same", "primary", 1000L, "com.whatsapp")
        val telegram = wa.copy(key = "tg", packageName = "org.telegram.messenger")
        val twin = wa.copy(key = "twin", handle = "twin")
        val targets = listOf(wa, telegram, twin)
        assertEquals("wa", FunctionalSafetyPolicy.selectReply(targets, "same", "primary", 1001L, 100L, "com.whatsapp"))
        assertEquals("tg", FunctionalSafetyPolicy.selectReply(targets, "same", "primary", 1001L, 100L, "org.telegram.messenger"))
        assertNull(FunctionalSafetyPolicy.selectReply(targets, "same", "primary", 1001L, 100L))
        assertNull(FunctionalSafetyPolicy.selectReply(targets, "sam", "primary", 1001L, 100L, "com.whatsapp"))
        assertNull(FunctionalSafetyPolicy.selectReply(targets, "same", "primary", 1101L, 100L, "com.whatsapp"))
        assertNull(FunctionalSafetyPolicy.selectReply(targets, "same", "primary", 1001L, 100L, "com.instagram.android"))
    }
    @Test fun repostCannotChangeReplyConversationIdentity() {
        val target = FunctionalSafetyPolicy.ReplyTarget("key", "same", "primary", 1000L, "com.whatsapp")
        assertTrue(FunctionalSafetyPolicy.sameReplyConversation(target, target.copy(timestamp = 1001L)))
        assertFalse(FunctionalSafetyPolicy.sameReplyConversation(target, target.copy(sender = "different")))
        assertFalse(FunctionalSafetyPolicy.sameReplyConversation(target, target.copy(handle = "twin")))
        assertFalse(FunctionalSafetyPolicy.sameReplyConversation(target, target.copy(packageName = "com.whatsapp.w4b")))
        assertFalse(FunctionalSafetyPolicy.sameReplyConversation(target, target.copy(key = "different")))
    }
}
