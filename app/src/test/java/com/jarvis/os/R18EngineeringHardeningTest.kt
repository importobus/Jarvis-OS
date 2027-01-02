package com.jarvis.os

import jarvis.core.Approval
import jarvis.core.Contact
import jarvis.core.Decision
import jarvis.core.DeviceState
import jarvis.core.Origin
import jarvis.core.PolicyGate
import jarvis.core.Request
import jarvis.core.Resolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class R18EngineeringHardeningTest {

    @Test
    fun policyGate_blocksReplayedConsumedApprovalToken() {
        val now = 1_000_000L
        val req = Request(
            action = "SEND_MESSAGE",
            target = Resolution.Unique(Contact(id = "1", displayName = "Ali")),
            payload = "مرحبا",
            origin = Origin.USER,
            modelConfidence = 1.0
        )
        val initial = PolicyGate.decide(req, DeviceState(healthOk = true, killSwitch = false), null, now)
        assertTrue(initial is Decision.Confirm)
        val token = (initial as Decision.Confirm).token
        val approval = Approval(token = token, expiresAtMs = now + 60_000L)

        val first = PolicyGate.decide(req, DeviceState(true, false), approval, now + 500L, emptySet())
        assertTrue(first is Decision.Execute)

        val replayed = PolicyGate.decide(req, DeviceState(true, false), approval, now + 1_000L, setOf(token))
        assertTrue(replayed is Decision.Confirm)
    }

    @Test
    fun policyGate_killSwitchRefusesExecution() {
        val req = Request(
            action = "SEND_MESSAGE",
            target = Resolution.Unique(Contact(id = "1", displayName = "Ali")),
            payload = "test",
            origin = Origin.USER,
            modelConfidence = 1.0
        )
        val d = PolicyGate.decide(req, DeviceState(healthOk = true, killSwitch = true), null, 1_000L)
        assertTrue(d is Decision.Refuse)
        assertEquals("kill_switch", (d as Decision.Refuse).reason)
    }

    @Test
    fun automationSupervisor_tokenizedReleasePreventsAbaRelease() {
        AutomationSupervisor.forceClear()
        val first = AutomationSupervisor.tryAcquireHandle("INDEX_GROUPS")
        assertTrue(first != null)
        AutomationSupervisor.forceClear()
        val second = AutomationSupervisor.tryAcquireHandle("INDEX_GROUPS")
        assertTrue(second != null)
        AutomationSupervisor.release("INDEX_GROUPS", first!!.token)
        assertEquals(second!!.token, AutomationSupervisor.currentToken())
        assertEquals("INDEX_GROUPS", AutomationSupervisor.currentOwner())
        AutomationSupervisor.release(second)
        assertEquals(null, AutomationSupervisor.currentOwner())
    }

    @Test
    fun automationSupervisor_unifiedTaskLeaseDoesNotExpireWhileActive() {
        AutomationSupervisor.forceClear()
        val lease = AutomationSupervisor.tryAcquireHandle("UNIFIED_TASK")
        assertTrue(lease != null)
        val snap = AutomationSupervisor.Lease("UNIFIED_TASK", lease!!.token, System.currentTimeMillis() - 3_600_000L, 1_000L)
        assertFalse(snap.isExpired(System.currentTimeMillis()))
        AutomationSupervisor.release(lease)
    }

    @Test
    fun registryAtomicWrite_overwritesCleanlyWithoutTempLeftovers() {
        val dir = Files.createTempDirectory("jarvis-r18-atomic-").toFile()
        try {
            val target = File(dir, "profile.json")
            assertTrue(RegistryAtomicWrite.write(target, "{\"v\":1}"))
            assertEquals("{\"v\":1}", target.readText(Charsets.UTF_8))
            assertTrue(RegistryAtomicWrite.write(target, "{\"v\":2}"))
            assertEquals("{\"v\":2}", target.readText(Charsets.UTF_8))
            val leftovers = dir.listFiles()?.filter { it.name.startsWith("selector-") && it.name.endsWith(".tmp") }.orEmpty()
            assertTrue(leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localSearchPolicy_literalLikeEscapesSqlWildcards() {
        assertEquals("%50!%%", LocalSearchPolicy.literalLike("50%"))
        assertEquals("%VIP!_Group%", LocalSearchPolicy.literalLike("VIP_Group"))
        assertEquals("%a!!b%", LocalSearchPolicy.literalLike("a!b"))
    }
}
