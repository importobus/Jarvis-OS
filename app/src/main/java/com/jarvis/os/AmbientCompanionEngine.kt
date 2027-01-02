package com.jarvis.os

/**
 * Operating mode for the RAM-only ambient companion buffer.
 */
enum class CompanionMode {
    OFF,
    VIDEO_NOTES,
    CHAT_SUMMARY
}

/**
 * Zero-Auto-AI, RAM-only ambient companion buffer.
 * - Never persists observed video/chat text to SQLite or disk.
 * - Caps buffered entries at [MAX_BUFFER_ITEMS] (60) and deduplicates consecutive identical lines.
 * - Only produces a summary prompt on explicit user command via [buildManualSummaryPrompt].
 */
object AmbientCompanionEngine {

    const val MAX_BUFFER_ITEMS = 60
    const val MAX_ENTRY_CHARS = 240
    private const val DEDUPE_WINDOW_SIZE = 12

    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val phoneRegex = Regex("(?<!\\d)(?:\\+|00)[1-9][0-9\\s\\-]{7,16}(?!\\d)|(?<!\\d)7[01378][0-9\\s\\-]{7,9}(?!\\d)|(?<!\\d)\\d{9,15}(?!\\d)")
    private val otpRegex = Regex("(?<!\\d)(?:\\d{4,8}|\\d{3}[\\s\\-]\\d{3})(?!\\d)")

    private val lock = Any()
    private val buffer = ArrayDeque<String>(MAX_BUFFER_ITEMS)
    private val recentEntries = LinkedHashSet<String>()

    @Volatile
    private var mode: CompanionMode = CompanionMode.OFF

    fun arm(newMode: CompanionMode) {
        synchronized(lock) {
            mode = newMode
            if (newMode == CompanionMode.OFF) {
                buffer.clear()
                recentEntries.clear()
            }
        }
    }

    fun disarm() {
        synchronized(lock) {
            mode = CompanionMode.OFF
            buffer.clear()
            recentEntries.clear()
        }
    }

    fun isArmed(): Boolean = mode != CompanionMode.OFF

    fun currentMode(): CompanionMode = mode

    fun bufferSize(): Int = synchronized(lock) { buffer.size }

    fun snapshotLines(): List<String> = synchronized(lock) { buffer.toList() }

    /**
     * Pure-JVM helper that normalizes Arabic-Indic digits and scrubs emails,
     * phone numbers, and 4-8 digit OTP codes before inserting into the RAM buffer.
     */
    fun scrubPrivacyForBuffer(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            sb.append(
                when (ch) {
                    in '٠'..'٩' -> ('0'.code + (ch.code - '٠'.code)).toChar()
                    in '۰'..'۹' -> ('0'.code + (ch.code - '۰'.code)).toChar()
                    else -> ch
                }
            )
        }
        var out = emailRegex.replace(sb.toString(), "[EMAIL]")
        out = phoneRegex.replace(out, "[PHONE]")
        out = otpRegex.replace(out, "[OTP]")
        return out.trim().replace(Regex("\\s+"), " ").take(MAX_ENTRY_CHARS)
    }

    fun appendObservedText(source: String, text: String) {
        val scrubbed = scrubPrivacyForBuffer(text)
        val cleanText = scrubbed.trim().replace(Regex("\\s+"), " ")
        if (cleanText.isEmpty()) return
        val cleanSource = source.trim().replace(Regex("\\s+"), " ")
        val rawEntry = if (cleanSource.isNotEmpty()) "[$cleanSource] $cleanText" else cleanText
        val entry = rawEntry.take(MAX_ENTRY_CHARS)

        synchronized(lock) {
            if (mode == CompanionMode.OFF) return
            if (entry in recentEntries) return
            while (buffer.size >= MAX_BUFFER_ITEMS) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            recentEntries.add(entry)
            while (recentEntries.size > DEDUPE_WINDOW_SIZE) {
                val it = recentEntries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
        }
    }

    fun buildManualSummaryPrompt(): String? {
        val (activeMode, lines) = synchronized(lock) {
            if (buffer.isEmpty()) return null
            mode to buffer.toList()
        }
        val header = when (activeMode) {
            CompanionMode.VIDEO_NOTES -> "لخّص الملاحظات والنقاط الأساسية من الفيديو التالي بالعربية بإيجاز ووضوح:"
            CompanionMode.CHAT_SUMMARY -> "لخّص أهم الرسائل والنقاط من المحادثة التالية بالعربية بإيجاز ووضوح:"
            CompanionMode.OFF -> "لخّص النقاط التالية بالعربية بإيجاز:"
        }
        return buildString {
            append(header)
            append('\n')
            lines.forEachIndexed { idx, line ->
                append(idx + 1)
                append(". ")
                append(line)
                if (idx < lines.lastIndex) append('\n')
            }
        }
    }
}
