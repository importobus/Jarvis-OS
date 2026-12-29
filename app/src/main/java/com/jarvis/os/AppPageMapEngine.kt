package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import jarvis.core.TextNorm
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * Dynamic Page-by-Page App Mapping Engine (JARVIS OS v2.7.0).
 *
 * - Supports full or per-app zero-reset ("صفر جميع التطبيقات" / "صفر تطبيق علي بابا").
 * - Classifies every app screen page-by-page (HOME, SEARCH_RESULTS, MESSENGER_INBOX,
 *   CHAT_THREAD, PRODUCT_DETAIL, POPUP_AD, UNKNOWN) using Pure-JVM heuristics.
 * - Persists verified page maps in SQLite (`app_page_maps`, zero FTS5).
 * - Whenever a page is UNKNOWN, returns a clear Arabic prompt asking the user to label it
 *   via voice ("هذه صفحة الماسنجر") or 1-tap `AppPageCalibratorSheet`.
 */
object AppPageMapEngine {

    const val TABLE_NAME = "app_page_maps"

    enum class AppPageKind(val labelAr: String) {
        HOME("الرئيسية"),
        SEARCH_RESULTS("نتائج البحث"),
        MESSENGER_INBOX("الماسنجر / الرسائل"),
        CHAT_THREAD("محادثة مفتوحة"),
        PRODUCT_DETAIL("تفاصيل المنتج"),
        POPUP_AD("إعلان منبثق"),
        UNKNOWN("صفحة غير معروفة")
    }

    data class PageNodeSignal(
        val viewId: String = "",
        val className: String = "",
        val text: String = "",
        val desc: String = "",
        val clickable: Boolean = false,
        val editable: Boolean = false,
        val scrollable: Boolean = false,
        val boundsPct: List<Int> = emptyList()
    )

    data class PageClassification(
        val kind: AppPageKind,
        val signatureKey: String,
        val confidence: Int,
        val detectedSlots: Map<AppSelectorRegistry.SelectorSlot, List<Int>>,
        val unknownPromptAr: String?
    )

    data class PageMapRecord(
        val packageName: String,
        val signatureKey: String,
        val pageKind: AppPageKind,
        val slotsJson: String,
        val manualLabel: Boolean,
        val updatedAtMs: Long
    )

    sealed class ResetCommand {
        object ResetAll : ResetCommand()
        data class ResetSingle(val appQuery: String) : ResetCommand()
    }

    // -------------------------------------------------------------------------
    // Pure-JVM Classification, Slot Detection & Command Parsing
    // -------------------------------------------------------------------------

