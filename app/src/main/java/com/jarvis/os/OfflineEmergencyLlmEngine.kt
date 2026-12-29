package com.jarvis.os

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// ─────────────────────────────────────────────────────────────────────────────
// 1. PURE-JVM POLICY LAYER (100% JUnit 4 testable with zero Android mocks)
// ─────────────────────────────────────────────────────────────────────────────

enum class LocalLlmModelProfile(
    val id: String,
    val displayNameAr: String,
    val approxSizeMb: Int,
    val minFreeRamMb: Int,
    val defaultFileName: String,
    val ollamaTag: String,
    val recommendedRole: String
) {
    QWEN_2_5_1_5B_Q4_K_M(
        id = "qwen2.5-1.5b-instruct-q4_k_m",
        displayNameAr = "Qwen 2.5 1.5B (Q4_K_M) • ~986 MB",
        approxSizeMb = 986,
        minFreeRamMb = 1800,
        defaultFileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
        ollamaTag = "qwen2.5:1.5b-instruct-q4_K_M",
        recommendedRole = "الافتراضي • الأفضل للعربية"
    ),
    GEMMA_3_1B_Q4_K_M(
        id = "gemma-3-1b-it-q4_k_m",
        displayNameAr = "Gemma 3 1B (Q4_K_M) • ~760 MB",
        approxSizeMb = 760,
        minFreeRamMb = 1800,
        defaultFileName = "gemma-3-1b-it-q4_k_m.gguf",
        ollamaTag = "gemma3:1b-it-q4_K_M",
        recommendedRole = "الأسرع • أقل حرارة واستهلاكاً"
    );

    companion object {
        fun fromId(raw: String?): LocalLlmModelProfile =
            values().firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: QWEN_2_5_1_5B_Q4_K_M
    }
}

data class LocalLlmHardwareInput(
    val tempC: Float,
    val isCharging: Boolean,
    val batteryPct: Int,
    val voltageMv: Int,
    val availRamMb: Int,
    val inPhoneCall: Boolean = false
)

enum class LocalLlmBlockReason(val arabicMessage: String) {
    NONE("جاهز للتشغيل المحلي"),
    IN_PHONE_CALL("تم حظر التشغيل المحلي: مكالمة صوتية نشطة"),
    THERMAL_HIGH("تم حظر التشغيل المحلي: حرارة مرتفعة (≥42.5°C)"),
    THERMAL_HIGH_CHARGING("تم حظر التشغيل المحلي: حرارة مرتفعة أثناء الشحن (≥41.0°C)"),
    BATTERY_LOW("تم حظر التشغيل المحلي: البطارية منخفضة (≤15%)"),
    VOLTAGE_CRITICAL("تم حظر التشغيل المحلي: جهد البطارية حرج (2.50V–3.55V)"),
    RAM_LOW("تم حظر التشغيل المحلي: الذاكرة المتاحة أقل من 1800 MB")
}

data class LocalLlmGateResult(
    val allowed: Boolean,
    val reason: LocalLlmBlockReason,
    val detailAr: String,
    val forceUnload: Boolean = false
)

enum class LocalLlmRouteMode {
    CLOUD_NORMAL,
    LOCAL_EMERGENCY_FALLBACK,
    LOCAL_PRIVATE_STRICT
}

data class LocalLlmInferenceConfig(
    val maxTokens: Int = OfflineLlmPolicy.MAX_TOKENS,
    val nThreads: Int = OfflineLlmPolicy.N_THREADS,
    val nCtx: Int = OfflineLlmPolicy.N_CTX,
    val temperature: Double = 0.2,
    val idleUnloadTtlMs: Long = OfflineLlmPolicy.IDLE_UNLOAD_TTL_MS,
    val unloadImmediatelyAfterInfer: Boolean = true
)

data class LocalLlmRequest(
    val prompt: String,
    val systemPrompt: String = OfflineLlmPolicy.SAFE_TEXT_ONLY_SYSTEM_PROMPT,
    val model: LocalLlmModelProfile = LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M,
    val modelPathOrUri: String = "",
    val config: LocalLlmInferenceConfig = LocalLlmInferenceConfig(),
    val routeMode: LocalLlmRouteMode = LocalLlmRouteMode.LOCAL_EMERGENCY_FALLBACK
)

