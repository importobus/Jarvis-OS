package com.jarvis.os

import com.jarvis.os.ui.cp07.Cp07FpsTier
import com.jarvis.os.ui.cp07.Cp07SystemState

/** The four destinations are kept stable while the XML controllers are migrated incrementally. */
enum class LiquidPage(val legacyIndex: Int, val arabicLabel: String, val englishLabel: String) {
    CORE(0, "الديناميك", "Dynamic / Core"),
    WHATSAPP(1, "واتساب", "Messages"),
    TOOLS(2, "الأدوات", "Tools"),
    SYSTEM(3, "النظام", "System");

    companion object {
        fun fromLegacyIndex(index: Int): LiquidPage =
            values().firstOrNull { it.legacyIndex == index } ?: CORE
    }
}

enum class LiquidHomeEventKind {
    CHAT,
    THINKING,
    STATUS,
    VOICE_TEXT,
    APPROVAL,
    CORE_STATE,
    AUDIO
}

/**
 * A small bridge event contract. It deliberately contains no View or Compose types so the
 * existing HomeTabController can remain the owner of command execution and safety policy.
 */
data class LiquidHomeEvent(
    val kind: LiquidHomeEventKind,
    val text: String = "",
    val isUser: Boolean = false,
    val isError: Boolean = false,
    val coreState: Cp07SystemState = Cp07SystemState.IDLE,
    val audioRms: Float = 0f,
    val audioGeneration: Long = 0L,
    val corePresentation: CoreC7PresentationSpec? = null
)

data class LiquidChatMessage(
    val id: Long,
    val text: String,
    val isUser: Boolean,
    val isError: Boolean = false
)

/**
 * Result of the controller-owned AI write. The two write flags make a partial failure visible
 * instead of letting a Boolean collapse “key saved” and “configuration saved” into one outcome.
 */
data class AiConfigSaveResult(
    val success: Boolean,
    val message: String,
    val apiKeyWriteCompleted: Boolean = false,
    val configWriteCompleted: Boolean = false
)

/** A read model assembled off the UI thread from the existing SQLite repositories. */
data class LiquidDashboard(
    val memoryCount: Int = 0,
    val taskCount: Int = 0,
    val unhandledCount: Int = 0,
    val primaryGroups: Int = 0,
    val twinGroups: Int = 0,
    val recentMemories: List<MemoryItem> = emptyList(),
    val tasks: List<ScheduledTask> = emptyList(),
    val pendingReplies: List<PendingReplyItem> = emptyList(),
    val activeCampaign: StatusCampaign? = null,
    val campaignDone: Int = 0,
    val campaignTotal: Int = 0,
    val health: HealthSnapshot? = null,
    val offlineMode: Boolean = true
) {
    val campaignFraction: Float
        get() = LiquidPresentationPolicy.campaignFraction(campaignDone, campaignTotal)
}

data class LiquidUiState(
    val selectedPage: LiquidPage = LiquidPage.CORE,
    val messages: List<LiquidChatMessage> = emptyList(),
    val thinking: String? = null,
    val status: String? = null,
    val pendingPrompt: String? = null,
    val coreState: Cp07SystemState = Cp07SystemState.IDLE,
    val commandText: String = "",
    val dashboard: LiquidDashboard = LiquidDashboard(),
    val loadError: String? = null,
    val historyError: String? = null,
    val corePresentation: CoreC7PresentationSpec = CoreC7PresentationSpec()
)

/** Pure policies shared by Compose and JVM regression tests. */
object LiquidPresentationPolicy {
    fun campaignFraction(done: Int, total: Int): Float {
        if (total <= 0) return 0f
        return (done.coerceIn(0, total).toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    fun supportsOpenGlEs3(requestedVersion: Int): Boolean = requestedVersion >= 0x00030000

    fun shouldUseGpu(
        zeroGpuOverride: Boolean,
        reducedMotion: Boolean,
        powerSaveMode: Boolean
    ): Boolean = !zeroGpuOverride && !reducedMotion && !powerSaveMode

    fun boundedAudioRms(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    fun shouldAcceptAudio(
        eventGeneration: Long,
        acceptedGeneration: Long,
        resumed: Boolean
    ): Boolean = resumed && eventGeneration >= acceptedGeneration

    fun fpsTierFor(
        state: Cp07SystemState,
        audioRms: Float,
        active: Boolean
    ): Cp07FpsTier {
        if (!active || state == Cp07SystemState.SLEEP_TUCKED ||
            state == Cp07SystemState.THERMAL_GUARD
        ) return Cp07FpsTier.STATIC_SLEEP_0
        val speaking = state == Cp07SystemState.LISTENING ||
            state == Cp07SystemState.SPEAKING ||
            state == Cp07SystemState.THINKING ||
            state == Cp07SystemState.XRAY_LENS
        return if (speaking || boundedAudioRms(audioRms) > 0.02f) {
            Cp07FpsTier.ACTIVE_60
        } else {
            Cp07FpsTier.IDLE_24
        }
    }

    /** Uses the guard's latched state rather than inventing a second set of UI thresholds. */
    fun healthAlertNeeded(health: HealthSnapshot?): Boolean =
        health != null && (
            health.hardStop || !health.ok || health.overridden || health.voltageWarning ||
                health.thermalLatched || health.lowBatteryLatched || health.lowVoltageLatched
        )

    fun coreStateForDashboard(dashboard: LiquidDashboard, current: Cp07SystemState): Cp07SystemState {
        val health = dashboard.health
        if (current == Cp07SystemState.SLEEP_TUCKED) return current
        return when {
            health == null -> {
                if (dashboard.offlineMode && dashboard.unhandledCount > 0 && current == Cp07SystemState.IDLE) {
                    Cp07SystemState.OFFLINE_LOCAL
                } else current
            }
            health.hardStop || health.thermalLatched -> Cp07SystemState.THERMAL_GUARD
            health.lowVoltageLatched || health.voltageWarning -> Cp07SystemState.LOW_BATTERY
            health.lowBatteryLatched -> Cp07SystemState.LOW_BATTERY
            !health.ok && !health.overridden -> Cp07SystemState.THERMAL_GUARD
            dashboard.offlineMode && dashboard.unhandledCount > 0 && current == Cp07SystemState.IDLE ->
                Cp07SystemState.OFFLINE_LOCAL
            else -> current
        }
    }
}
