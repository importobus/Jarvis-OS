package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Visual Screen Grounding Engine (JARVIS OS v2.7.0).
 *
 * When Accessibility trees fail on Weex/Flutter/WebView apps (Alibaba, Messenger,
 * Temu, Shein, Instagram), captures a 720px JPEG Q70 screenshot via Android 11+
 * `AccessibilityService.takeScreenshot()`, asks Gemini Vision for exact normalized
 * coordinates `{"found":true,"x_pct":...,"y_pct":...,"page_type":...}`, enforces
 * Restricted Zone & PolicyGate safety, and taps via gesture.
 */
object VisualScreenLocator {

    data class VisualLocateResult(
        val found: Boolean,
        val xPct: Int,
        val yPct: Int,
        val pageType: String,
        val reason: String
    )

    object VisualLocatorParser {
        fun parse(rawJson: String?): VisualLocateResult {
            val raw = rawJson?.trim().orEmpty()
            if (raw.isEmpty()) {
                return VisualLocateResult(false, 0, 0, "UNKNOWN", "empty_response")
            }
            val cleaned = raw
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) {
                return VisualLocateResult(false, 0, 0, "UNKNOWN", "no_json_object")
            }
            return try {
                val obj = JSONObject(cleaned.substring(start, end + 1))
                val found = obj.optBoolean("found", false)
                val x = obj.optInt("x_pct", -1).coerceIn(0, 100)
                val y = obj.optInt("y_pct", -1).coerceIn(0, 100)
                val pageType = obj.optString("page_type", "UNKNOWN").trim().ifBlank { "UNKNOWN" }
                val reason = obj.optString("reason", "").trim()
                if (!found || !obj.has("x_pct") || !obj.has("y_pct")) {
                    VisualLocateResult(false, 0, 0, pageType, reason.ifBlank { "not_found" })
                } else {
                    VisualLocateResult(true, x, y, pageType, reason)
                }
            } catch (_: Throwable) {
                VisualLocateResult(false, 0, 0, "UNKNOWN", "malformed_json")
            }
        }
    }

    fun toScreenPx(xPct: Int, yPct: Int, screenW: Int, screenH: Int): Pair<Float, Float> {
        val cx = (xPct.coerceIn(0, 100) / 100f) * screenW.coerceAtLeast(1)
        val cy = (yPct.coerceIn(0, 100) / 100f) * screenH.coerceAtLeast(1)
        return cx to cy
    }

    fun canInvokeRemote(isOnline: Boolean, apiKey: String?): Boolean =
        isOnline && !apiKey.isNullOrBlank()

    fun buildLocatePrompt(targetLabel: String, appLabel: String): String =
        """
        You are locating a UI element on an Android smartphone screenshot of "$appLabel".
        Target element to locate: "$targetLabel".
        Return ONLY strict JSON (no markdown, no explanation):
        {"found": true/false, "x_pct": 0-100, "y_pct": 0-100, "page_type": "HOME|SEARCH_RESULTS|MESSENGER_INBOX|CHAT_THREAD|PRODUCT_DETAIL|POPUP_AD|UNKNOWN", "reason": "short note"}
        Coordinates are integer percentages of image width (x_pct) and height (y_pct) at the exact center of the target element.
        If a blocking ad/promo popup covers the screen, return found=false and page_type="POPUP_AD".
        """.trimIndent()

    fun locateAndTap(
        context: Context,
        svc: AccessibilityService,
        targetLabel: String,
        activePkg: String,
        screenW: Int,
        screenH: Int,
        dispatchTap: (Float, Float) -> Boolean
    ): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false to "التحديد البصري يتطلب أندرويد 11 أو أحدث."
        }
        if (SkydiveEngine.isDangerousLabel(targetLabel)) {
            return false to "⚠️ توقف أمان (PolicyGate): العنصر «$targetLabel» حساس ولن أضغطه تلقائياً."
        }
        val apiKey = SecureVault.getApiKey(context)
        if (!canInvokeRemote(true, apiKey)) {
            return false to "مفتاح Gemini غير محفوظ للتحديد البصري."
        }

        val jpegBytes = captureDownscaledJpeg(svc)
            ?: return false to "تعذر التقاط لقطة الشاشة للتحليل البصري."

        val appLabel = if (activePkg.isBlank()) "Android App" else AppLauncherHelper.labelForPackage(context, activePkg)
        val prompt = buildLocatePrompt(targetLabel, appLabel)
        val rawJson = GeminiClient.analyzeImageForJson(context, jpegBytes, prompt)
        val parsed = VisualLocatorParser.parse(rawJson)

        if (parsed.pageType != "UNKNOWN" && activePkg.isNotBlank()) {
            val mappedKind = runCatching { AppPageMapEngine.AppPageKind.valueOf(parsed.pageType) }
                .getOrDefault(AppPageMapEngine.AppPageKind.UNKNOWN)
            if (mappedKind != AppPageMapEngine.AppPageKind.UNKNOWN) {
                AppPageMapEngine.upsertPageMap(
                    context = context,
                    packageName = activePkg,
                    pageKind = mappedKind,
                    signatureKey = "vision_${mappedKind.name.lowercase()}",
                    slots = emptyMap(),
                    manualLabel = false
                )
            }
        }

        if (!parsed.found) {
            return false to "لم أجد «$targetLabel» بصرياً على الشاشة (${parsed.reason})."
        }

        val restricted = AppCalibrationStore.isRestrictedElement(
            activePkg,
            "",
            "",
            targetLabel,
            parsed.xPct,
            parsed.yPct
        )
        if (restricted.restricted) {
            return false to "🛑 منطقة محظورة تحتاج موافقتك: ${restricted.reasonAr}"
        }

        val (cx, cy) = toScreenPx(parsed.xPct, parsed.yPct, screenW, screenH)
        AiCursorOverlay.moveToAndTap(cx, cy, targetLabel.take(16), fast = false, awaitGlide = true)
        return if (dispatchTap(cx, cy)) {
            true to "ضغطت على «${targetLabel.take(36)}» بالتحديد البصري الدقيق."
        } else {
            false to "حددت مكان «${targetLabel.take(36)}» بصرياً لكن تعذر اللمس."
        }
    }

    private fun captureDownscaledJpeg(svc: AccessibilityService): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        val outRef = AtomicReference<ByteArray?>(null)
        try {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                svc.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        try {
                            val hwBitmap = Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer,
                                screenshot.colorSpace
                            )
                            screenshot.hardwareBuffer.close()
                            if (hwBitmap != null) {
                                val swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap.recycle()
                                if (swBitmap != null) {
                                    val maxW = 720
                                    val scaled = if (swBitmap.width > maxW) {
                                        val ratio = maxW.toFloat() / swBitmap.width.toFloat()
                                        val targetH = (swBitmap.height * ratio).toInt().coerceAtLeast(1)
                                        Bitmap.createScaledBitmap(swBitmap, maxW, targetH, true).also {
                                            swBitmap.recycle()
                                        }
                                    } else {
                                        swBitmap
                                    }
                                    val baos = ByteArrayOutputStream()
                                    scaled.compress(Bitmap.CompressFormat.JPEG, 70, baos)
                                    scaled.recycle()
                                    outRef.set(baos.toByteArray())
                                }
                            }
                        } catch (_: Throwable) {
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(3_000L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            return null
        }
        return outRef.get()
    }
}
