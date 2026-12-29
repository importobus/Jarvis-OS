package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Lightweight guided on-device UI Mapper ("جلسة مسح التطبيقات").
 * Zero background polling, zero extra Gradle dependencies, privacy-scrubbed JSON output.
 *
 * Flow:
 * 1. User says "امسح تطبيق واتساب" / "امسح تطبيق علي بابا"
 * 2. Opens target app and shows a compact bottom floating capsule (📸 التقط | 📤 تصدير | ✕)
 * 3. User navigates through screens and taps "📸 التقط" (or says "التقط الشاشة" / "مسح الشاشة")
 * 4. Tapping "📤 تصدير" (or saying "تصدير خريطة التطبيق") writes filesDir/app_maps/<pkg>_map.json
 *    and copies the JSON to clipboard for immediate selector locking.
 */
object AppUiMapper {

    internal data class MappedNode(
        val viewId: String,
        val className: String,
        val text: String,
        val desc: String,
        val clickable: Boolean,
        val scrollable: Boolean,
        val editable: Boolean,
        val scrollActions: List<String>,
        val boundsPct: List<Int>
    )

    internal data class ScreenSnapshot(
        val screenIndex: Int,
        val packageName: String,
        val screenW: Int,
        val screenH: Int,
        val capturedAtMs: Long,
        val nodes: List<MappedNode>
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioWorker = Executors.newSingleThreadExecutor()
    private val phoneRegex = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s\\-()]{5,}\\d)(?!\\d)")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    @Volatile private var active = false
    @Volatile private var targetPackage = ""
    @Volatile private var targetAppLabel = ""
    @Volatile private var capsuleView: View? = null
    @Volatile private var wmRef: WindowManager? = null
    private val capturedScreens = CopyOnWriteArrayList<ScreenSnapshot>()

    fun isSessionActive(): Boolean = active
    fun capturedCount(): Int = capturedScreens.size

    /**
     * Pure-Kotlin privacy scrubber: masks phone numbers (7+ digits) and emails, trims length.
     */
    internal fun scrubSensitiveText(raw: String, maxLen: Int = 64): String {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return ""
        val noPhone = phoneRegex.replace(cleaned) { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits >= 7) "[PHONE]" else m.value
        }
        val noEmail = emailRegex.replace(noPhone, "[EMAIL]")
        return noEmail.take(maxLen)
    }

    internal fun buildScreenSnapshotJson(snapshot: ScreenSnapshot): JSONObject {
        val arr = JSONArray()
        for (n in snapshot.nodes) {
            val obj = JSONObject()
                .put("id", n.viewId)
                .put("cls", n.className)
                .put("t", n.text)
                .put("d", n.desc)
                .put("clk", n.clickable)
                .put("scr", n.scrollable)
                .put("edt", n.editable)
            if (n.scrollActions.isNotEmpty()) {
                val sa = JSONArray()
                n.scrollActions.forEach { sa.put(it) }
                obj.put("scrollActions", sa)
            }
            val b = JSONArray()
            n.boundsPct.forEach { b.put(it) }
            obj.put("bPct", b)
            arr.put(obj)
        }
        return JSONObject()
            .put("screenIndex", snapshot.screenIndex)
            .put("packageName", snapshot.packageName)
            .put("screenW", snapshot.screenW)
            .put("screenH", snapshot.screenH)
            .put("capturedAtMs", snapshot.capturedAtMs)
            .put("nodeCount", snapshot.nodes.size)
            .put("nodes", arr)
    }

    internal fun buildExportJson(
        packageName: String,
        appLabel: String,
        screens: List<ScreenSnapshot>
    ): String {
        val screensArr = JSONArray()
        screens.forEach { screensArr.put(buildScreenSnapshotJson(it)) }
        return JSONObject()
            .put("schema", "jarvis_app_ui_map_v1")
            .put("packageName", packageName)
            .put("appLabel", appLabel)
            .put("screenCount", screens.size)
            .put("screens", screensArr)
            .toString()
    }

    fun startSession(
        context: Context,
        svc: AccessibilityService,
        packageName: String,
        appLabel: String
    ): String {
        if (active) stopSession(context, announce = false)
        capturedScreens.clear()
        targetPackage = packageName
        targetAppLabel = appLabel.ifBlank { AppLauncherHelper.labelForPackage(context, packageName) }
        active = true

        showMapperCapsule(svc, context.applicationContext)

        if (packageName.isNotBlank()) {
            if (packageName == "com.whatsapp.w4b" || packageName == "com.whatsapp") {
                ActionEngine.launchWhatsAppForProfile(context, svc, "PRIMARY", preferredPackage = packageName)
            } else {
                AppLauncherHelper.launchApp(context, AppLauncherHelper.AppMatch(packageName, targetAppLabel))
            }
        }
        VoiceOutputManager.speakAlways(context, "بدأت جلسة مسح $targetAppLabel. تنقّل بين الشاشات واضغط التقط في الشريط السفلي.")
        return "🗺️ بدأت جلسة مسح «$targetAppLabel» — تنقّل بين الشاشات واضغط «📸 التقط» ثم «📤 تصدير»."
    }

    fun captureCurrentScreen(context: Context, svc: AccessibilityService): Pair<Boolean, String> {
        val root = ActionEngine.resolveExternalRoot(svc, targetPackage)
            ?: return false to "تعذر قراءة الشاشة الحالية — تأكد أن التطبيق مفتوح في الواجهة."
        val screenW = ScreenMetricsCompat.realWidth(svc)
        val screenH = ScreenMetricsCompat.realHeight(svc)
        val nodes = mutableListOf<MappedNode>()
        var pkgName = targetPackage
        try {
            val rootPkg = root.packageName?.toString()?.trim().orEmpty()
            if (rootPkg.isNotEmpty() && rootPkg != svc.packageName) {
                pkgName = rootPkg
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.addLast(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 420 && nodes.size < 140) {
                val n = queue.removeFirst()
                visited++
                if (n.isVisibleToUser && !n.isPassword) {
                    val fullId = n.viewIdResourceName?.trim().orEmpty()
                    val shortId = fullId.substringAfterLast('/')
                    val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
                    val text = scrubSensitiveText(n.text?.toString().orEmpty())
                    val desc = scrubSensitiveText(n.contentDescription?.toString().orEmpty())
                    val interesting = n.isClickable || n.isScrollable || n.isEditable ||
                        shortId.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty()
                    if (interesting) {
                        val r = Rect()
                        n.getBoundsInScreen(r)
                        val onScreen = r.width() > 0 && r.height() > 0 &&
                            r.right > 0 && r.left < screenW && r.bottom > 0 && r.top < screenH
                        if (onScreen) {
                            val scrollActs = mutableListOf<String>()
                            if (n.isScrollable) {
                                val ids = n.actionList?.map { it.id }?.toSet().orEmpty()
                                if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id in ids) scrollActs.add("DOWN")
                                if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id in ids) scrollActs.add("UP")
                                if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id in ids) scrollActs.add("LEFT")
                                if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id in ids) scrollActs.add("RIGHT")
                                if (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in ids) scrollActs.add("FWD")
                                if (AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in ids) scrollActs.add("BWD")
                            }
                            val bPct = listOf(
                                (r.left * 100 / screenW).coerceIn(0, 100),
                                (r.top * 100 / screenH).coerceIn(0, 100),
                                (r.right * 100 / screenW).coerceIn(0, 100),
                                (r.bottom * 100 / screenH).coerceIn(0, 100)
                            )
                            nodes.add(
                                MappedNode(
                                    viewId = shortId,
                                    className = cls,
                                    text = text,
                                    desc = desc,
                                    clickable = n.isClickable,
                                    scrollable = n.isScrollable,
                                    editable = n.isEditable,
                                    scrollActions = scrollActs,
                                    boundsPct = bPct
                                )
                            )
                        }
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.addLast(it) }
                }
            }
        } catch (_: Throwable) {
            return false to "تعذر التقاط عناصر الشاشة."
        } finally {
            ActionEngine.recycleSafe(root)
        }

        val snap = ScreenSnapshot(
            screenIndex = capturedScreens.size + 1,
            packageName = pkgName.ifBlank { "unknown" },
            screenW = screenW,
            screenH = screenH,
            capturedAtMs = System.currentTimeMillis(),
            nodes = nodes
        )
        capturedScreens.add(snap)
        if (active) showMapperCapsule(svc, context.applicationContext)
        return true to "📸 تم التقاط الشاشة #${snap.screenIndex} (${nodes.size} عنصر)."
    }

    fun exportSession(context: Context): Pair<Boolean, String> {
        if (capturedScreens.isEmpty()) {
            return false to "لم تلتقط أي شاشة بعد. اضغط «📸 التقط» على شاشة واحدة على الأقل ثم صدّر."
        }
        val pkg = targetPackage.ifBlank { capturedScreens.first().packageName }
        val label = targetAppLabel.ifBlank { pkg }
        val json = buildExportJson(pkg, label, capturedScreens.toList())
        val safePkg = AppSkillStore.safePackageFilename(pkg)
        val outDir = File(context.filesDir, "app_maps").apply { mkdirs() }
        val outFile = File(outDir, "${safePkg}_map.json")
        return try {
            outFile.writeText(json, Charsets.UTF_8)
            mainHandler.post {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("jarvis_app_map", json))
                } catch (_: Throwable) {
                }
            }
            true to "📤 تم تصدير خريطة «$label» (${capturedScreens.size} شاشات) ونسخ JSON للحافظة ✅ الصقه لي مباشرة لتثبيت المعرّفات."
        } catch (t: Throwable) {
            false to "تعذر حفظ خريطة التطبيق: ${t.message}"
        }
    }

    fun stopSession(context: Context, announce: Boolean = true): String {
        active = false
        hideCapsule()
        if (announce) {
            VoiceOutputManager.speakAlways(context, "تم إغلاق جلسة مسح التطبيقات.")
        }
        return "تم إيقاف جلسة مسح التطبيقات ✅"
    }

    private fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    private fun btnView(ctx: Context, text: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            this.text = text
            textSize = 11.5f
            setTextColor(Color.parseColor(fgHex))
            setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 10f), dp(ctx, 6f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(ctx, 14f).toFloat()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showMapperCapsule(svc: AccessibilityService, appCtx: Context) {
        mainHandler.post {
            hideCapsuleImmediate()
            try {
                val wm = svc.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
                val row = LinearLayout(svc).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(svc, 10f), dp(svc, 7f), dp(svc, 10f), dp(svc, 7f))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#E60F172A"))
                        cornerRadius = dp(svc, 22f).toFloat()
                        setStroke(dp(svc, 1f), Color.parseColor("#38BDF8"))
                    }
                }
                val countTv = TextView(svc).apply {
                    text = "🗺️ ${capturedScreens.size}  "
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#38BDF8"))
                }
                val btnCap = btnView(svc, "📸 التقط", "#1E293B", "#FFFFFF") {
                    ioWorker.execute {
                        val (_, msg) = captureCurrentScreen(appCtx, svc)
                        VoiceOutputManager.speakAlways(appCtx, msg)
                    }
                }
                val btnExp = btnView(svc, "📤 تصدير", "#15803D", "#FFFFFF") {
                    ioWorker.execute {
                        val (_, msg) = exportSession(appCtx)
                        VoiceOutputManager.speakAlways(appCtx, msg)
                    }
                }
                val btnClose = btnView(svc, "✕", "#334155", "#E2E8F0") {
                    stopSession(appCtx, announce = false)
                }
                row.addView(countTv)
                row.addView(btnCap)
                row.addView(TextView(svc).apply { text = " " })
                row.addView(btnExp)
                row.addView(TextView(svc).apply { text = " " })
                row.addView(btnClose)

                val lp = OverlayCoordinator.applyStandardParams(
                    WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        y = dp(svc, 72f)
                    },
                    clampAlphaForTouchPassthrough = false
                )
                OverlayCoordinator.registerTeardown(OverlayCoordinator.OverlayId.UI_MAPPER) {
                    hideCapsuleImmediate()
                }
                wm.addView(row, lp)
                capsuleView = row
                wmRef = wm
            } catch (_: Throwable) {
            }
        }
    }

    private fun hideCapsuleImmediate() {
        val v = capsuleView ?: return
        capsuleView = null
        val wm = wmRef
        wmRef = null
        try {
            wm?.removeViewImmediate(v)
        } catch (_: Throwable) {
        }
    }

    fun hideCapsule() {
        mainHandler.post { hideCapsuleImmediate() }
    }

    fun clearApp(context: Context, packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        if (targetPackage == pkg) capturedScreens.clear()
        return runCatching {
            val f = File(File(context.applicationContext.filesDir, "app_maps"), "${pkg}_map.json")
            if (f.exists()) f.delete() else false
        }.getOrDefault(false)
    }

    fun clearAll(context: Context): Int {
        capturedScreens.clear()
        var count = 0
        runCatching {
            val dir = File(context.applicationContext.filesDir, "app_maps")
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.delete()) count++
            }
        }
        return count
    }
}
