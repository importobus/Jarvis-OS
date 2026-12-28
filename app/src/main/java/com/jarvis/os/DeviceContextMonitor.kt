package com.jarvis.os

import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class ChargeType { NONE, AC, USB, WIRELESS }
enum class RingerState { NORMAL, VIBRATE, SILENT }
enum class AudioOutputRoute { SPEAKER, WIRED_HEADSET, BT_EARBUDS, BT_CAR }
enum class NetworkState { OFFLINE, MOBILE, WIFI }
enum class DrivingProfile { OFF, CAR, BIKE }

enum class ResolvedContextMode(val priority: Int) {
    IN_CALL(100),
    DRIVING_BIKE(90),
    DRIVING_CAR(80),
    THERMAL_CRITICAL(70),
    BATTERY_CRITICAL(60),
    DND_OR_SILENT(50),
    GAMING_FULLSCREEN(40),
    CHARGING(30),
    OFFLINE(20),
    NORMAL(10)
}

enum class IslandPolicy { HIDDEN, CRITICAL_ONLY, COMPACT_SILENT, VOICE_ONLY, NORMAL }
enum class AudioTtsPolicy { MUTED, HEADSET_OR_BT_ONLY, CAR_BT_PRIORITY, NORMAL }
enum class ReminderPolicy { DEFER_TO_UNLOCK_OR_EXIT, SILENT_NOTIF_ONLY, VOICE_SUMMARY, DELIVER_NOW }

data class DeviceContextSnapshot(
    val batteryPct: Int = 100,
    val isCharging: Boolean = false,
    val chargeType: ChargeType = ChargeType.NONE,
    val batteryTempC: Float = 28.0f,
    val batteryVoltageMv: Int = 4000,
    val batteryCurrentMa: Int = 0,
    val isPowerSaveMode: Boolean = false,
    val thermalStatus: Int = 0,
    val ringerMode: RingerState = RingerState.NORMAL,
    val isDndActive: Boolean = false,
    val isInCall: Boolean = false,
    val audioOutputRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val isScreenInteractive: Boolean = true,
    val isKeyguardLocked: Boolean = false,
    val isFullscreenOrGamingApp: Boolean = false,
    val foregroundPackage: String = "",
    val networkState: NetworkState = NetworkState.OFFLINE,
    val isQuietHours: Boolean = false,
    val drivingProfile: DrivingProfile = DrivingProfile.OFF,
    val updatedAtMs: Long = 0L
)

data class DeviceContextPolicy(
    val mode: ResolvedContextMode,
    val cp07FpsCap: Int,
    val cp07VisualMode: String,
    val islandPolicy: IslandPolicy,
    val audioTtsPolicy: AudioTtsPolicy,
    val reminderPolicy: ReminderPolicy,
    val forceLocalLayer0: Boolean,
    val allowBackgroundAutomation: Boolean,
    val statusPillArabic: String,
    val statusPillColorHex: String
)

/**
 * Pure-JVM deterministic priority & hysteresis policy resolver for DeviceContextMonitor.
 */
object DeviceContextPolicyResolver {
    const val THERMAL_TRIP_C = 45.0f
    const val THERMAL_CLEAR_C = 41.0f
    const val BAT_TRIP_PCT = 15
    const val BAT_CLEAR_PCT = 20
    const val VOLT_TRIP_MV = 3550
    const val VOLT_CLEAR_MV = 3650

    private val CAR_BT_TOKENS = listOf(
        "car", "sync", "uconnect", "multimedia", "mycar", "bt-auto", "radio",
        "handsfree", "obd", "toyota", "hyundai", "kia", "ford", "honda", "nissan", "lexus"
    )

    private val GAMING_OR_VIDEO_HINTS = listOf(
        "pubg", "tencent.ig", "freefire", "callofduty", "roblox", "minecraft", "genshin",
        "mobilelegends", "brawlstars", "youtube", "netflix", "vlc", "mxtech"
    )

    data class HysteresisState(
        val thermalLatched: Boolean = false,
        val batteryLatched: Boolean = false
    )

