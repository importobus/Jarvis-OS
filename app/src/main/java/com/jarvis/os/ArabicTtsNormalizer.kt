package com.jarvis.os

/**
 * Pure-JVM Arabic TTS text normalizer (zero Android imports).
 * Cleans markdown, URLs, emojis, and technical symbols while converting
 * currencies, percentages, and timestamps into natural spoken Arabic.
 */
object ArabicTtsNormalizer {

    private val URL_REGEX = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
    private val MARKDOWN_REGEX = Regex("""(\*\*|__|~~|`|#{1,6}\s*)""")
    private val BULLET_LINE_REGEX = Regex("""(?m)^\s*[-*•]\s+""")

    // Currencies
    private val USD_PREFIX_REGEX = Regex("""\$\s*(\d+(?:[.,]\d+)?)""")
    private val USD_SUFFIX_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(?:\$|USD\b)""", RegexOption.IGNORE_CASE)
    private val SAR_PREFIX_REGEX = Regex("""(?:SAR|ر\.س)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
    private val SAR_SUFFIX_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(?:SAR\b|ر\.س\.?)""", RegexOption.IGNORE_CASE)
    private val YER_PREFIX_REGEX = Regex("""(?:YER|ر\.ي)\s*(\d+(?:[.,]\d+)?)""", RegexOption.IGNORE_CASE)
    private val YER_SUFFIX_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(?:YER\b|ر\.ي\.?)""", RegexOption.IGNORE_CASE)

    // Percentages & Time
    private val PERCENT_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*[%٪]""")
    private val TIME_REGEX = Regex("""\b(\d{1,2}):(\d{2})\b""")

    // Specific warning/status symbols + broad emoji/pictograph ranges
    private val EMOJI_AND_SYMBOLS_REGEX = Regex(
        """[🛑⚠️✅🔴🟢🟡🔵🟠🟣⭐🔥✨💡📌📎🔔🔇🔊🎙️🤖🚀🎉👍👎❤️💙⚡✓✗×]""" +
            """|[\uD83C-\uDBFF][\uDC00-\uDFFF]""" +
            """|[\u2600-\u27BF]""" +
            """|[\uFE0E\uFE0F\u200D]"""
    )

    private val NEWLINES_REGEX = Regex("""[\r\n]+""")
    private val MULTI_COMMA_REGEX = Regex("""(?:\s*[،,]\s*){2,}""")
    private val MULTI_SPACE_REGEX = Regex("""[ \t]+""")

    fun normalize(input: String): String {
        if (input.isBlank()) return ""

        var text = input
        // Remove URLs before time/currency regexes touch query strings or paths.
        text = URL_REGEX.replace(text, " ")
        text = MARKDOWN_REGEX.replace(text, "")
        text = BULLET_LINE_REGEX.replace(text, "")
        text = EMOJI_AND_SYMBOLS_REGEX.replace(text, " ")

        // Currencies (YER before generic symbols, both prefix and suffix forms).
        text = YER_PREFIX_REGEX.replace(text) { "${it.groupValues[1]} ريال يمني" }
        text = YER_SUFFIX_REGEX.replace(text) { "${it.groupValues[1]} ريال يمني" }
        text = SAR_PREFIX_REGEX.replace(text) { "${it.groupValues[1]} ريال" }
        text = SAR_SUFFIX_REGEX.replace(text) { "${it.groupValues[1]} ريال" }
        text = USD_PREFIX_REGEX.replace(text) { "${it.groupValues[1]} دولار" }
        text = USD_SUFFIX_REGEX.replace(text) { "${it.groupValues[1]} دولار" }

        // Percentages and HH:mm time expressions.
        text = PERCENT_REGEX.replace(text) { "${it.groupValues[1]} بالمئة" }
        text = TIME_REGEX.replace(text) { "${it.groupValues[1]} و${it.groupValues[2]} دقيقة" }

        // Replace line breaks with natural Arabic comma pauses.
        text = NEWLINES_REGEX.replace(text, "، ")
        text = MULTI_COMMA_REGEX.replace(text, "، ")
        text = MULTI_SPACE_REGEX.replace(text, " ")

        return text.trim().trim('،', ',', ' ')
    }

    private const val MAX_TTS_TOTAL_CHARS = 1800
    private val SENTENCE_SPLIT_REGEX = Regex("""(?<=[.!?؟۔\n])\s*""")
    private val COMMA_SPLIT_REGEX = Regex("""(?<=[،؛,])\s*""")
    private val WHITESPACE_SPLIT_REGEX = Regex("""\s+""")

    /**
     * Pure-JVM helper that normalizes text and splits it into TTS-safe chunks
     * respecting Arabic/Latin sentence punctuation, commas, and word boundaries.
     */
    fun splitForTts(text: String, maxChunkChars: Int = 220): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()
        val limit = maxChunkChars.coerceAtLeast(1)
        val capped = if (normalized.length > MAX_TTS_TOTAL_CHARS) {
            val cut = normalized.lastIndexOf(' ', MAX_TTS_TOTAL_CHARS)
            if (cut > MAX_TTS_TOTAL_CHARS / 2) normalized.substring(0, cut).trim()
            else normalized.substring(0, MAX_TTS_TOTAL_CHARS).trim()
        } else {
            normalized
        }
        if (capped.length <= limit) return listOf(capped)

        val chunks = mutableListOf<String>()
        val sentences = SENTENCE_SPLIT_REGEX.split(capped).map { it.trim() }.filter { it.isNotEmpty() }

        fun pushSegment(segment: String) {
            if (segment.isEmpty()) return
            if (segment.length <= limit) {
                val last = chunks.lastOrNull()
                if (last != null && last.length + 1 + segment.length <= limit) {
                    chunks[chunks.lastIndex] = "$last $segment"
                } else {
                    chunks.add(segment)
                }
                return
            }
            val clauses = COMMA_SPLIT_REGEX.split(segment).map { it.trim() }.filter { it.isNotEmpty() }
            if (clauses.size > 1) {
                for (clause in clauses) {
                    if (clause.length <= limit) {
                        val last = chunks.lastOrNull()
                        if (last != null && last.length + 1 + clause.length <= limit) {
                            chunks[chunks.lastIndex] = "$last $clause"
                        } else {
                            chunks.add(clause)
                        }
                    } else {
                        pushByWords(clause, limit, chunks)
                    }
                }
            } else {
                pushByWords(segment, limit, chunks)
            }
        }

        for (sentence in sentences) {
            pushSegment(sentence)
        }
        return chunks.filter { it.isNotBlank() }
    }

    private fun pushByWords(text: String, limit: Int, out: MutableList<String>) {
        val words = WHITESPACE_SPLIT_REGEX.split(text).filter { it.isNotEmpty() }
        val current = StringBuilder()
        for (word in words) {
            if (word.length > limit) {
                if (current.isNotEmpty()) {
                    out.add(current.toString().trim())
                    current.setLength(0)
                }
                var idx = 0
                while (idx < word.length) {
                    val end = (idx + limit).coerceAtMost(word.length)
                    out.add(word.substring(idx, end))
                    idx = end
                }
            } else if (current.isEmpty()) {
                current.append(word)
            } else if (current.length + 1 + word.length <= limit) {
                current.append(' ').append(word)
            } else {
                out.add(current.toString().trim())
                current.setLength(0)
                current.append(word)
            }
        }
        if (current.isNotEmpty()) {
            out.add(current.toString().trim())
        }
    }
}
