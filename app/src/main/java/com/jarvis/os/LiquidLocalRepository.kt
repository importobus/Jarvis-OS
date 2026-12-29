package com.jarvis.os

import android.content.Context

/**
 * Read-only Compose adapter over the existing JarvisDb/HealthGuard repositories.
 * No schema or safety policy is duplicated here; all writes still go through the legacy engines.
 */
class LiquidLocalRepository(private val context: Context) {
    private val appContext = context.applicationContext

    fun loadDashboard(): LiquidDashboard {
        val db = JarvisDb.getInstance(appContext)
        val campaign = db.getLatestActiveCampaign()
        val progress = campaign?.let { db.getCampaignProgress(it.id) } ?: (0 to 0)
        val pendingTasks = db.getPendingScheduledTasks()
        return LiquidDashboard(
            memoryCount = db.memoryCount(),
            taskCount = pendingTasks.size,
            unhandledCount = db.unhandledCount(),
            primaryGroups = db.countWaGroups("PRIMARY", onlyEnabled = true),
            twinGroups = db.countWaGroups("TWIN", onlyEnabled = true),
            recentMemories = db.searchMemories("", limit = 6),
            tasks = pendingTasks.take(6),
            pendingReplies = db.getPendingReplies(limit = 6),
            activeCampaign = campaign,
            campaignDone = progress.first,
            campaignTotal = progress.second,
            health = SystemHealthGuard.check(appContext),
            offlineMode = JarvisFeatureFlags.ensureLoaded(appContext).offlineAssistantMode
        )
    }

    fun recentTurns(limit: Int = 12): List<Pair<String, String>> =
        JarvisDb.getInstance(appContext).getRecentChatTurns(limit)
}