sealed class LocalLlmResult {
    data class Success(
        val text: String,
        val backendName: String,
        val modelId: String,
        val latencyMs: Long,
        val unloadedImmediately: Boolean,
        val safetyStripped: Boolean = false
    ) : LocalLlmResult()

    data class Blocked(val gate: LocalLlmGateResult) : LocalLlmResult()
    data class Unavailable(val reasonAr: String) : LocalLlmResult()
    data class Error(val reasonAr: String) : LocalLlmResult()
}

data class LocalLlmSanitizedOutput(
    val text: String,
    val strippedUnsafeContent: Boolean
)

/**
 * Pure-JVM deterministic policy & safety firewall for Offline Emergency Local LLM.
 * Targets Itel S25 Ultra (Unisoc Tiger T620, 2xA75 + 6xA55, 8 GB RAM, Android 15).
 */
object OfflineLlmPolicy {
    const val TEMP_LIMIT_C = 42.5f
    const val TEMP_LIMIT_CHARGING_C = 41.0f
    const val TEMP_HARD_STOP_C = 47.0f
    const val MIN_BATTERY_PCT = 16
    const val VOLT_CRITICAL_MIN_MV = 2500
    const val VOLT_CRITICAL_MAX_MV = 3550
    const val MIN_AVAIL_RAM_MB = 1800

    const val MAX_TOKENS = 192
    const val N_THREADS = 2
    const val N_CTX = 1024
    const val IDLE_UNLOAD_TTL_MS = 35_000L

    private val LOCAL_ONLY_PREFIXES = listOf(
        "أوفلاين:", "اوفلاين:", "اووفلاين:",
        "محلي:", "محليا:", "محلياً:",
        "offline:", "local:"
    )

    const val SAFE_TEXT_ONLY_SYSTEM_PROMPT =
        "أنت مساعد عربي طارئ يعمل محلياً داخل الجهاز بدون إنترنت. أجب بنص عربي مختصر ومفيد فقط. " +
            "ممنوع منعاً باتاً إصدار أوامر أو استدعاء أدوات أو إرسال رسائل واتساب أو إجراء مكالمات أو كتابة صيغ JSON أو CMD:."

    private val UNSAFE_DIRECTIVE_PATTERNS = listOf(
        Regex("(?i)<\\s*action\\s*>.*?<\\s*/\\s*action\\s*>", RegexOption.DOT_MATCHES_ALL),
        Regex("(?i)<\\s*tool_call\\s*>.*?<\\s*/\\s*tool_call\\s*>", RegexOption.DOT_MATCHES_ALL),
        Regex("(?i)\\[\\[\\s*TOOL\\s*:.*?]]"),
        Regex("(?i)\\bCMD\\s*:.*"),
        Regex("(?i)\"functionCall\"\\s*:.*"),
        Regex("(?i)\"tool_calls\"\\s*:.*"),
        Regex("(?i)\\b(send_message|place_call|open_app|open_chat|schedule_reminder|save_memory)\\s*\\([^)]*\\)"),
        Regex("(?i)ACTION\\s*:\\s*(SEND|CALL|CLICK|TAP|SWIPE|A11Y).*")
    )