    fun updateHysteresis(prev: HysteresisState, snap: DeviceContextSnapshot): HysteresisState {
        val validVolt = snap.batteryVoltageMv in 2500..4600
        val thermalTrip = snap.batteryTempC >= THERMAL_TRIP_C ||
            snap.thermalStatus >= 3 || // PowerManager.THERMAL_STATUS_SEVERE
            (!snap.isCharging && validVolt && snap.batteryVoltageMv <= VOLT_TRIP_MV)
        val thermalClear = snap.batteryTempC <= THERMAL_CLEAR_C &&
            snap.thermalStatus < 3 &&
            (snap.isCharging || !validVolt || snap.batteryVoltageMv >= VOLT_CLEAR_MV)
        val nextThermal = when {
            thermalTrip -> true
            prev.thermalLatched && !thermalClear -> true
            else -> false
        }

        val batTrip = !snap.isCharging && (snap.batteryPct <= BAT_TRIP_PCT || snap.isPowerSaveMode)
        val batClear = snap.isCharging || (snap.batteryPct >= BAT_CLEAR_PCT && !snap.isPowerSaveMode)
        val nextBat = when {
            batTrip -> true
            prev.batteryLatched && !batClear -> true
            else -> false
        }
        return HysteresisState(thermalLatched = nextThermal, batteryLatched = nextBat)
    }

    fun classifyBluetoothName(productName: String?, isCarUiMode: Boolean = false): AudioOutputRoute {
        if (isCarUiMode) return AudioOutputRoute.BT_CAR
        val low = (productName ?: "").lowercase(Locale.ROOT)
        if (CAR_BT_TOKENS.any { low.contains(it) }) return AudioOutputRoute.BT_CAR
        return AudioOutputRoute.BT_EARBUDS
    }

    fun isLikelyGamingOrVideoPackage(pkg: String): Boolean {
        val low = pkg.lowercase(Locale.ROOT)
        if (low.isBlank() || low == "com.jarvis.os") return false
        return GAMING_OR_VIDEO_HINTS.any { low.contains(it) }
    }

