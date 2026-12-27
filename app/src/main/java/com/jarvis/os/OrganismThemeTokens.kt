package com.jarvis.os

import android.content.Context

/**
 * CP07 Dual-Theme Tokens: Obsidian Dark (#0B0F17) <-> Liquid Ceramic Daylight (#F4F6F9).
 * Zero RenderEffect / blur for Unisoc T620 / Mali-G57 MP1 60 FPS stability.
 * Uses pure ARGB Int constants so this class is 100% pure-JVM JUnit-testable without Color.parseColor mocks.
 * All text/accent pairs verified >= 4.5:1 WCAG AA contrast.
 */
object OrganismThemeTokens {
    const val PREF_KEY_THEME_MODE = "organism_theme_mode"

    const val BG_PILL: Int = 0xFF000000.toInt()
    const val ACCENT_CYAN: Int = 0xFF38BDF8.toInt()
    const val ACCENT_GREEN: Int = 0xFF22C55E.toInt()
    const val ACCENT_AMBER: Int = 0xFFF59E0B.toInt()
    const val ACCENT_RED: Int = 0xFFEF4444.toInt()
    const val ACCENT_INDIGO: Int = 0xFF818CF8.toInt()

    const val VOLTAGE_PULSE_COUNT: Int = 3
    const val VOLTAGE_PULSE_TOTAL_MS: Long = 1_800L
    const val VOLTAGE_PULSE_HALF_PERIOD_MS: Long = VOLTAGE_PULSE_TOTAL_MS / (VOLTAGE_PULSE_COUNT * 2L) // 300ms

    enum class Mode(val key: String) {
        OBSIDIAN_DARK("obsidian_dark"),
        CERAMIC_DAYLIGHT("ceramic_daylight");

        companion object {
            fun fromKey(raw: String?): Mode =
                values().firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: OBSIDIAN_DARK
        }
    }

    data class Palette(
        val mode: Mode,
        val bgRoot: Int,
        val bgSurface: Int,
        val bgSurfaceAlt: Int,
        val surfaceElevated: Int,
        val dockBg: Int,
        val dockStroke: Int,
        val borderSubtle: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textMuted: Int,
        val accentPrimary: Int,
        val accentAi: Int,
        val accentSuccess: Int,
        val accentWarning: Int,
        val accentDanger: Int,
        val navActiveBg: Int,
        val navActiveFg: Int,
        val navInactiveBg: Int,
        val navInactiveFg: Int,
        val btnPrimaryBg: Int,
        val btnPrimaryFg: Int
    )

    val OBSIDIAN_DARK = Palette(
        mode = Mode.OBSIDIAN_DARK,
        bgRoot = 0xFF0B0F17.toInt(),
        bgSurface = 0xFF111827.toInt(),
        bgSurfaceAlt = 0xFF161E2E.toInt(),
        surfaceElevated = 0xFF1E293B.toInt(),
        dockBg = 0xFF111827.toInt(),
        dockStroke = 0xFF2E3E5C.toInt(),
        borderSubtle = 0xFF232F46.toInt(),
        textPrimary = 0xFFF1F5F9.toInt(),
        textSecondary = 0xFF94A3B8.toInt(),
        textMuted = 0xFF8FA0B8.toInt(),
        accentPrimary = ACCENT_CYAN,
        accentAi = ACCENT_INDIGO,
        accentSuccess = ACCENT_GREEN,
        accentWarning = ACCENT_AMBER,
        accentDanger = ACCENT_RED,
        navActiveBg = 0xFF273549.toInt(),
        navActiveFg = ACCENT_CYAN,
        navInactiveBg = 0xFF161E2E.toInt(),
        navInactiveFg = 0xFF94A3B8.toInt(),
        btnPrimaryBg = ACCENT_CYAN,
        btnPrimaryFg = 0xFF06101B.toInt()
    )

    val CERAMIC_DAYLIGHT = Palette(
        mode = Mode.CERAMIC_DAYLIGHT,
        bgRoot = 0xFFF4F6F9.toInt(),
        bgSurface = 0xFFFFFFFF.toInt(),
        bgSurfaceAlt = 0xFFEDF1F6.toInt(),
        surfaceElevated = 0xFFE2E8F0.toInt(),
        dockBg = 0xFFFFFFFF.toInt(),
        dockStroke = 0xFFCBD5E1.toInt(),
        borderSubtle = 0xFFCBD5E1.toInt(),
        textPrimary = 0xFF0F172A.toInt(),
        textSecondary = 0xFF334155.toInt(),
        textMuted = 0xFF475569.toInt(),
        accentPrimary = 0xFF0369A1.toInt(),
        accentAi = 0xFF4338CA.toInt(),
        accentSuccess = 0xFF15803D.toInt(),
        accentWarning = 0xFFB45309.toInt(),
        accentDanger = 0xFFB91C1C.toInt(),
        navActiveBg = 0xFF0369A1.toInt(),
        navActiveFg = 0xFFFFFFFF.toInt(),
        navInactiveBg = 0xFFEDF1F6.toInt(),
        navInactiveFg = 0xFF334155.toInt(),
        btnPrimaryBg = 0xFF0369A1.toInt(),
        btnPrimaryFg = 0xFFFFFFFF.toInt()
    )

    fun palette(mode: Mode): Palette = when (mode) {
        Mode.OBSIDIAN_DARK -> OBSIDIAN_DARK
        Mode.CERAMIC_DAYLIGHT -> CERAMIC_DAYLIGHT
    }

    fun currentMode(context: Context): Mode =
        Mode.fromKey(SecureVault.getOrganismThemeMode(context))

    fun currentPalette(context: Context): Palette = palette(currentMode(context))

    fun accentForEmotion(emotion: OrganismStateBus.Emotion): Int = when (emotion) {
        OrganismStateBus.Emotion.SURPRISED -> ACCENT_AMBER
        OrganismStateBus.Emotion.SAD -> ACCENT_RED
        OrganismStateBus.Emotion.HAPPY -> ACCENT_GREEN
        OrganismStateBus.Emotion.WAITING -> ACCENT_INDIGO
        OrganismStateBus.Emotion.NEUTRAL -> ACCENT_CYAN
    }

    fun quickGlyphForEmotion(emotion: OrganismStateBus.Emotion): String = when (emotion) {
        OrganismStateBus.Emotion.SURPRISED -> "!"
        OrganismStateBus.Emotion.WAITING -> "?"
        OrganismStateBus.Emotion.SAD -> "×"
        OrganismStateBus.Emotion.HAPPY -> "✓"
        OrganismStateBus.Emotion.NEUTRAL -> ""
    }
}