    fun evaluateHardwareGate(hw: LocalLlmHardwareInput): LocalLlmGateResult {
        val tempStr = String.format(Locale.US, "%.1f°C", hw.tempC)
        val voltStr = if (hw.voltageMv in 2500..4600) {
            String.format(Locale.US, "%.2fV", hw.voltageMv / 1000f)
        } else {
            "${hw.voltageMv}mV"
        }

        if (hw.inPhoneCall) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.IN_PHONE_CALL,
                detailAr = LocalLlmBlockReason.IN_PHONE_CALL.arabicMessage,
                forceUnload = true
            )
        }
        if (hw.tempC >= TEMP_HARD_STOP_C) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.THERMAL_HIGH,
                detailAr = "${LocalLlmBlockReason.THERMAL_HIGH.arabicMessage} • حرج: $tempStr",
                forceUnload = true
            )
        }
        if (hw.isCharging && hw.tempC >= TEMP_LIMIT_CHARGING_C) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.THERMAL_HIGH_CHARGING,
                detailAr = "${LocalLlmBlockReason.THERMAL_HIGH_CHARGING.arabicMessage} • الحالي: $tempStr (شاحن متصل)",
                forceUnload = true
            )
        }
        if (hw.tempC >= TEMP_LIMIT_C) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.THERMAL_HIGH,
                detailAr = "${LocalLlmBlockReason.THERMAL_HIGH.arabicMessage} • الحالي: $tempStr",
                forceUnload = true
            )
        }
        if (!hw.isCharging && hw.batteryPct <= (MIN_BATTERY_PCT - 1)) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.BATTERY_LOW,
                detailAr = "${LocalLlmBlockReason.BATTERY_LOW.arabicMessage} • الحالي: ${hw.batteryPct}%",
                forceUnload = true
            )
        }
        if (!hw.isCharging && hw.voltageMv in VOLT_CRITICAL_MIN_MV..VOLT_CRITICAL_MAX_MV) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.VOLTAGE_CRITICAL,
                detailAr = "${LocalLlmBlockReason.VOLTAGE_CRITICAL.arabicMessage} • الحالي: $voltStr",
                forceUnload = true
            )
        }
        if (hw.availRamMb < MIN_AVAIL_RAM_MB) {
            return LocalLlmGateResult(
                allowed = false,
                reason = LocalLlmBlockReason.RAM_LOW,
                detailAr = "${LocalLlmBlockReason.RAM_LOW.arabicMessage} • المتاح: ${hw.availRamMb} MB",
                forceUnload = false
            )
        }
        return LocalLlmGateResult(
            allowed = true,
            reason = LocalLlmBlockReason.NONE,
            detailAr = "البوابة مفتوحة ✓ ($tempStr • ${hw.batteryPct}% • $voltStr • RAM ${hw.availRamMb} MB)",
            forceUnload = false
        )
    }

    fun recommendProfile(availRamMb: Int, tempC: Float): LocalLlmModelProfile {
        return if (availRamMb >= 2600 && tempC < 39.0f) {
            LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M
        } else {
            LocalLlmModelProfile.GEMMA_3_1B_Q4_K_M
        }
    }

    fun shouldUnloadForIdle(lastActivityMs: Long, nowMs: Long, ttlMs: Long = IDLE_UNLOAD_TTL_MS): Boolean {
        if (lastActivityMs <= 0L) return false
        return (nowMs - lastActivityMs) >= ttlMs
    }

    fun extractExplicitLocalPrompt(rawInput: String): String? {
        val trimmed = rawInput.trim()
        val low = trimmed.lowercase(Locale.ROOT)
        for (prefix in LOCAL_ONLY_PREFIXES) {
            if (low.startsWith(prefix.lowercase(Locale.ROOT))) {
                return trimmed.substring(prefix.length).trim()
            }
        }
        return null
    }

    fun decideRoute(
        rawInput: String,
        vaultZone: VaultZone? = null,
        cloudAvailable: Boolean,
        featureEnabled: Boolean
    ): LocalLlmRouteMode {
        val explicitLocal = extractExplicitLocalPrompt(rawInput) != null
        if (vaultZone == VaultZone.PERSONAL || explicitLocal) {
            return LocalLlmRouteMode.LOCAL_PRIVATE_STRICT
        }
        if (!cloudAvailable && featureEnabled) {
            return LocalLlmRouteMode.LOCAL_EMERGENCY_FALLBACK
        }
        return LocalLlmRouteMode.CLOUD_NORMAL
    }

    fun sanitizeTextOnlyOutput(raw: String): LocalLlmSanitizedOutput {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return LocalLlmSanitizedOutput("", strippedUnsafeContent = false)
        var stripped = false
        var clean = trimmed
        for (rx in UNSAFE_DIRECTIVE_PATTERNS) {
            if (rx.containsMatchIn(clean)) {
                stripped = true
                clean = rx.replace(clean, "").trim()
            }
        }
        clean = clean.replace(Regex("\\s{2,}"), " ").trim()
        if (clean.isEmpty() && stripped) {
            clean = "تم حظر مخرج غير نصي من النموذج المحلي (وضع نصي آمن فقط)."
        }
        return LocalLlmSanitizedOutput(text = clean, strippedUnsafeContent = stripped)
    }

    fun clampConfig(cfg: LocalLlmInferenceConfig): LocalLlmInferenceConfig = cfg.copy(
        maxTokens = cfg.maxTokens.coerceIn(16, MAX_TOKENS),
        nThreads = cfg.nThreads.coerceIn(1, N_THREADS),
        nCtx = cfg.nCtx.coerceIn(256, N_CTX),
        temperature = cfg.temperature.coerceIn(0.0, 0.7),
        idleUnloadTtlMs = cfg.idleUnloadTtlMs.coerceIn(10_000L, 45_000L)
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// 2. BACKEND ABSTRACTION + ZERO-NDK HTTP BRIDGE
// ─────────────────────────────────────────────────────────────────────────────

interface LocalLlmBackend {
    val name: String
    fun isAvailable(timeoutMs: Long = 600L): Boolean
    fun infer(request: LocalLlmRequest): LocalLlmResult
    fun unload(): Boolean
}

class LocalLlmHttpBridge(
    private val baseUrlProvider: () -> String
) : LocalLlmBackend {

    override val name: String = "HTTP_BRIDGE"
    private val jsonMediaType = "application/json; charset=UTF-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(java.net.Proxy.NO_PROXY)
            .build()
    }

    private fun normalizedBaseUrl(): String? =
        FunctionalSafetyPolicy.localBridgeUrl(baseUrlProvider())

    private var protocol = "openai"
    private var loadedModel: String? = null
    private fun boundedBody(resp: okhttp3.Response): String {
        val bytes = resp.peekBody(1_048_577).bytes()
        require(bytes.size <= 1_048_576) { "Response too large" }
        return bytes.toString(Charsets.UTF_8)
    }

    override fun isAvailable(timeoutMs: Long): Boolean {
        val base = normalizedBaseUrl() ?: return false
        val safeTimeout = timeoutMs.coerceAtLeast(150L)
        val probe = httpClient.newBuilder()
            .connectTimeout(safeTimeout, TimeUnit.MILLISECONDS)
            .readTimeout(safeTimeout, TimeUnit.MILLISECONDS)
            .callTimeout(safeTimeout, TimeUnit.MILLISECONDS).build()
        fun get(path: String): String? = runCatching {
            probe.newCall(Request.Builder().url("$base$path").get().build()).execute().use {
                if(it.isSuccessful) boundedBody(it) else null
            }
        }.getOrNull()
        // Ollama native protocol requires a valid model-list document, not an HTML 200.
        val tags = get("/api/tags")
        if (tags != null && runCatching { JSONObject(tags).has("models") && JSONObject(tags).optJSONArray("models") != null }.getOrDefault(false)) {
            protocol = "ollama"
            return true
        }
        protocol = "openai"
        return get("/health") != null || get("/v1/models")?.let {
            runCatching { JSONObject(it).optJSONArray("data") != null }.getOrDefault(false)
        } == true
    }

    override fun infer(request: LocalLlmRequest): LocalLlmResult {
        val base = normalizedBaseUrl() ?: return LocalLlmResult.Error("عنوان الجسر غير محلي أو غير صالح.")
        val cfg = OfflineLlmPolicy.clampConfig(request.config)
        val startMs = MonotonicTtlClock.nowMs()

        return try {
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", request.systemPrompt))
                .put(JSONObject().put("role", "user").put("content", request.prompt))

            val bodyJson = JSONObject()
                .put("model", request.model.id)
                .put("messages", messages)
                .put("stream", false)
                .put("max_tokens", cfg.maxTokens)
                .put("temperature", cfg.temperature)
                .put("n_threads", cfg.nThreads)
                .put("n_ctx", cfg.nCtx)
                .put("cache_prompt", false)
                .put("keep_alive", if (cfg.unloadImmediatelyAfterInfer) 0 else "${cfg.idleUnloadTtlMs / 1000}s")

            val model = if (protocol == "ollama") request.model.ollamaTag else request.model.id
            val payload = if (protocol == "ollama") JSONObject()
                .put("model", model).put("messages", messages).put("stream", false)
                .put("keep_alive", if(cfg.unloadImmediatelyAfterInfer) 0 else "${cfg.idleUnloadTtlMs / 1000}s")
                .put("options", JSONObject().put("num_predict", cfg.maxTokens).put("num_ctx", cfg.nCtx)
                    .put("num_thread", cfg.nThreads).put("temperature", cfg.temperature))
                else bodyJson
            val req = Request.Builder()
                .url("$base" + if(protocol == "ollama") "/api/chat" else "/v1/chat/completions")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            val (code, raw) = httpClient.newCall(req).execute().use { resp ->
                resp.code to boundedBody(resp)
            }
            if (code !in 200..299) {
                return LocalLlmResult.Error("جسر LLM المحلي أعاد الخطأ HTTP $code.")
            }

            loadedModel = model
            val rawText = if (protocol == "ollama") JSONObject(raw).optJSONObject("message")?.optString("content").orEmpty()
                else parseCompletionText(raw)
            if (rawText.isBlank()) {
                return LocalLlmResult.Error("أعاد النموذج المحلي رداً فارغاً.")
            }
            val safe = OfflineLlmPolicy.sanitizeTextOnlyOutput(rawText)
            // keep_alive=0 is a request to release the model, not direct RAM measurement.
            val unloaded = if (cfg.unloadImmediatelyAfterInfer && protocol == "ollama") unload() else false
            LocalLlmResult.Success(
                text = safe.text,
                backendName = "$name/$protocol",
                modelId = model,
                latencyMs = (MonotonicTtlClock.nowMs() - startMs).coerceAtLeast(0L),
                unloadedImmediately = unloaded,
                safetyStripped = safe.strippedUnsafeContent
            )
        } catch (t: Throwable) {
            LocalLlmResult.Error("تعذّر الاتصال بجسر LLM المحلي ($base): ${t.javaClass.simpleName}")
        }
    }

    override fun unload(): Boolean {
        val base = normalizedBaseUrl() ?: return false
        val shortClient = httpClient.newBuilder()
            .connectTimeout(800, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .callTimeout(1500, TimeUnit.MILLISECONDS)
            .build()

        // A llama-server slot erase clears KV cache, not model weights. Do not claim RAM release.
        if(protocol != "ollama") return false
        val model = loadedModel ?: return false
        return runCatching {
            val payload = JSONObject().put("model", model).put("keep_alive", 0).toString()
            val req = Request.Builder().url("$base/api/generate")
                .post(payload.toRequestBody(jsonMediaType)).build()
            shortClient.newCall(req).execute().use {
                it.isSuccessful && JSONObject(boundedBody(it)).optString("done_reason") == "unload"
            }
        }.getOrDefault(false).also { if(it) loadedModel = null }
    }

    private fun parseCompletionText(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val choices = root.optJSONArray("choices") ?: return ""
            val first = choices.optJSONObject(0) ?: return ""
            first.optJSONObject("message")?.optString("content", "")?.trim()
                ?: first.optString("text", "").trim()
        } catch (_: Throwable) {
            ""
        }
    }
}