    fun resolve(
        snap: DeviceContextSnapshot,
        hysteresis: HysteresisState = HysteresisState(),
        autoAdaptEnabled: Boolean = true
    ): DeviceContextPolicy {
        val hyst = updateHysteresis(hysteresis, snap)
        val orthogonalForceLocal = snap.networkState == NetworkState.OFFLINE || hyst.thermalLatched || hyst.batteryLatched
        val orthogonalAllowAuto = !hyst.thermalLatched && !hyst.batteryLatched && !snap.isInCall

        val base = if (!autoAdaptEnabled && !snap.isInCall && snap.drivingProfile == DrivingProfile.OFF) {
            DeviceContextPolicy(
                mode = ResolvedContextMode.NORMAL,
                cp07FpsCap = 60,
                cp07VisualMode = "NORMAL",
                islandPolicy = IslandPolicy.NORMAL,
                audioTtsPolicy = AudioTtsPolicy.HEADSET_OR_BT_ONLY,
                reminderPolicy = ReminderPolicy.DELIVER_NOW,
                forceLocalLayer0 = snap.networkState == NetworkState.OFFLINE,
                allowBackgroundAutomation = true,
                statusPillArabic = "جاهز • متفاعل",
                statusPillColorHex = "#22C55E"
            )
        } else when {
            snap.isInCall -> DeviceContextPolicy(
                mode = ResolvedContextMode.IN_CALL,
                cp07FpsCap = 0,
                cp07VisualMode = "HIDE_0FPS",
                islandPolicy = IslandPolicy.HIDDEN,
                audioTtsPolicy = AudioTtsPolicy.MUTED,
                reminderPolicy = ReminderPolicy.DEFER_TO_UNLOCK_OR_EXIT,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = false,
                statusPillArabic = "مكالمة نشطة • صمت",
                statusPillColorHex = "#EF4444"
            )
            snap.drivingProfile == DrivingProfile.BIKE -> DeviceContextPolicy(
                mode = ResolvedContextMode.DRIVING_BIKE,
                cp07FpsCap = 0,
                cp07VisualMode = "HIDE_0FPS",
                islandPolicy = IslandPolicy.VOICE_ONLY,
                audioTtsPolicy = AudioTtsPolicy.HEADSET_OR_BT_ONLY,
                reminderPolicy = ReminderPolicy.DEFER_TO_UNLOCK_OR_EXIT,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = false,
                statusPillArabic = "وضع السيكل • صوت فقط",
                statusPillColorHex = "#F59E0B"
            )
            snap.drivingProfile == DrivingProfile.CAR -> DeviceContextPolicy(
                mode = ResolvedContextMode.DRIVING_CAR,
                cp07FpsCap = 24,
                cp07VisualMode = "MINIMAL_STATIC",
                islandPolicy = IslandPolicy.CRITICAL_ONLY,
                audioTtsPolicy = AudioTtsPolicy.CAR_BT_PRIORITY,
                reminderPolicy = ReminderPolicy.VOICE_SUMMARY,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = orthogonalAllowAuto,
                statusPillArabic = "وضع السيارة • بدون لمس",
                statusPillColorHex = "#38BDF8"
            )
            hyst.thermalLatched -> DeviceContextPolicy(
                mode = ResolvedContextMode.THERMAL_CRITICAL,
                cp07FpsCap = 0,
                cp07VisualMode = "MINIMAL_STATIC",
                islandPolicy = IslandPolicy.CRITICAL_ONLY,
                audioTtsPolicy = AudioTtsPolicy.MUTED,
                reminderPolicy = ReminderPolicy.SILENT_NOTIF_ONLY,
                forceLocalLayer0 = true,
                allowBackgroundAutomation = false,
                statusPillArabic = "حماية حرارية نشطة",
                statusPillColorHex = "#EF4444"
            )
            hyst.batteryLatched -> DeviceContextPolicy(
                mode = ResolvedContextMode.BATTERY_CRITICAL,
                cp07FpsCap = 0,
                cp07VisualMode = "MINIMAL_STATIC",
                islandPolicy = IslandPolicy.CRITICAL_ONLY,
                audioTtsPolicy = AudioTtsPolicy.HEADSET_OR_BT_ONLY,
                reminderPolicy = ReminderPolicy.SILENT_NOTIF_ONLY,
                forceLocalLayer0 = true,
                allowBackgroundAutomation = false,
                statusPillArabic = "طاقة منخفضة • توفير",
                statusPillColorHex = "#F59E0B"
            )
            snap.isDndActive || snap.ringerMode != RingerState.NORMAL || snap.isQuietHours -> DeviceContextPolicy(
                mode = ResolvedContextMode.DND_OR_SILENT,
                cp07FpsCap = 24,
                cp07VisualMode = "LOW_POWER_24",
                islandPolicy = IslandPolicy.COMPACT_SILENT,
                audioTtsPolicy = AudioTtsPolicy.MUTED,
                reminderPolicy = ReminderPolicy.SILENT_NOTIF_ONLY,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = orthogonalAllowAuto,
                statusPillArabic = "وضع الهدوء / صامت",
                statusPillColorHex = "#818CF8"
            )
            snap.isFullscreenOrGamingApp -> DeviceContextPolicy(
                mode = ResolvedContextMode.GAMING_FULLSCREEN,
                cp07FpsCap = 0,
                cp07VisualMode = "HIDE_0FPS",
                islandPolicy = IslandPolicy.HIDDEN,
                audioTtsPolicy = AudioTtsPolicy.MUTED,
                reminderPolicy = ReminderPolicy.DEFER_TO_UNLOCK_OR_EXIT,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = false,
                statusPillArabic = "وضع اللعب • أداء",
                statusPillColorHex = "#818CF8"
            )
            snap.isCharging -> DeviceContextPolicy(
                mode = ResolvedContextMode.CHARGING,
                cp07FpsCap = 60,
                cp07VisualMode = "NORMAL",
                islandPolicy = IslandPolicy.NORMAL,
                audioTtsPolicy = AudioTtsPolicy.NORMAL,
                reminderPolicy = ReminderPolicy.DELIVER_NOW,
                forceLocalLayer0 = orthogonalForceLocal,
                allowBackgroundAutomation = orthogonalAllowAuto,
                statusPillArabic = "يشحن (${snap.batteryPct}%) • جاهز",
                statusPillColorHex = "#22C55E"
            )
            snap.networkState == NetworkState.OFFLINE -> DeviceContextPolicy(
                mode = ResolvedContextMode.OFFLINE,
                cp07FpsCap = 24,
                cp07VisualMode = "LOW_POWER_24",
                islandPolicy = IslandPolicy.NORMAL,
                audioTtsPolicy = AudioTtsPolicy.NORMAL,
                reminderPolicy = ReminderPolicy.DELIVER_NOW,
                forceLocalLayer0 = true,
                allowBackgroundAutomation = orthogonalAllowAuto,
                statusPillArabic = "وضع محلي • بدون إنترنت",
                statusPillColorHex = "#818CF8"
            )
            else -> DeviceContextPolicy(
                mode = ResolvedContextMode.NORMAL,
                cp07FpsCap = 60,
                cp07VisualMode = "NORMAL",
                islandPolicy = IslandPolicy.NORMAL,
                audioTtsPolicy = AudioTtsPolicy.HEADSET_OR_BT_ONLY,
                reminderPolicy = ReminderPolicy.DELIVER_NOW,
                forceLocalLayer0 = false,
                allowBackgroundAutomation = true,
                statusPillArabic = "جاهز • متفاعل",
                statusPillColorHex = "#22C55E"
            )
        }

        // Universal hardware override when screen is off
        return if (!snap.isScreenInteractive) {
            base.copy(cp07FpsCap = 0, cp07VisualMode = "HIDE_0FPS", islandPolicy = IslandPolicy.HIDDEN)
        } else {
            base
        }
    }
}

