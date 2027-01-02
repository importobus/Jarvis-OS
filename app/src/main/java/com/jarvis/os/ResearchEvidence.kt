package com.jarvis.os

import java.security.MessageDigest
import java.util.Date
import java.util.TimeZone
import java.text.SimpleDateFormat
import java.util.Locale

/** A capture is user-reviewed evidence, not a verified factual assertion. */
internal data class ResearchEvidence(val url:String,val title:String,val text:String,val capturedAt:Long,val method:String) {
    fun export(reviewed:String):String? {
        val safe=ResearchUrlPolicy.parse(url) ?: return null
        if(reviewed.isBlank() || reviewed.length>WorkspacePolicy.LIMIT || capturedAt<=0) return null
        val date=SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",Locale.ROOT).apply{timeZone=TimeZone.getTimeZone("UTC")}.format(Date(capturedAt))
        val hash=MessageDigest.getInstance("SHA-256").digest(reviewed.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
        val mode=if(reviewed==text) "full capture" else "selected/edited by user"
        val out="Source: $safe\nTitle: ${title.replace(Regex("[\\r\\n]")," ").take(160)}\nCaptured: $date • $method • $mode\nSHA256 (reviewed excerpt): $hash\n$reviewed"
        return out.takeIf{it.length<=WorkspacePolicy.LIMIT}
    }
}

internal object ResearchReadPolicy {
    const val MAX_BYTES=524_288L
    const val MAX_TEXT=6500
    fun allowedMime(mime:String?)=mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) in setOf("text/html","text/plain","application/xhtml+xml")
    // Prioritize human-readable content; never execute scripts or load referenced assets.
    fun removeActiveMarkup(html:String):String=html.replace(Regex("(?is)<(script|style|noscript|template)\\b[^>]*>.*?</\\1\\s*>")," ")
        .replace(Regex("(?s)<!--.*?-->")," ")
}