object LocalLlmJniStubBackend : LocalLlmBackend {
    override val name: String = "JNI_LLAMA_CPP"

    override fun isAvailable(timeoutMs: Long): Boolean = false // JNI inference is not implemented.

    override fun infer(request: LocalLlmRequest): LocalLlmResult =
        LocalLlmResult.Unavailable("مكتبة JNI (libjarvis_llama_jni.so) غير مدمجة في APK — استخدم جسر HTTP المحلي.")

    override fun unload(): Boolean = false
}

// ─────────────────────────────────────────────────────────────────────────────
// 3. ORCHESTRATOR + OBSIDIAN SETTINGS BOTTOMSHEET
// ─────────────────────────────────────────────────────────────────────────────

object OfflineEmergencyLlmEngine {
    const val DEFAULT_BRIDGE_URL = "http://127.0.0.1:8080"
    private const val PREFS_NAME = "jarvis_ai_config"
    private const val KEY_MODEL_ID = "offline_llm_model_id"
    private const val KEY_BRIDGE_URL = "offline_llm_bridge_url"
    private const val KEY_GGUF_PATH = "offline_llm_gguf_path"

    private val busy = AtomicBoolean(false)
    private val lastActivityMs = AtomicLong(0L)
    private val activeBackendRef = AtomicReference<LocalLlmBackend?>(null)
    private val idleHandler = Handler(Looper.getMainLooper())
    private var idleUnloadRunnable: Runnable? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSelectedModel(context: Context): LocalLlmModelProfile =
        LocalLlmModelProfile.fromId(prefs(context).getString(KEY_MODEL_ID, LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M.id))