/**
 * Event-driven, zero-polling Android Device Context Monitor for Itel S25 Ultra (Android 15).
 */
object DeviceContextMonitor {
    private const val NETWORK_OFFLINE_DEBOUNCE_MS = 1_500L
    private const val FOREGROUND_DEBOUNCE_MS = 500L

    private val snapshotRef = AtomicReference(DeviceContextSnapshot())
    private val policyRef = AtomicReference(DeviceContextPolicyResolver.resolve(DeviceContextSnapshot()))
    private val hysteresisRef = AtomicReference(DeviceContextPolicyResolver.HysteresisState())
    private val listeners = CopyOnWriteArrayList<(DeviceContextSnapshot, DeviceContextPolicy) -> Unit>()
    private val refCount = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gameCategoryCache = ConcurrentHashMap<String, Boolean>()

    @Volatile private var appCtx: Context? = null
    @Volatile private var systemReceiver: BroadcastReceiver? = null
    @Volatile private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var audioCallback: AudioDeviceCallback? = null
    @Volatile private var jarvisLiveAudioActive = false

    private val pendingLock = Any()
    private val stateLock = Any()
    @Volatile private var pendingOfflineRunnable: Runnable? = null
    @Volatile private var pendingForegroundRunnable: Runnable? = null

    internal fun activeReferenceCount(): Int = refCount.get()

    fun currentSnapshot(): DeviceContextSnapshot = snapshotRef.get()
    fun currentPolicy(): DeviceContextPolicy = policyRef.get()

    fun setJarvisLiveAudioActive(active: Boolean) {
        jarvisLiveAudioActive = active
    }

    fun addListener(listener: (DeviceContextSnapshot, DeviceContextPolicy) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (DeviceContextSnapshot, DeviceContextPolicy) -> Unit) {
        listeners.remove(listener)
    }

    @Synchronized fun start(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        if (refCount.incrementAndGet() > 1) return

        try {
            seedInitialState(ctx)
            registerSystemBroadcasts(ctx)
            registerNetworkObserver(ctx)
            registerAudioObserver(ctx)
        } catch (failure: Exception) {
            stop()
            throw failure
        }
    }

    @Synchronized fun stop() {
        if (refCount.get() <= 0) return
        val left = refCount.decrementAndGet()
        if (left > 0) return
        refCount.set(0)
        val ctx = appCtx ?: return

        synchronized(pendingLock) {
            pendingOfflineRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingForegroundRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingOfflineRunnable = null
            pendingForegroundRunnable = null
        }

        systemReceiver?.let {
            runCatching { ctx.unregisterReceiver(it) }
        }
        systemReceiver = null

        netCallback?.let { cb ->
            runCatching {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(cb)
            }
        }
        netCallback = null

        audioCallback?.let { cb ->
            runCatching {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.unregisterAudioDeviceCallback(cb)
            }
        }
        audioCallback = null
        appCtx = null
    }

