package com.jarvis.os

import jarvis.core.AliasResolver
import jarvis.core.Approval
import jarvis.core.Contact
import jarvis.core.Decision
import jarvis.core.DeviceState
import jarvis.core.Origin
import jarvis.core.PolicyGate
import jarvis.core.Request
import jarvis.core.Resolution
import jarvis.core.TextNorm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisCoreTest {
    @Test
    fun textNormNormalizesArabicAndDigits() {
        assertEquals("علي 3", TextNorm.key("عَـلِـى ٣"))
        assertEquals("احمد", TextNorm.key("أحمد"))
    }

    @Test
    fun aliasResolverHandlesExactAndAmbiguous() {
        val contacts = listOf(
            Contact("1", "Ali ❤️"),
            Contact("2", "Ali 🔧"),
            Contact("3", "محمد صالح")
        )
        val resolver = AliasResolver(contacts, mapOf("خيو" to "3"))
        val exact = resolver.resolve("Ali ❤️")
        assertTrue(exact is Resolution.Unique)
        assertEquals("1", (exact as Resolution.Unique).contact.id)

        val aliasHit = resolver.resolve("خيو")
        assertTrue(aliasHit is Resolution.Unique)
        assertEquals("3", (aliasHit as Resolution.Unique).contact.id)

        val ambig = resolver.resolve("Ali")
        assertTrue(ambig is Resolution.Ambiguous)

        val notFound = resolver.resolve("   ")
        assertTrue(notFound is Resolution.NotFound)
    }

    @Test
    fun policyGateEnforcesSafetyAndTtlAndSingleUse() {
        val c = Contact("1", "خيو")
        val req = Request(
            action = "SEND_MESSAGE",
            origin = Origin.USER,
            target = Resolution.Unique(c),
            payload = "سلام",
            modelConfidence = 1.0
        )
        val okDevice = DeviceState(healthOk = true, killSwitch = false)

        // Kill switch always refuses
        val killDec = PolicyGate.decide(req, DeviceState(healthOk = true, killSwitch = true), null, 1_000L)
        assertEquals(Decision.Refuse("kill_switch"), killDec)

        // Untrusted content always refuses
        val untrustedDec = PolicyGate.decide(req.copy(origin = Origin.UNTRUSTED_CONTENT), okDevice, null, 1_000L)
        assertEquals(Decision.Refuse("content_is_not_a_command"), untrustedDec)

        // First call asks for confirmation
        val first = PolicyGate.decide(req, okDevice, null, 1_000L)
        assertTrue(first is Decision.Confirm)
        val token = (first as Decision.Confirm).token

        // Valid approval within MAX_APPROVAL_TTL_MS executes
        val exec = PolicyGate.decide(req, okDevice, Approval(token, 61_000L), 1_000L)
        assertEquals(Decision.Execute, exec)

        // Replayed consumed token is rejected (re-prompts confirm)
        val replay = PolicyGate.decide(req, okDevice, Approval(token, 61_000L), 1_000L, setOf(token))
        assertTrue(replay is Decision.Confirm)

        // Excessive TTL > MAX_APPROVAL_TTL_MS is rejected
        val tooLong = PolicyGate.decide(req, okDevice, Approval(token, 1_000L + PolicyGate.MAX_APPROVAL_TTL_MS + 1L), 1_000L)
        assertTrue(tooLong is Decision.Confirm)
    }
}
