package com.jarvis.os

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.StatFs
import androidx.core.app.NotificationCompat

/** Uses existing telemetry callbacks; no new background service or polling loop. */
internal object AmbientDeviceRuleRuntime {
    private const val CHANNEL = "jarvis_ambient_rules_v1"
    private fun store(c: Context) = c.applicationContext.getSharedPreferences("jarvis_ambient_rules_v1", Context.MODE_PRIVATE)
    fun respectQuietHours(c: Context) = store(c).getBoolean("respect_quiet_hours", true)
    fun setRespectQuietHours(c: Context, enabled: Boolean) {
        store(c).edit().putBoolean("respect_quiet_hours", enabled).apply()
    }
    fun enabled(c: Context, rule: AmbientDeviceRule) = store(c).getBoolean(rule.name, false)
    @Synchronized fun set(c: Context, rule: AmbientDeviceRule, enabled: Boolean) {
        store(c).edit().putBoolean(rule.name, enabled).remove(rule.name + "_active").remove(rule.name + "_last").remove(rule.name + "_pending").apply()
        if (!enabled) c.getSystemService(NotificationManager::class.java)?.cancel("ambient:${rule.name}", 1)
    }
    fun storagePercent(c: Context) = store(c).getInt("storage_percent", 5).coerceIn(1, 30)
    fun cooldownMinutes(c: Context) = store(c).getInt("cooldown_minutes", 15).coerceIn(1, 1440)
    fun setLimits(c: Context, percent: Int, minutes: Int) {
        require(percent in 1..30 && minutes in 1..1440)
        store(c).edit().putInt("storage_percent", percent).putInt("cooldown_minutes", minutes).apply()
    }
    fun chargeTarget(c: Context) = store(c).getInt("charge_target", 100).coerceIn(50, 100)
    fun thermalThreshold(c: Context) = store(c).getInt("thermal_threshold", 43).coerceIn(38, 50)
    fun ruleCooldown(c: Context, rule: AmbientDeviceRule) =
        store(c).getInt(rule.name + "_cooldown", cooldownMinutes(c)).coerceIn(1, 1440)
    @Synchronized fun configure(c: Context, rule: AmbientDeviceRule, threshold: Int?, minutes: Int) {
        require(minutes in 1..1440)
        val edit = store(c).edit().putInt(rule.name + "_cooldown", minutes)
        when (rule) {
            AmbientDeviceRule.CHARGE_COMPLETE -> edit.putInt("charge_target", requireNotNull(threshold).also { require(it in 50..100) })
            AmbientDeviceRule.STORAGE_LOW -> edit.putInt("storage_percent", requireNotNull(threshold).also { require(it in 1..30) })
            AmbientDeviceRule.THERMAL_HIGH -> edit.putInt("thermal_threshold", requireNotNull(threshold).also { require(it in 38..50) })
            else -> Unit
        }
        edit.remove(rule.name + "_active").apply()
    }
    fun onBattery(c: Context, pct: Int, charging: Boolean, tempC: Float? = null) {
        val (condition, clear) = AmbientDeviceRules.charge(pct, charging, chargeTarget(c))
        evaluate(c, AmbientDeviceRule.CHARGE_COMPLETE, condition, clear, "بلغت البطارية هدف الشحن", "البطارية وصلت إلى هدف "+chargeTarget(c)+"%.")
        val (hot, cooled) = AmbientDeviceRules.thermal(tempC, thermalThreshold(c))
        evaluate(c, AmbientDeviceRule.THERMAL_HIGH, hot, cooled, "حرارة البطارية مرتفعة", "درجة الحرارة بلغت حد "+thermalThreshold(c)+"°C.")
        checkStorageNow(c)
    }
    fun checkStorageNow(c: Context) {
        if (enabled(c, AmbientDeviceRule.STORAGE_LOW)) runCatching {
            val disk = StatFs(c.filesDir.absolutePath)
            val (low, recovered) = AmbientDeviceRules.storage(disk.availableBytes, disk.totalBytes, storagePercent(c))
            evaluate(c, AmbientDeviceRule.STORAGE_LOW, low, recovered, "مساحة التخزين منخفضة", "المساحة المتاحة لا تتجاوز ${storagePercent(c)}%.")
        }
    }
    fun refresh(c: Context) {
        val battery = runCatching { c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        if (battery != null) {
            val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
            val plugged = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
            val temperature = battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                .takeIf { it != Int.MIN_VALUE }?.div(10f)
            if (level in 0..scale && scale > 0) onBattery(c, (level * 100L / scale).toInt(), plugged, temperature)
            else checkStorageNow(c)
        } else checkStorageNow(c)
        retryNetwork(c)
    }
    @Synchronized fun onNetwork(c: Context, previous: NetworkState, next: NetworkState) {
        if ((previous == NetworkState.OFFLINE) == (next == NetworkState.OFFLINE)) return
        val online = next != NetworkState.OFFLINE
        val rule = if (online) AmbientDeviceRule.NETWORK_RESTORED else AmbientDeviceRule.NETWORK_LOST
        if (enabled(c, rule)) store(c).edit().putBoolean(rule.name + "_pending", true).apply()
        evaluateNetwork(c, online)
    }
    @Synchronized private fun retryNetwork(c: Context) {
        val p = store(c)
        if (!p.getBoolean(AmbientDeviceRule.NETWORK_LOST.name + "_pending", false) &&
            !p.getBoolean(AmbientDeviceRule.NETWORK_RESTORED.name + "_pending", false)) return
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val online = runCatching {
            val network = cm.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrNull() ?: return
        evaluateNetwork(c, online)
    }
    private fun evaluateNetwork(c: Context, online: Boolean) {
        val p = store(c)
        val lost = AmbientDeviceRule.NETWORK_LOST
        val restored = AmbientDeviceRule.NETWORK_RESTORED
        val opposite = if (online) lost else restored
        p.edit().remove(opposite.name + "_pending").apply()
        evaluate(c, opposite, false, true, "", "")
        val current = if (online) restored else lost
        if (!p.getBoolean(current.name + "_pending", false)) return
        evaluate(c, current, true, false,
            if (online) "عاد الاتصال" else "انقطع الاتصال",
            if (online) "الاتصال بالإنترنت متاح مجددًا." else "يمكن متابعة الوظائف المحلية المتاحة.")
        if (p.getBoolean(current.name + "_active", false)) p.edit().remove(current.name + "_pending").apply()
    }
    @Synchronized private fun evaluate(c: Context, rule: AmbientDeviceRule, condition: Boolean?, clear: Boolean, title: String, body: String) {
        val p = store(c)
        if (!enabled(c, rule)) return
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ambient / العناية اليومية", NotificationManager.IMPORTANCE_LOW))
        val previous = AmbientRuleState(p.getBoolean(rule.name + "_active", false), p.getLong(rule.name + "_last", -1))
        val allowed = !(respectQuietHours(c) && QuietHours.isQuietNow(c)) && nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        val result = AmbientDeviceRules.evaluate(previous, true, condition, clear, System.currentTimeMillis(), allowed, ruleCooldown(c, rule) * 60_000L)
        if (result.alert) {
            val notification = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_launcher_jarvis)
                .setContentTitle(title).setContentText(body).setSilent(true).setOnlyAlertOnce(true).setAutoCancel(true).build()
            if (runCatching { nm.notify("ambient:${rule.name}", 1, notification) }.isFailure) return
        }
        if (result.state != previous) p.edit().putBoolean(rule.name + "_active", result.state.active)
            .putLong(rule.name + "_last", result.state.lastAlertMs).apply()
        if (clear) nm.cancel("ambient:${rule.name}", 1)
    }
}
