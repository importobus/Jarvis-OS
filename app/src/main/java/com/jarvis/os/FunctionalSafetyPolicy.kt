package com.jarvis.os

import java.net.URI

object FunctionalSafetyPolicy {
    data class ReplyTarget(val key: String, val sender: String, val handle: String, val timestamp: Long)
    fun selectReply(targets: List<ReplyTarget>, sender: String, handle: String?, now: Long, ttl: Long): String? {
        if (sender.isBlank() || ttl <= 0) return null
        return targets.filter { it.sender == sender && (handle.isNullOrBlank() || it.handle == handle)
            && it.timestamp in (now - ttl)..now }.map { it.key }.distinct().singleOrNull()
    }
    /** Only explicit loopback endpoints, no DNS, credentials, path, query, fragment or proxy. */
    fun localBridgeUrl(raw: String): String? = runCatching {
        val u = URI(raw.trim())
        if(u.scheme != "http" || u.host !in listOf("127.0.0.1", "[::1]") ||
            u.port !in 1..65535 || u.userInfo != null || u.rawQuery != null ||
            u.rawFragment != null || u.rawPath !in listOf("", "/")) null
        else "http://${u.host}:${u.port}"
    }.getOrNull()
    fun canStartCampaign(status: String) = status in setOf("DRAFT", "PENDING", "READY", "PAUSED", "RUNNING")
}