    fun setSelectedModel(context: Context, model: LocalLlmModelProfile) {
        prefs(context).edit().putString(KEY_MODEL_ID, model.id).apply()
    }

    fun getBridgeUrl(context: Context): String =
        prefs(context).getString(KEY_BRIDGE_URL, DEFAULT_BRIDGE_URL).orEmpty().ifBlank { DEFAULT_BRIDGE_URL }

    fun setBridgeUrl(context: Context, url: String) {
        val clean = url.trim().ifBlank { DEFAULT_BRIDGE_URL }
        prefs(context).edit().putString(KEY_BRIDGE_URL, clean).apply()
    }

    fun getGgufPath(context: Context): String =
        prefs(context).getString(KEY_GGUF_PATH, "").orEmpty()

    fun setGgufPath(context: Context, pathOrUri: String) {
        prefs(context).edit().putString(KEY_GGUF_PATH, pathOrUri.trim()).apply()
    }

    fun readHardwareInput(context: Context): LocalLlmHardwareInput {
        val snap = DeviceContextMonitor.currentSnapshot()
        val health = SystemHealthGuard.check(context, isUserInitiated = true)
        val availRamMb = runCatching {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            (mi.availMem / (1024L * 1024L)).toInt()
        }.getOrDefault(0)
        return LocalLlmHardwareInput(
            tempC = if (snap.updatedAtMs > 0L) snap.batteryTempC else health.tempC,
            isCharging = if (snap.updatedAtMs > 0L) snap.isCharging else health.charging,
            batteryPct = if (snap.updatedAtMs > 0L) snap.batteryPct else health.batteryPct,
            voltageMv = if (snap.updatedAtMs > 0L) snap.batteryVoltageMv else health.voltageMv,
            availRamMb = availRamMb,
            inPhoneCall = snap.isInCall
        )
    }

