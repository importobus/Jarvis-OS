package com.jarvis.os

/** Deterministic relative reminders; preserves original reminder text and rejects out-of-range times. */
internal object QuickReminderParser {
    private val prefix = Regex("^(?:ذكرني|اذكرني|فكرني|نبهني|ذكّرني)\\s+بعد\\s+|^remind\\s+me\\s+in\\s+", RegexOption.IGNORE_CASE)
    private val numeric = Regex("^([0-9٠-٩۰-۹]+)\\s*(دقيقة|دقيقه|دقائق|دقايق|د|ساعة|ساعه|ساعات|س|minutes?|mins?|hours?|hrs?|h)(?=\\s|$)\\s*(.*)$", RegexOption.IGNORE_CASE)
    private val words = listOf("ثلاث ساعات" to 180L,"ربع ساعة" to 15L,"ربع ساعه" to 15L,"نصف ساعة" to 30L,"نصف ساعه" to 30L,"نص ساعة" to 30L,"نص ساعه" to 30L,"دقيقتين" to 2L,"ساعتين" to 120L,"ساعة" to 60L,"ساعه" to 60L)
    fun parse(raw: String, nowMs: Long): Pair<Long,String>? {
        val text = raw.trim(); val start = prefix.find(text) ?: return null
        val rest = text.substring(start.range.last+1).trim()
        val match = numeric.matchEntire(rest)
        val (minutes,title) = if (match != null) {
            val amount = match.groupValues[1].map { if(it in '٠'..'٩') '0'+(it-'٠') else if(it in '۰'..'۹') '0'+(it-'۰') else it }.joinToString("").toLongOrNull() ?: return null
            val unit = match.groupValues[2].lowercase(java.util.Locale.ROOT)
            val hours = unit in setOf("ساعة","ساعه","ساعات","س","hour","hours","hr","hrs","h")
            if (amount !in 1..(if(hours) 720L else 10080L)) return null
            (amount * if(hours) 60L else 1L) to match.groupValues[3].trim()
        } else {
            val word = words.firstOrNull { rest == it.first || rest.startsWith(it.first+" ") } ?: return null
            word.second to rest.removePrefix(word.first).trim()
        }
        val delta = minutes * 60_000L
        if(nowMs < 0 || nowMs > Long.MAX_VALUE-delta) return null
        return nowMs+delta to title.ifEmpty { "تذكير بعد $minutes دقيقة" }
    }
}
