package com.jarvis.os

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import java.util.Locale
import java.util.concurrent.Executors

data class HealthSnapshot(
    val ok: Boolean,
    val batteryPct: Int,
    val charging: Boolean,
    val tempC: Float,
    val thermalStatus: Int,
    val reason: String,
    val overridden: Boolean = false,
    val hardStop: Boolean = false,
    val voltageMv: Int = 0,
    val currentMa: Int = 0,
    val voltageWarning: Boolean = false,
    // Read-only latch state lets read-only UI adapters distinguish the guard's reason.
    val thermalLatched: Boolean = false,
    val lowBatteryLatched: Boolean = false,
    val lowVoltageLatched: Boolean = false
)

object SystemHealthGuard {
    private const val TEMP_TRIP_C = 45.0f
    private const val TEMP_CLEAR_C = 41.0f
    private const val TEMP_HARD_STOP_C = 47.0f
    private const val BAT_TRIP_PCT = 15
    private const val BAT_CLEAR_PCT = 20
    private const val VOLT_TRIP_MV = 3550
    private const val VOLT_CLEAR_MV = 3650

    @Volatile private var overheatLatched = false
    @Volatile private var lowBatteryLatched = false
    @Volatile private var lowVoltageLatched = false
    @Volatile private var lastLoggedVoltMv = 0
    @Volatile private var lastLoggedTsMs = 0L

    private val telemetryExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "jarvis-health-telemetry").apply { isDaemon = true }
    }

    @Synchronized
    fun check(context: Context, isUserInitiated: Boolean = false): HealthSnapshot {
        val appCtx = context.applicationContext
        val bat = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val status = bat?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val tempC = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0f

        val rawVolt = bat?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val voltageMv = when {
            rawVolt > 100_000 -> rawVolt / 1000
            rawVolt in 1..20 -> rawVolt * 1000
            else -> rawVolt
        }
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawUa = try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        } catch (_: Throwable) {
            0
        }
        val currentMa = if (rawUa == Int.MIN_VALUE) 0 else rawUa / 1000

        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) (pm?.currentThermalStatus ?: 0) else 0

        val hardStop = tempC >= TEMP_HARD_STOP_C || thermal >= PowerManager.THERMAL_STATUS_CRITICAL

        // Hysteresis for thermal protection
        if (tempC >= TEMP_TRIP_C || thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            overheatLatched = true
        } else if (tempC <= TEMP_CLEAR_C && thermal <= PowerManager.THERMAL_STATUS_MODERATE) {
            overheatLatched = false
        }

        // Hysteresis for battery percentage
        if (!charging && pct <= BAT_TRIP_PCT) {
            lowBatteryLatched = true
        } else if (charging || pct >= BAT_CLEAR_PCT) {
            lowBatteryLatched = false
        }

        // Voltage-first truth guard (catches fake 40%-50% readings before sudden shutdown)
        val validVolt = voltageMv in 2500..4600
        if (!charging && validVolt && voltageMv <= VOLT_TRIP_MV) {
            lowVoltageLatched = true
        } else if (charging || !validVolt || voltageMv >= VOLT_CLEAR_MV) {
            lowVoltageLatched = false
        }
        val fakePctMismatch = !charging && validVolt && pct >= 25 && voltageMv <= 3600

        val overrideOn = SecureVault.isHealthOverrideEnabled(appCtx)
        val allowBypass = !hardStop && (overrideOn || isUserInitiated)

        val rawBlocked = overheatLatched || lowBatteryLatched || lowVoltageLatched
        val ok = if (hardStop) false else if (rawBlocked && allowBypass) true else !rawBlocked
        val overridden = rawBlocked && ok

        val voltTag = if (validVolt) " • ${"%.2f".format(Locale.US, voltageMv / 1000.0f)}V" else ""
        val reason = when {
            hardStop -> "حد أمان أقصى (${"%.1f".format(Locale.US, tempC)}°C$voltTag — يُوقف جميع الطلبات حتى تبرد)"
            fakePctMismatch -> "⚠️ تحذير فولتية منخفضة (${"%.2f".format(Locale.US, voltageMv / 1000.0f)}V رغم أن النسبة $pct% — قد يطفى الجوال قريباً، اشبك الشاحن)"
            overridden -> "تجاوز يدوي نشط ($pct%$voltTag • ${"%.1f".format(Locale.US, tempC)}°C)"
            overheatLatched -> "حرارة مرتفعة (${"%.1f".format(Locale.US, tempC)}°C$voltTag — يعود عند ≤41°C)"
            lowVoltageLatched -> "فولتية بطارية حرجة (${"%.2f".format(Locale.US, voltageMv / 1000.0f)}V • $pct% — اشبك الشاحن)"
            lowBatteryLatched -> "بطارية منخفضة ($pct%$voltTag — يعود عند ≥20% أو أثناء الشحن)"
            else -> "طبيعي ($pct%$voltTag • ${"%.1f".format(Locale.US, tempC)}°C)"
        }
        val nowMs = System.currentTimeMillis()
        if (validVolt && (kotlin.math.abs(voltageMv - lastLoggedVoltMv) >= 50 || nowMs - lastLoggedTsMs >= 5 * 60_000L)) {
            lastLoggedVoltMv = voltageMv
            lastLoggedTsMs = nowMs
            try {
                telemetryExecutor.execute {
                    try {
                        JarvisDb.getInstance(appCtx).recordBatteryTelemetry(pct, voltageMv, currentMa, tempC, charging)
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return HealthSnapshot(
            ok = ok,
            batteryPct = pct,
            charging = charging,
            tempC = tempC,
            thermalStatus = thermal,
            reason = reason,
            overridden = overridden,
            hardStop = hardStop,
            voltageMv = voltageMv,
            currentMa = currentMa,
            voltageWarning = lowVoltageLatched || fakePctMismatch,
            thermalLatched = overheatLatched,
            lowBatteryLatched = lowBatteryLatched,
            lowVoltageLatched = lowVoltageLatched
        )
    }

    fun formatBatteryHistory(context: Context, limit: Int = 8): String {
        val rows = JarvisDb.getInstance(context).getBatteryTelemetrySummary(limit)
        return if (rows.isEmpty()) "لا توجد قراءات فولتية مسجلة بعد." else rows.joinToString("\n")
    }
}