    private fun resolveBackend(context: Context): LocalLlmBackend {
        val endpoint = getBridgeUrl(context)
        return LocalLlmHttpBridge { endpoint }
    }

    private fun scheduleIdleUnload(backend: LocalLlmBackend, ttlMs: Long) {
        idleUnloadRunnable?.let { idleHandler.removeCallbacks(it) }
        val r = Runnable {
            if (activeBackendRef.get() === backend && busy.compareAndSet(false, true)) {
                Thread { try { runCatching { backend.unload() } } finally { busy.set(false) } }.apply {
                    name = "JarvisOfflineLlmUnload"
                    isDaemon = true
                    start()
                }
            }
        }
        idleUnloadRunnable = r
        idleHandler.postDelayed(r, ttlMs)
    }

    fun forceUnload(context: Context): Boolean {
        idleUnloadRunnable?.let { idleHandler.removeCallbacks(it) }
        idleUnloadRunnable = null
        if (!busy.compareAndSet(false, true)) return false
        return try { activeBackendRef.get()?.unload() ?: false } finally { busy.set(false) }
    }

    fun inferOnDemand(
        context: Context,
        rawPrompt: String,
        routeMode: LocalLlmRouteMode = LocalLlmRouteMode.LOCAL_EMERGENCY_FALLBACK,
        unloadImmediately: Boolean = true
    ): LocalLlmResult {
        val hw = readHardwareInput(context)
        val gate = OfflineLlmPolicy.evaluateHardwareGate(hw)
        if (!gate.allowed) {
            if (gate.forceUnload && !busy.get()) forceUnload(context)
            return LocalLlmResult.Blocked(gate)
        }

        if (!busy.compareAndSet(false, true)) {
            return LocalLlmResult.Unavailable("النموذج المحلي مشغول بطلب آخر حالياً.")
        }
        return try {
            idleUnloadRunnable?.let { idleHandler.removeCallbacks(it) }
            val backend = resolveBackend(context)
            activeBackendRef.set(backend)
            if (!backend.isAvailable(timeoutMs = 700L)) {
                return LocalLlmResult.Unavailable(
                    "جسر النموذج المحلي (${getBridgeUrl(context)}) غير متصل حالياً. شغّل llama-server أو Ollama محلياً ثم أعد المحاولة."
                )
            }
            val cleanedPrompt = OfflineLlmPolicy.extractExplicitLocalPrompt(rawPrompt) ?: rawPrompt.trim()
            if(cleanedPrompt.isBlank()) return LocalLlmResult.Error("أدخل سؤالًا محليًا.")
            val req = LocalLlmRequest(
                prompt = cleanedPrompt,
                model = getSelectedModel(context),
                modelPathOrUri = getGgufPath(context),
                config = LocalLlmInferenceConfig(unloadImmediatelyAfterInfer = unloadImmediately),
                routeMode = routeMode
            )
            val result = backend.infer(req)
            lastActivityMs.set(MonotonicTtlClock.nowMs())
            if (!unloadImmediately) {
                scheduleIdleUnload(backend, req.config.idleUnloadTtlMs)
            }
            result
        } finally {
            busy.set(false)
        }
    }