    fun setDrivingProfile(profile: DrivingProfile) {
        updateSnapshot { it.copy(drivingProfile = profile) }
    }

    fun setInCall(inCall: Boolean) {
        updateSnapshot { it.copy(isInCall = inCall) }
    }

    fun onForegroundPackageChanged(pkg: String?) {
        val clean = pkg?.trim().orEmpty()
        if (clean.isBlank() || clean == "com.android.systemui" || clean.contains("inputmethod")) return
        synchronized(pendingLock) {
            if (refCount.get() <= 0) return
            pendingForegroundRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                if (refCount.get() <= 0) return@Runnable
                val isGame = checkIsGamingOrVideo(clean)
                updateSnapshot {
                    it.copy(foregroundPackage = clean, isFullscreenOrGamingApp = isGame)
                }
            }
            pendingForegroundRunnable = r
            mainHandler.postDelayed(r, FOREGROUND_DEBOUNCE_MS)
        }
    }

    private fun checkIsGamingOrVideo(pkg: String): Boolean {
        gameCategoryCache[pkg]?.let { return it }
        var isGame = DeviceContextPolicyResolver.isLikelyGamingOrVideoPackage(pkg)
        if (!isGame && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ctx = appCtx
            if (ctx != null) {
                isGame = runCatching {
                    val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
                    ai.category == ApplicationInfo.CATEGORY_GAME
                }.getOrDefault(false)
            }
        }
        if (gameCategoryCache.size > 128) gameCategoryCache.clear()
        gameCategoryCache[pkg] = isGame
        return isGame
    }

    private fun seedInitialState(ctx: Context) {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

        val batIntent = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val pct = readBatteryPct(batIntent)
        val plugged = batIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val tempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 280) ?: 280) / 10.0f
        val voltMv = batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000) ?: 4000
        val currentMa = runCatching {
            val ua = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
            kotlin.math.abs(ua / 1000)
        }.getOrDefault(0)
        val thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else 0

        updateSnapshot {
            it.copy(
                batteryPct = pct,
                isCharging = plugged != 0,
                chargeType = mapChargeType(plugged),
                batteryTempC = tempC,
                batteryVoltageMv = voltMv,
                batteryCurrentMa = currentMa,
                isPowerSaveMode = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false),
                thermalStatus = thermalStatus,
                ringerMode = mapRingerMode(am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL),
                isDndActive = readDndActive(nm),
                isInCall = CallStateObserver.isInCall() || (!jarvisLiveAudioActive && am?.mode == AudioManager.MODE_IN_COMMUNICATION),
                audioOutputRoute = readAudioOutputRoute(ctx, am),
                isScreenInteractive = runCatching { pm?.isInteractive != false }.getOrDefault(true),
                isKeyguardLocked = runCatching { km?.isKeyguardLocked == true }.getOrDefault(false),
                networkState = readNetworkState(ctx),
                isQuietHours = runCatching { QuietHours.isQuietNow(ctx) }.getOrDefault(false)
            )
        }
    }

    private fun registerSystemBroadcasts(ctx: Context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val contextSafe = appCtx ?: return
                val pm = contextSafe.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val km = contextSafe.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                val am = contextSafe.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val nm = contextSafe.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                val bm = contextSafe.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val quiet = runCatching { QuietHours.isQuietNow(contextSafe) }.getOrDefault(false)

                when (action) {
                    Intent.ACTION_BATTERY_CHANGED,
                    Intent.ACTION_POWER_CONNECTED,
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        val bIntent = if (action == Intent.ACTION_BATTERY_CHANGED) intent else {
                            runCatching { contextSafe.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
                        }
                        val pct = readBatteryPct(bIntent)
                        val plugged = bIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                        val tempC = (bIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 280) ?: 280) / 10.0f
                        val voltMv = bIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 4000) ?: 4000
                        val curMa = runCatching {
                            kotlin.math.abs((bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0) / 1000)
                        }.getOrDefault(0)
                        val prevCharging = snapshotRef.get().isCharging
                        val nowCharging = plugged != 0
                        updateSnapshot {
                            it.copy(
                                batteryPct = pct,
                                isCharging = nowCharging,
                                chargeType = mapChargeType(plugged),
                                batteryTempC = tempC,
                                batteryVoltageMv = voltMv,
                                batteryCurrentMa = curMa,
                                isQuietHours = quiet
                            )
                        }
                        if (bIntent != null && bIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) >= 0 &&
                            bIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1) > 0) {
                            runCatching { AmbientDeviceRuleRuntime.onBattery(contextSafe, pct, nowCharging, bIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }?.div(10f)) }
                        }
                        // Forward battery telemetry directly to SmartReminderEngine (Layer 0)
                        if (bIntent != null && bIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) >= 0 &&
                            bIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1) > 0) SmartReminderEngine.onBatteryTelemetry(
                            context = contextSafe,
                            pct = pct,
                            isCharging = nowCharging,
                            wasCharging = prevCharging,
                            tempC = tempC,
                            voltageMv = voltMv,
                            currentMa = curMa,
                            isQuietHours = quiet
                        )
                    }
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        updateSnapshot {
                            it.copy(
                                isPowerSaveMode = runCatching { pm?.isPowerSaveMode == true }.getOrDefault(false),
                                isQuietHours = quiet
                            )
                        }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        updateSnapshot { it.copy(isScreenInteractive = false, isKeyguardLocked = true, isQuietHours = quiet) }
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        updateSnapshot {
                            it.copy(
                                isScreenInteractive = true,
                                isKeyguardLocked = runCatching { km?.isKeyguardLocked == true }.getOrDefault(false),
                                isQuietHours = quiet
                            )
                        }
                    }
                    Intent.ACTION_USER_PRESENT -> {
                        updateSnapshot { it.copy(isScreenInteractive = true, isKeyguardLocked = false, isQuietHours = quiet) }
                        SmartReminderEngine.onUserPresent(contextSafe)
                        SupplierStockRelayEngine.onUserPresent(contextSafe)
                    }
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                        updateSnapshot {
                            it.copy(
                                ringerMode = mapRingerMode(am?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL),
                                isQuietHours = quiet
                            )
                        }
                    }
                    NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                        updateSnapshot { it.copy(isDndActive = readDndActive(nm), isQuietHours = quiet) }
                    }
                }
            }
        }
        systemReceiver = receiver
        runCatching {
            ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { systemReceiver = null }
    }

    private fun registerNetworkObserver(ctx: Context) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated) {
                    synchronized(pendingLock) {
                        pendingOfflineRunnable?.let { mainHandler.removeCallbacks(it) }
                        pendingOfflineRunnable = null
                    }
                    val next = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) NetworkState.WIFI else NetworkState.MOBILE
                    val previousNetwork = snapshotRef.get().networkState
                    val wasNotWifi = previousNetwork != NetworkState.WIFI
                    updateSnapshot { it.copy(networkState = next) }
                    runCatching { AmbientDeviceRuleRuntime.onNetwork(ctx, previousNetwork, next) }
                    if (wasNotWifi && next == NetworkState.WIFI) {
                        SmartReminderEngine.onWifiReconnected(ctx)
                    }
                }
            }

            override fun onLost(network: Network) {
                synchronized(pendingLock) {
                    if (refCount.get() <= 0) return
                    pendingOfflineRunnable?.let { mainHandler.removeCallbacks(it) }
                    val r = Runnable {
                        if (refCount.get() <= 0) return@Runnable
                        val fresh = readNetworkState(ctx)
                        val previousNetwork = snapshotRef.get().networkState
                        updateSnapshot { it.copy(networkState = fresh) }
                        runCatching { AmbientDeviceRuleRuntime.onNetwork(ctx, previousNetwork, fresh) }
                    }
                    pendingOfflineRunnable = r
                    mainHandler.postDelayed(r, NETWORK_OFFLINE_DEBOUNCE_MS)
                }
            }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onFailure { netCallback = null }
    }

    private fun registerAudioObserver(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                val route = readAudioOutputRoute(ctx, am)
                updateSnapshot { it.copy(audioOutputRoute = route) }
                DrivingModeController.onAudioRouteChanged(ctx, route, addedDevices)
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                val route = readAudioOutputRoute(ctx, am)
                updateSnapshot { it.copy(audioOutputRoute = route) }
                DrivingModeController.onAudioRouteChanged(ctx, route, null)
            }
        }
        audioCallback = cb
        runCatching { am.registerAudioDeviceCallback(cb, mainHandler) }.onFailure { audioCallback = null }
    }

    private fun updateSnapshot(transform: (DeviceContextSnapshot) -> DeviceContextSnapshot) {
        val prevSnap: DeviceContextSnapshot
        val prevPolicy: DeviceContextPolicy
        val nextSnap: DeviceContextSnapshot
        val nextHyst: DeviceContextPolicyResolver.HysteresisState
        val nextPolicy: DeviceContextPolicy
        val shouldNotify: Boolean
        synchronized(stateLock) {
            prevSnap = snapshotRef.get()
            prevPolicy = policyRef.get()
            nextSnap = transform(prevSnap).copy(updatedAtMs = System.currentTimeMillis())
            nextHyst = DeviceContextPolicyResolver.updateHysteresis(hysteresisRef.get(), nextSnap)
            hysteresisRef.set(nextHyst)
            val autoAdapt = JarvisFeatureFlags.current().phoneStateAutoAdapt
            nextPolicy = DeviceContextPolicyResolver.resolve(nextSnap, nextHyst, autoAdapt)
            snapshotRef.set(nextSnap)
            policyRef.set(nextPolicy)
            shouldNotify = prevPolicy != nextPolicy || prevSnap.batteryPct != nextSnap.batteryPct || prevSnap.isCharging != nextSnap.isCharging
        }

        // Sync key safety flags into OrganismStateBus only when changed
        if (shouldNotify) {
            OrganismStateBus.update { st ->
                st.copy(
                    thermalWarning = nextHyst.thermalLatched,
                    lowBatteryAlert = nextHyst.batteryLatched,
                    callYieldActive = nextSnap.isInCall,
                    screenOffHibernated = !nextSnap.isScreenInteractive
                )
            }
            for (l in listeners) {
                try { l(nextSnap, nextPolicy) } catch (_: Throwable) {}
            }
        }
    }

    private fun readBatteryPct(intent: Intent?): Int {
        val lvl = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        if (lvl < 0 || scale <= 0) return 100
        return ((lvl * 100f) / scale).toInt().coerceIn(0, 100)
    }

    private fun mapChargeType(plugged: Int): ChargeType = when (plugged) {
        BatteryManager.BATTERY_PLUGGED_AC -> ChargeType.AC
        BatteryManager.BATTERY_PLUGGED_USB -> ChargeType.USB
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> ChargeType.WIRELESS
        else -> ChargeType.NONE
    }

    private fun mapRingerMode(mode: Int): RingerState = when (mode) {
        AudioManager.RINGER_MODE_SILENT -> RingerState.SILENT
        AudioManager.RINGER_MODE_VIBRATE -> RingerState.VIBRATE
        else -> RingerState.NORMAL
    }

    private fun readDndActive(nm: NotificationManager?): Boolean = runCatching {
        val f = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        f == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
            f == NotificationManager.INTERRUPTION_FILTER_NONE ||
            f == NotificationManager.INTERRUPTION_FILTER_ALARMS
    }.getOrDefault(false)

    private fun readAudioOutputRoute(ctx: Context, am: AudioManager?): AudioOutputRoute {
        if (am == null) return AudioOutputRoute.SPEAKER
        val uiMode = runCatching {
            val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            um?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        }.getOrDefault(false)
        val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return AudioOutputRoute.SPEAKER
        for (d in devices) {
            when (d.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> {
                    return DeviceContextPolicyResolver.classifyBluetoothName(d.productName?.toString(), uiMode)
                }
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> {
                    return AudioOutputRoute.WIRED_HEADSET
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (d.type == AudioDeviceInfo.TYPE_BLE_HEADSET || d.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
            ) {
                return DeviceContextPolicyResolver.classifyBluetoothName(d.productName?.toString(), uiMode)
            }
        }
        return AudioOutputRoute.SPEAKER
    }

    private fun readNetworkState(ctx: Context): NetworkState = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return NetworkState.OFFLINE
        val active = cm.activeNetwork ?: return NetworkState.OFFLINE
        val caps = cm.getNetworkCapabilities(active) ?: return NetworkState.OFFLINE
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (!validated) return NetworkState.OFFLINE
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) NetworkState.WIFI else NetworkState.MOBILE
    }.getOrDefault(NetworkState.OFFLINE)
}