    fun buildSignatureKey(packageName: String, nodes: List<PageNodeSignal>): String {
        val pkg = packageName.trim().lowercase(Locale.ROOT).ifBlank { "unknown" }
        val tokens = nodes.asSequence()
            .mapNotNull { n ->
                val shortId = n.viewId.substringAfterLast('/').trim().lowercase(Locale.ROOT)
                val shortCls = n.className.substringAfterLast('.').trim().lowercase(Locale.ROOT)
                when {
                    shortId.isNotEmpty() -> "id:$shortId"
                    n.editable -> "edt:$shortCls"
                    n.scrollable -> "scr:$shortCls"
                    else -> null
                }
            }
            .distinct()
            .sorted()
            .take(12)
            .joinToString("|")
        val raw = "$pkg::$tokens"
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            digest.take(8).joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            raw.hashCode().toString(16)
        }
    }

    fun detectSlots(nodes: List<PageNodeSignal>): Map<AppSelectorRegistry.SelectorSlot, List<Int>> {
        val out = LinkedHashMap<AppSelectorRegistry.SelectorSlot, List<Int>>()
        for (n in nodes) {
            val combined = "${n.viewId} ${n.text} ${n.desc}".lowercase(Locale.ROOT)
            val bounds = if (n.boundsPct.size == 4) n.boundsPct else continue

            if (AppSelectorRegistry.SelectorSlot.SEARCH_INPUT !in out &&
                (n.editable || combined.contains("search_edit") || combined.contains("search_src_text") || combined.contains("et_search"))
            ) {
                out[AppSelectorRegistry.SelectorSlot.SEARCH_INPUT] = bounds
            }

            if (AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER !in out &&
                !n.editable &&
                (combined.contains("search_bar") || combined.contains("tv_search") || combined.contains("menuitem_search") ||
                    n.text.equals("search", true) || n.text.contains("بحث") || n.desc.contains("search", true) || n.desc.contains("بحث"))
            ) {
                out[AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER] = bounds
            }

            if (AppSelectorRegistry.SelectorSlot.CHAT_LIST !in out &&
                (combined.contains("messenger") || combined.contains("messages") || combined.contains("الماسنجر") ||
                    combined.contains("الرسائل") || combined.contains("الدردشات") || combined.contains("chat_tab") ||
                    combined.contains("inbox"))
            ) {
                out[AppSelectorRegistry.SelectorSlot.CHAT_LIST] = bounds
            }

            if (AppSelectorRegistry.SelectorSlot.SEND_BTN !in out &&
                (combined.contains("btn_send") || combined.contains("send_button") ||
                    n.text.equals("send", true) || n.desc.equals("send", true) ||
                    n.text.contains("إرسال") || n.text.contains("ارسال") || n.desc.contains("إرسال"))
            ) {
                out[AppSelectorRegistry.SelectorSlot.SEND_BTN] = bounds
            }

            if (AppSelectorRegistry.SelectorSlot.BACK_BTN !in out &&
                (combined.contains("navigate up") || combined.contains("btn_back") ||
                    n.desc.equals("back", true) || n.desc.contains("رجوع"))
            ) {
                out[AppSelectorRegistry.SelectorSlot.BACK_BTN] = bounds
            }
        }
        return out
    }

    fun classifyPage(packageName: String, nodes: List<PageNodeSignal>, appLabel: String = packageName): PageClassification {
        val sig = buildSignatureKey(packageName, nodes)
        val slots = detectSlots(nodes)
        if (nodes.isEmpty()) {
            return PageClassification(
                kind = AppPageKind.UNKNOWN,
                signatureKey = sig,
                confidence = 0,
                detectedSlots = slots,
                unknownPromptAr = buildUnknownPromptAr(appLabel)
            )
        }

        val joined = nodes.joinToString(" ") { "${it.viewId} ${it.text} ${it.desc}" }.lowercase(Locale.ROOT)
        val hasPopupClose = nodes.any { PopupDismisser.isCloseLabel("${it.text} ${it.desc}", it.viewId) }
        val hasPromoCue = joined.contains("promo") || joined.contains("coupon") || joined.contains("discount") ||
            joined.contains("splash") || joined.contains("dialog") || joined.contains("إعلان") || joined.contains("عرض خاص") ||
            joined.contains("skip") || joined.contains("تخطي")
        if (hasPopupClose && (hasPromoCue || nodes.size <= 6)) {
            return PageClassification(AppPageKind.POPUP_AD, sig, 88, slots, null)
        }

        val hasEditable = nodes.any { it.editable }
        val hasSend = AppSelectorRegistry.SelectorSlot.SEND_BTN in slots ||
            joined.contains("type a message") || joined.contains("اكتب رسالة") || joined.contains("message_input")
        if (hasEditable && hasSend) {
            return PageClassification(AppPageKind.CHAT_THREAD, sig, 90, slots, null)
        }

        val hasProductCue = joined.contains("add to cart") || joined.contains("start order") ||
            joined.contains("chat now") || joined.contains("send inquiry") || joined.contains("moq") ||
            joined.contains("أضف للسلة") || joined.contains("تواصل مع المورد") || joined.contains("تفاصيل المنتج")
        if (hasProductCue) {
            return PageClassification(AppPageKind.PRODUCT_DETAIL, sig, 88, slots, null)
        }

        val hasMessengerInboxCue = (joined.contains("messenger") || joined.contains("messages") ||
            joined.contains("الماسنجر") || joined.contains("الرسائل") || joined.contains("الدردشات") ||
            joined.contains("all messages") || joined.contains("unread")) &&
            (nodes.any { it.scrollable } || joined.contains("thread_list") || joined.contains("conversation"))
        if (hasMessengerInboxCue && !hasSend) {
            return PageClassification(AppPageKind.MESSENGER_INBOX, sig, 85, slots, null)
        }

        val hasSearchResultsCue = (joined.contains("filter") || joined.contains("sort") ||
            joined.contains("فلتر") || joined.contains("ترتيب") || joined.contains("results") ||
            joined.contains("نتائج") || joined.contains("suppliers") || joined.contains("products")) &&
            (AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER in slots || AppSelectorRegistry.SelectorSlot.SEARCH_INPUT in slots || nodes.any { it.scrollable })
        if (hasSearchResultsCue) {
            return PageClassification(AppPageKind.SEARCH_RESULTS, sig, 84, slots, null)
        }

        val hasHomeCue = (AppSelectorRegistry.SelectorSlot.SEARCH_TRIGGER in slots || AppSelectorRegistry.SelectorSlot.CHAT_LIST in slots) &&
            (joined.contains("home") || joined.contains("الرئيسية") || joined.contains("categories") ||
                joined.contains("الأقسام") || joined.contains("discover") || joined.contains("for you") ||
                joined.contains("my alibaba"))
        if (hasHomeCue) {
            return PageClassification(AppPageKind.HOME, sig, 82, slots, null)
        }

        return PageClassification(
            kind = AppPageKind.UNKNOWN,
            signatureKey = sig,
            confidence = 30,
            detectedSlots = slots,
            unknownPromptAr = buildUnknownPromptAr(appLabel)
        )
    }

    fun buildUnknownPromptAr(appLabel: String): String {
        val clean = appLabel.trim().ifBlank { "هذا التطبيق" }
        return "لم أتعرّف على هذه الصفحة داخل «$clean» بعد — حدّد نوعها (الرئيسية / نتائج البحث / الماسنجر / المحادثة / تفاصيل المنتج / إعلان منبثق) أو قل «هذه صفحة الماسنجر» وسأحفظها فوراً."
    }

    fun parseResetCommand(raw: String): ResetCommand? {
        val norm = TextNorm.key(raw)
        if (norm.isEmpty()) return null
        val resetAllPatterns = listOf(
            "صفر جميع التطبيقات",
            "صفر كل التطبيقات",
            "تصفير جميع التطبيقات",
            "تصفير كل التطبيقات",
            "تصفير التطبيقات",
            "صفر التطبيقات",
            "امسح خرائط التطبيقات",
            "reset all apps",
            "reset app maps"
        )
        if (resetAllPatterns.any { norm.contains(TextNorm.key(it)) }) {
            return ResetCommand.ResetAll
        }
        val prefixes = listOf(
            "صفر تطبيق ",
            "تصفير تطبيق ",
            "امسح خريطة تطبيق ",
            "امسح خريطه تطبيق ",
            "اعد ضبط تطبيق ",
            "reset app "
        )
        for (p in prefixes) {
            val pNorm = TextNorm.key(p)
            val idx = norm.indexOf(pNorm)
            if (idx >= 0) {
                val target = norm.substring(idx + pNorm.length).trim()
                if (target.isNotEmpty()) {
                    return ResetCommand.ResetSingle(target)
                }
            }
        }
        return null
    }

    fun parseManualPageLabelCommand(raw: String): AppPageKind? {
        val norm = TextNorm.key(raw)
        if (norm.isEmpty()) return null
        val triggers = listOf("هذه صفحة", "هذه صفحه", "هذي صفحة", "هذي صفحه", "سمي الصفحة", "حدد الصفحة", "label page")
        if (triggers.none { norm.contains(TextNorm.key(it)) }) return null
        fun hasAny(vararg keys: String) = keys.any { norm.contains(TextNorm.key(it)) }
        return when {
            hasAny("ماسنجر", "الرسائل", "رسائل", "messenger", "inbox") -> AppPageKind.MESSENGER_INBOX
            hasAny("محادثة", "دردشة", "chat") -> AppPageKind.CHAT_THREAD
            hasAny("نتائج", "بحث", "search") -> AppPageKind.SEARCH_RESULTS
            hasAny("منتج", "product") -> AppPageKind.PRODUCT_DETAIL
            hasAny("اعلان", "إعلان", "منبثق", "popup") -> AppPageKind.POPUP_AD
            hasAny("رئيسية", "الرئيسية", "home") -> AppPageKind.HOME
            else -> null
        }
    }

    fun isCalibratePageTrigger(raw: String): Boolean {
        val norm = TextNorm.key(raw)
        return norm.contains(TextNorm.key("حدد هذه الصفحة")) ||
            norm.contains(TextNorm.key("حدد هذه الصفحه")) ||
            norm.contains(TextNorm.key("تحديد الصفحة")) ||
            norm.contains(TextNorm.key("تحديد الصفحه")) ||
            norm.contains(TextNorm.key("وش هذه الصفحة")) ||
            norm.contains("calibrate page")
    }

    // -------------------------------------------------------------------------
    // SQLite Persistence (Zero FTS5) + Full Zero-Reset
    // -------------------------------------------------------------------------

    fun ensureTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_NAME (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                package_name TEXT NOT NULL,
                signature_key TEXT NOT NULL,
                page_kind TEXT NOT NULL,
                slots_json TEXT NOT NULL,
                manual_label INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL,
                UNIQUE(package_name, signature_key)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_page_maps_pkg ON $TABLE_NAME(package_name)")
    }

    fun upsertPageMap(
        context: Context,
        packageName: String,
        pageKind: AppPageKind,
        signatureKey: String,
        slots: Map<AppSelectorRegistry.SelectorSlot, List<Int>>,
        manualLabel: Boolean = false
    ) {
        try {
            val db = JarvisDb.getInstance(context).writableDatabase
            ensureTable(db)
            val slotsObj = JSONObject()
            for ((slot, bounds) in slots) {
                val arr = JSONArray()
                bounds.forEach { arr.put(it) }
                slotsObj.put(slot.name, arr)
            }
            val cv = ContentValues().apply {
                put("package_name", packageName)
                put("signature_key", signatureKey)
                put("page_kind", pageKind.name)
                put("slots_json", slotsObj.toString())
                put("manual_label", if (manualLabel) 1 else 0)
                put("updated_at_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict(TABLE_NAME, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {
        }
    }

    fun getPageMaps(context: Context, packageName: String): List<PageMapRecord> {
        val out = mutableListOf<PageMapRecord>()
        try {
            val db = JarvisDb.getInstance(context).readableDatabase
            ensureTable(db)
            db.rawQuery(
                "SELECT package_name, signature_key, page_kind, slots_json, manual_label, updated_at_ms FROM $TABLE_NAME WHERE package_name = ? ORDER BY updated_at_ms DESC",
                arrayOf(packageName)
            ).use { c ->
                while (c.moveToNext()) {
                    val kind = runCatching { AppPageKind.valueOf(c.getString(2)) }.getOrDefault(AppPageKind.UNKNOWN)
                    out.add(
                        PageMapRecord(
                            packageName = c.getString(0),
                            signatureKey = c.getString(1),
                            pageKind = kind,
                            slotsJson = c.getString(3),
                            manualLabel = c.getInt(4) == 1,
                            updatedAtMs = c.getLong(5)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun resetApp(context: Context, packageName: String, appLabel: String = packageName): String {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return "حدد اسم التطبيق المطلوب تصفيره."
        var deletedPages = 0
        try {
            val db = JarvisDb.getInstance(context).writableDatabase
            ensureTable(db)
            deletedPages = db.delete(TABLE_NAME, "package_name = ?", arrayOf(pkg))
        } catch (_: Throwable) {
        }
        AppSelectorRegistry.clearApp(context, pkg)
        AppUiMapper.clearApp(context, pkg)
        return "تم تصفير «$appLabel» من الصفر ✅ (حُذف $deletedPages صفحة محفوظة + السلكتورات + خريطة الواجهة). عند دخولك للتطبيق سيتم تحديث كل صفحة تلقائياً."
    }

    fun resetAllApps(context: Context): String {
        var deletedPages = 0
        try {
            val db = JarvisDb.getInstance(context).writableDatabase
            ensureTable(db)
            deletedPages = db.delete(TABLE_NAME, null, null)
        } catch (_: Throwable) {
        }
        val clearedSelectors = AppSelectorRegistry.clearAll(context)
        val clearedMaps = AppUiMapper.clearAll(context)
        return "تم تصفير جميع التطبيقات من الصفر ✅ (حُذف $deletedPages صفحة + $clearedSelectors ملف سلكتور + $clearedMaps خريطة). كل تطبيق تدخله الآن سيتحدث صفحة بصفحة."
    }

    fun scanCurrentScreenAndRecord(
        context: Context,
        svc: AccessibilityService?,
        manualOverride: AppPageKind? = null
    ): Pair<String, PageClassification?> {
        if (svc == null) return "" to null
        val root = try { svc.rootInActiveWindow } catch (_: Throwable) { null } ?: return "" to null
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == context.packageName) return pkg to null

        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)
        val signals = ArrayList<PageNodeSignal>(64)

        fun collect(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || signals.size >= 120) return
            val r = Rect()
            try { node.getBoundsInScreen(r) } catch (_: Throwable) {}
            val bPct = if (r.width() > 0 && r.height() > 0) {
                listOf(
                    ((r.left.toFloat() / screenW) * 100f).toInt().coerceIn(0, 100),
                    ((r.top.toFloat() / screenH) * 100f).toInt().coerceIn(0, 100),
                    ((r.right.toFloat() / screenW) * 100f).toInt().coerceIn(0, 100),
                    ((r.bottom.toFloat() / screenH) * 100f).toInt().coerceIn(0, 100)
                )
            } else emptyList()

            val vid = node.viewIdResourceName.orEmpty()
            val txt = AppUiMapper.scrubSensitiveText(node.text?.toString().orEmpty(), 48)
            val dsc = AppUiMapper.scrubSensitiveText(node.contentDescription?.toString().orEmpty(), 48)
            if (vid.isNotEmpty() || txt.isNotEmpty() || dsc.isNotEmpty() || node.isEditable || node.isScrollable) {
                signals.add(
                    PageNodeSignal(
                        viewId = vid,
                        className = node.className?.toString().orEmpty(),
                        text = txt,
                        desc = dsc,
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        boundsPct = bPct
                    )
                )
            }
            for (i in 0 until node.childCount) {
                val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                collect(ch, depth + 1)
                try { ch?.recycle() } catch (_: Throwable) {}
            }
        }

        collect(root, 0)
        val label = AppLauncherHelper.labelForPackage(context, pkg)
        val rawClass = classifyPage(pkg, signals, label)
        val finalKind = manualOverride ?: rawClass.kind
        val finalClass = rawClass.copy(
            kind = finalKind,
            unknownPromptAr = if (finalKind == AppPageKind.UNKNOWN) rawClass.unknownPromptAr else null
        )
        upsertPageMap(
            context = context,
            packageName = pkg,
            pageKind = finalKind,
            signatureKey = finalClass.signatureKey,
            slots = finalClass.detectedSlots,
            manualLabel = manualOverride != null
        )
        return pkg to finalClass
    }
}

/**
 * Obsidian Dark 1-tap Page Calibrator Dialog for labeling UNKNOWN screens on the fly.
 */
object AppPageCalibratorSheet {
    fun show(
        activity: Activity,
        packageName: String,
        onSaved: ((AppPageMapEngine.AppPageKind) -> Unit)? = null
    ) {
        val d = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val appLabel = if (packageName.isBlank()) "التطبيق الحالي" else AppLauncherHelper.labelForPackage(activity, packageName)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#111827"))
            setPadding(px(18), px(16), px(18), px(14))
        }
        root.addView(TextView(activity).apply {
            text = "📍 تحديد نوع الصفحة"
            textSize = 16f
            setTextColor(Color.parseColor("#F8FAFC"))
            setPadding(0, 0, 0, px(4))
        })
        root.addView(TextView(activity).apply {
            text = "اختر نوع الصفحة الحالية في «$appLabel» ليحفظها جارفيس ويتعرّف عليها تلقائياً:"
            textSize = 12.5f
            setTextColor(Color.parseColor("#8FA0B8"))
            setPadding(0, 0, 0, px(12))
        })

        var dlgRef: AlertDialog? = null
        val kinds = listOf(
            AppPageMapEngine.AppPageKind.HOME,
            AppPageMapEngine.AppPageKind.SEARCH_RESULTS,
            AppPageMapEngine.AppPageKind.MESSENGER_INBOX,
            AppPageMapEngine.AppPageKind.CHAT_THREAD,
            AppPageMapEngine.AppPageKind.PRODUCT_DETAIL,
            AppPageMapEngine.AppPageKind.POPUP_AD
        )
        for (kind in kinds) {
            root.addView(Button(activity).apply {
                text = kind.labelAr
                isAllCaps = false
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#F8FAFC"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#161E2E"))
                    cornerRadius = px(12).toFloat()
                    setStroke(px(1).coerceAtLeast(1), Color.parseColor("#263248"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    px(46)
                ).apply { bottomMargin = px(8) }
                setOnClickListener {
                    val targetPkg = packageName.ifBlank { "current.app" }
                    AppPageMapEngine.upsertPageMap(
                        context = activity,
                        packageName = targetPkg,
                        pageKind = kind,
                        signatureKey = "manual_${kind.name.lowercase(Locale.ROOT)}",
                        slots = emptyMap(),
                        manualLabel = true
                    )
                    Toast.makeText(activity, "تم حفظ الصفحة كـ «${kind.labelAr}» ✅", Toast.LENGTH_SHORT).show()
                    dlgRef?.dismiss()
                    onSaved?.invoke(kind)
                }
            })
        }

        dlgRef = AlertDialog.Builder(activity)
            .setView(root)
            .setNegativeButton("إغلاق", null)
            .create()
        dlgRef.show()
    }
}