    fun formatAsCommandResponse(result: LocalLlmResult, routeMode: LocalLlmRouteMode): CommandResponse {
        val prefix = if (routeMode == LocalLlmRouteMode.LOCAL_PRIVATE_STRICT) {
            "🔒 رد عبر جسر محلي (جارفس لا يرسل الطلب إلى Gemini)"
        } else {
            "📡 وضع الطوارئ الأوفلاين (نصي آمن فقط)"
        }
        return when (result) {
            is LocalLlmResult.Success -> {
                val unloadTag = if (result.unloadedImmediately) " • أكّد الجسر طلب التفريغ" else ""
                CommandResponse("$prefix\n${result.text}\n(${result.modelId} • ${result.latencyMs}ms$unloadTag)")
            }
            is LocalLlmResult.Blocked -> CommandResponse("⚠️ ${result.gate.detailAr}")
            is LocalLlmResult.Unavailable -> CommandResponse("📡 ${result.reasonAr}")
            is LocalLlmResult.Error -> CommandResponse("⚠️ ${result.reasonAr}")
        }
    }

    fun showSettingsSheet(activity: Activity) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun cardBg(stroke: String = "#263248", fill: String = "#161E2E") = GradientDrawable().apply {
            setColor(Color.parseColor(fill))
            cornerRadius = px(12).toFloat()
            setStroke(px(1).coerceAtLeast(1), Color.parseColor(stroke))
        }

