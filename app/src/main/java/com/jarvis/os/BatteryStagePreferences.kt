package com.jarvis.os

import android.content.Context

internal object BatteryStagePreferences {
    private fun store(c: Context) = c.applicationContext.getSharedPreferences("jarvis_battery_stages_v1", Context.MODE_PRIVATE)
    fun read(c: Context): BatteryStageSettings = store(c).let { p ->
        BatteryStageSettings(p.getBoolean("enabled", false), setOf(20,15,10,5).filter { p.getBoolean("level_$it", true) }.toSet(),
            p.getBoolean("playful", false), p.getBoolean("island", true), p.getBoolean("notification", true))
    }
    fun loadLatch(c: Context): Int? = store(c).getInt("last_stage", -1).takeIf { it in setOf(5,10,15,20) }
    fun saveLatch(c: Context, stage: Int?) {
        val p = store(c)
        val value = stage ?: -1
        if (p.getInt("last_stage", -1) != value) p.edit().putInt("last_stage", value).apply()
    }
    fun set(c: Context, key: String, value: Boolean) {
        require(key in setOf("enabled","level_20","level_15","level_10","level_5","playful","island","notification"))
        store(c).edit().putBoolean(key,value).apply()
    }
}