        val dialog = BottomSheetDialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(px(16), px(14), px(16), px(18))
        }

        val titleTv = TextView(activity).apply {
            text = "🧠 وضع الطوارئ الأوفلاين (On-Demand Local LLM)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 15.5f
            setPadding(0, 0, 0, px(6))
        }
        val subtitleTv = TextView(activity).apply {
            text = "يحتاج خادم llama-server أو Ollama يعمل على الهاتف؛ النموذج غير مضمّن في APK. اختر خادمًا موثوقًا لا يمرّر الطلبات للسحابة. التفريغ يعتمد على الخادم. نص فقط (بدون أوامر)."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, 0, 0, px(10))
        }

        val hw = readHardwareInput(activity)
        val gate = OfflineLlmPolicy.evaluateHardwareGate(hw)
        val gateBanner = TextView(activity).apply {
            text = gate.detailAr
            setTextColor(Color.parseColor(if (gate.allowed) "#22C55E" else "#F59E0B"))
            textSize = 12f
            background = cardBg(stroke = if (gate.allowed) "#22C55E" else "#F59E0B")
            setPadding(px(12), px(10), px(12), px(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(10) }
        }

        val rgModels = RadioGroup(activity).apply {
            orientation = RadioGroup.VERTICAL
            background = cardBg()
            setPadding(px(10), px(8), px(10), px(8))
        }
        val currentModel = getSelectedModel(activity)
        val rbMap = LinkedHashMap<Int, LocalLlmModelProfile>()
        for (m in LocalLlmModelProfile.values()) {
            val rb = RadioButton(activity).apply {
                id = View.generateViewId()
                text = "${m.displayNameAr}\n${m.recommendedRole}"
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12f
                isChecked = (m == currentModel)
                setPadding(px(4), px(6), px(4), px(6))
            }
            rbMap[rb.id] = m
            rgModels.addView(rb)
        }

        val etBridgeUrl = EditText(activity).apply {
            hint = "رابط الجسر المحلي (مثال: http://127.0.0.1:8080)"
            setText(getBridgeUrl(activity))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            background = cardBg()
            setPadding(px(12), px(10), px(12), px(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(10) }
        }

        val etGgufPath = EditText(activity).apply {
            hint = "مسار ملف .gguf الخارجي (اختياري • لا يُدمج داخل APK)"
            setText(getGgufPath(activity))
            setHintTextColor(Color.parseColor("#8FA0B8"))
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12f
            background = cardBg()
            setPadding(px(12), px(10), px(12), px(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(8) }
        }

        val tvTestOut = TextView(activity).apply {
            text = ""
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            setPadding(0, px(8), 0, px(6))
            visibility = View.GONE
        }

        val actionsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(10) }
        }

        fun makeBtn(label: String, fillHex: String, textColor: Int, onTap: () -> Unit) = Button(activity).apply {
            text = label
            textSize = 11.5f
            isAllCaps = false
            setTextColor(textColor)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(fillHex))
                cornerRadius = px(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, px(48), 1f).apply { marginEnd = px(6) }
            setOnClickListener { onTap() }
        }

        actionsRow.addView(makeBtn("حفظ", "#38BDF8", Color.parseColor("#06101B")) {
            val chosen = rbMap[rgModels.checkedRadioButtonId] ?: LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M
            setSelectedModel(activity, chosen)
            setBridgeUrl(activity, etBridgeUrl.text?.toString().orEmpty())
            setGgufPath(activity, etGgufPath.text?.toString().orEmpty())
            Toast.makeText(activity, "تم حفظ إعدادات الأوفلاين (${chosen.id}) ✅", Toast.LENGTH_SHORT).show()
        })

        actionsRow.addView(makeBtn("اختبار الآن", "#1E293B", Color.parseColor("#38BDF8")) {
            val chosen = rbMap[rgModels.checkedRadioButtonId] ?: LocalLlmModelProfile.QWEN_2_5_1_5B_Q4_K_M
            setSelectedModel(activity, chosen)
            setBridgeUrl(activity, etBridgeUrl.text?.toString().orEmpty())
            tvTestOut.visibility = View.VISIBLE
            tvTestOut.text = "⏳ جاري فحص البوابة واختبار النموذج المحلي..."
            JarvisExecutors.cloudNet.execute {
                val res = inferOnDemand(activity, "مرحباً، اختبر جاهزية الوضع الأوفلاين بجملة قصيرة.", LocalLlmRouteMode.LOCAL_PRIVATE_STRICT)
                val formatted = formatAsCommandResponse(res, LocalLlmRouteMode.LOCAL_PRIVATE_STRICT).message
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        tvTestOut.text = formatted
                    }
                }
            }
        })

        actionsRow.addView(makeBtn("تفريغ RAM", "#1E293B", Color.parseColor("#F59E0B")) {
            JarvisExecutors.cloudNet.execute {
                val ok = forceUnload(activity)
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(
                            activity,
                            if (ok) "أكّد الخادم تفريغ النموذج" else "لم يؤكد الخادم تفريغ النموذج أو لا يدعمه",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        })

        val scroll = ScrollView(activity).apply {
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleTv)
                addView(subtitleTv)
                addView(gateBanner)
                addView(rgModels)
                addView(etBridgeUrl)
                addView(etGgufPath)
                addView(actionsRow)
                addView(tvTestOut)
            }
            addView(body)
        }

        root.addView(scroll)
        dialog.setContentView(root)
        dialog.show()
    }
}
