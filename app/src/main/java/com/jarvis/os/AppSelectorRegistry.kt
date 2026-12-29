package com.jarvis.os

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Generalized Real-Device Selector Registry modeled after WaSelectorConfig.
 *
 * Stores per-app semantic UI slots with ordered fallback chains:
 *   viewIds -> contentDescs -> texts -> boundsPct (normalized 0..100 coordinates)
 * plus `preferGestureTap` for Weex/Flutter/WebView apps (Alibaba, Temu, Shein, TikTok).
 *
 * Integrates directly with AppUiMapper (`jarvis_app_ui_map_v1`) via `proposeProfileFromUiMap`:
 * captured screens produce a `PENDING_APPROVAL` diff that is ONLY written to disk after
 * explicit user approval (`approveProposal`), never silently overwriting verified selectors.
 */
object AppSelectorRegistry {

    private const val DIR_NAME = "app_selectors"
    private const val PENDING_SUFFIX = ".pending.json"
    private const val SCHEMA_VERSION = "jarvis_app_selector_profile_v1"
    private const val MAX_JSON_BYTES = 128 * 1024
    private const val DEFAULT_TTL_MS = 45L * 86_400_000L

    enum class AppEngineType { NATIVE, WEBVIEW, WEEX_HYBRID, FLUTTER_CANVAS }

    enum class SelectorSlot {
        SEARCH_TRIGGER,
        SEARCH_INPUT,
        SEARCH_SUBMIT,
        FIRST_RESULT,
        TAB_HOME,
        TAB_UPDATES,
        MY_STATUS,
        NEXT_BTN,
        SEND_BTN,
        MENTION_BTN,
        CHAT_LIST,
        BACK_BTN
    }

    enum class ApprovalState { BUILTIN, PENDING_APPROVAL, APPROVED, REJECTED }

    data class SlotMatcher(
        val viewIds: List<String> = emptyList(),
        val contentDescs: List<String> = emptyList(),
        val texts: List<String> = emptyList(),
        /** Normalized [left, top, right, bottom] in 0..100 for canvas/Weex fallback. */
        val boundsPct: List<Int> = emptyList(),
        val preferGestureTap: Boolean = false,
        val updatedAtMs: Long = 0L
    ) {
        fun hasAnyLocator(): Boolean =
            viewIds.isNotEmpty() || contentDescs.isNotEmpty() || texts.isNotEmpty() || boundsPct.size == 4

        fun isExpired(nowMs: Long = System.currentTimeMillis(), ttlMs: Long = DEFAULT_TTL_MS): Boolean =
            updatedAtMs > 0L && (nowMs - updatedAtMs) > ttlMs
    }

    data class AppSelectorProfile(
        val packageName: String,
        val appLabel: String,
        val appEngineType: AppEngineType,
        val version: Int = 1,
        val approvedByUser: Boolean = false,
        val approvalState: ApprovalState = ApprovalState.BUILTIN,
        val slots: Map<SelectorSlot, SlotMatcher> = emptyMap(),
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    data class SlotDiff(
        val slot: SelectorSlot,
        val changeType: String, // "ADDED" | "MODIFIED" | "UNCHANGED"
        val previous: SlotMatcher?,
        val proposed: SlotMatcher,
        val confidence: Double,
        val reason: String
    )

    data class ProfileProposal(
        val packageName: String,
        val appLabel: String,
        val approvalState: ApprovalState = ApprovalState.PENDING_APPROVAL,
        val baseVersion: Int,
        val proposedProfile: AppSelectorProfile,
        val diffs: List<SlotDiff>,
        val blockedCount: Int,
        val sourceScreenCount: Int,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val profilesCache = ConcurrentHashMap<String, AppSelectorProfile>()
    private val pendingCache = ConcurrentHashMap<String, ProfileProposal>()
    @Volatile private var lastPendingPackage: String? = null

    val builtInProfiles: Map<String, AppSelectorProfile> by lazy { createStarterProfiles() }

    private fun createStarterProfiles(): Map<String, AppSelectorProfile> {
        val waSlots = mapOf(
            SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                viewIds = listOf("menuitem_search", "search_button"),
                contentDescs = listOf("Search", "بحث")
            ),
            SelectorSlot.SEARCH_INPUT to SlotMatcher(
                viewIds = listOf("search_src_text"),
                texts = listOf("Search", "بحث")
            ),
            SelectorSlot.CHAT_LIST to SlotMatcher(
                viewIds = listOf("list")
            ),
            SelectorSlot.FIRST_RESULT to SlotMatcher(
                viewIds = listOf("contactpicker_row_container", "conversations_row_contact_name")
            ),
            SelectorSlot.TAB_HOME to SlotMatcher(
                texts = listOf("Chats", "الدردشات")
            ),
            SelectorSlot.TAB_UPDATES to SlotMatcher(
                texts = listOf("Updates", "التحديثات", "Status", "الحالة")
            ),
            SelectorSlot.MY_STATUS to SlotMatcher(
                texts = listOf("My status", "حالتي", "الحالة", "My Status")
            ),
            SelectorSlot.NEXT_BTN to SlotMatcher(
                viewIds = listOf("next_btn", "fab"),
                texts = listOf("Next", "التالي")
            ),
            SelectorSlot.SEND_BTN to SlotMatcher(
                viewIds = listOf("send", "fab", "next_btn"),
                texts = listOf("Send", "إرسال", "ارسال")
            ),
            SelectorSlot.MENTION_BTN to SlotMatcher(
                viewIds = listOf("status_mentions"),
                contentDescs = listOf("@", "Mention", "منشن")
            ),
            SelectorSlot.BACK_BTN to SlotMatcher(
                contentDescs = listOf("Navigate up", "Back", "رجوع")
            )
        )

        val list = listOf(
            AppSelectorProfile("com.whatsapp", "WhatsApp", AppEngineType.NATIVE, 1, false, ApprovalState.BUILTIN, waSlots),
            AppSelectorProfile("com.whatsapp.w4b", "WhatsApp Business", AppEngineType.NATIVE, 1, false, ApprovalState.BUILTIN, waSlots),
            AppSelectorProfile(
                "com.alibaba.intl.android.apps.poseidon",
                "Alibaba",
                AppEngineType.WEEX_HYBRID,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        viewIds = listOf("home_search_bar", "search_bar", "tv_search_hint"),
                        texts = listOf("Search", "بحث", "What are you looking for"),
                        boundsPct = listOf(4, 6, 86, 12),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("search_edit_text", "search_src_text", "et_search"),
                        texts = listOf("Search", "بحث"),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_SUBMIT to SlotMatcher(
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(78, 5, 97, 12),
                        preferGestureTap = true
                    ),
                    SelectorSlot.FIRST_RESULT to SlotMatcher(
                        boundsPct = listOf(4, 22, 96, 44),
                        preferGestureTap = true
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        texts = listOf("Home", "الرئيسية"),
                        boundsPct = listOf(0, 90, 22, 99),
                        preferGestureTap = true
                    ),
                    SelectorSlot.CHAT_LIST to SlotMatcher(
                        viewIds = listOf("tab_messenger", "tab_message", "iv_messenger"),
                        contentDescs = listOf("Messenger", "Messages", "الماسنجر", "الرسائل"),
                        texts = listOf("Messenger", "Messages", "الماسنجر", "الرسائل", "الدردشات"),
                        boundsPct = listOf(40, 90, 60, 99),
                        preferGestureTap = true
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        contentDescs = listOf("Back", "رجوع"),
                        boundsPct = listOf(0, 4, 15, 12),
                        preferGestureTap = true
                    )
                )
            ),
            AppSelectorProfile(
                "com.facebook.orca",
                "Messenger",
                AppEngineType.NATIVE,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        viewIds = listOf("search_bar", "search_edit_text", "search_icon"),
                        contentDescs = listOf("Search", "بحث"),
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(4, 10, 96, 17),
                        preferGestureTap = false
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("search_edit_text", "search_src_text"),
                        texts = listOf("Search", "بحث")
                    ),
                    SelectorSlot.CHAT_LIST to SlotMatcher(
                        contentDescs = listOf("Chats", "الدردشات", "Messenger", "الماسنجر"),
                        texts = listOf("Chats", "الدردشات"),
                        boundsPct = listOf(0, 90, 28, 99)
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        contentDescs = listOf("Back", "Navigate up", "رجوع"),
                        boundsPct = listOf(0, 4, 15, 12)
                    )
                )
            ),
            AppSelectorProfile(
                "com.facebook.mlite",
                "Messenger Lite",
                AppEngineType.NATIVE,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        contentDescs = listOf("Search", "بحث"),
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(4, 9, 96, 16)
                    ),
                    SelectorSlot.CHAT_LIST to SlotMatcher(
                        texts = listOf("Chats", "الدردشات", "Messages", "الرسائل"),
                        boundsPct = listOf(0, 90, 33, 99)
                    )
                )
            ),
            AppSelectorProfile(
                "com.einnovation.temu",
                "Temu",
                AppEngineType.WEEX_HYBRID,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        texts = listOf("Search", "بحث", "Search Temu"),
                        boundsPct = listOf(5, 6, 85, 12),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(12, 5, 82, 12),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_SUBMIT to SlotMatcher(
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(80, 5, 97, 12),
                        preferGestureTap = true
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        texts = listOf("Home", "الرئيسية"),
                        boundsPct = listOf(0, 90, 20, 99),
                        preferGestureTap = true
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        contentDescs = listOf("Back", "رجوع"),
                        boundsPct = listOf(0, 4, 14, 12),
                        preferGestureTap = true
                    )
                )
            ),
            AppSelectorProfile(
                "com.zzkko",
                "Shein",
                AppEngineType.WEEX_HYBRID,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        viewIds = listOf("search_bar", "iv_search"),
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(10, 5, 82, 11),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("et_search", "search_src_text"),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_SUBMIT to SlotMatcher(
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(82, 5, 97, 11),
                        preferGestureTap = true
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        texts = listOf("Shop", "Home", "الرئيسية"),
                        boundsPct = listOf(0, 90, 20, 99),
                        preferGestureTap = true
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        contentDescs = listOf("Back", "رجوع"),
                        boundsPct = listOf(0, 4, 14, 11),
                        preferGestureTap = true
                    )
                )
            ),
            AppSelectorProfile(
                "com.zhiliaoapp.musically",
                "TikTok",
                AppEngineType.NATIVE,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        contentDescs = listOf("Search", "بحث"),
                        boundsPct = listOf(84, 4, 98, 11),
                        preferGestureTap = true
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("et_search_kw", "search_src_text")
                    ),
                    SelectorSlot.SEARCH_SUBMIT to SlotMatcher(
                        texts = listOf("Search", "بحث"),
                        boundsPct = listOf(80, 4, 97, 11)
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        texts = listOf("Home", "الرئيسية"),
                        boundsPct = listOf(0, 91, 20, 99)
                    ),
                    SelectorSlot.NEXT_BTN to SlotMatcher(
                        texts = listOf("Next", "التالي")
                    ),
                    SelectorSlot.SEND_BTN to SlotMatcher(
                        contentDescs = listOf("Send", "إرسال"),
                        texts = listOf("Send", "إرسال", "Post", "نشر")
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        contentDescs = listOf("Back", "رجوع"),
                        boundsPct = listOf(0, 4, 14, 11)
                    )
                )
            ),
            AppSelectorProfile(
                "com.instagram.android",
                "Instagram",
                AppEngineType.NATIVE,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        viewIds = listOf("search_tab"),
                        contentDescs = listOf("Search and explore", "Search", "بحث"),
                        boundsPct = listOf(20, 91, 40, 99)
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("action_bar_search_edit_text", "search_src_text")
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        viewIds = listOf("feed_tab"),
                        contentDescs = listOf("Home", "الرئيسية"),
                        boundsPct = listOf(0, 91, 20, 99)
                    ),
                    SelectorSlot.SEND_BTN to SlotMatcher(
                        viewIds = listOf("row_thread_composer_button_send", "send_button"),
                        texts = listOf("Send", "إرسال")
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        viewIds = listOf("action_bar_button_back"),
                        contentDescs = listOf("Back", "رجوع")
                    ),
                    SelectorSlot.CHAT_LIST to SlotMatcher(
                        viewIds = listOf("direct_tab", "action_bar_inbox_button", "tab_direct"),
                        contentDescs = listOf("Messages", "Direct", "Messenger", "الرسائل", "المحادثات", "الدردشات", "مراسلة"),
                        boundsPct = listOf(40, 91, 60, 99),
                        preferGestureTap = true
                    ),
                    SelectorSlot.MY_STATUS to SlotMatcher(
                        viewIds = listOf("avatar_image_view", "reel_viewer_root"),
                        texts = listOf("Your story", "قصتك"),
                        contentDescs = listOf("Your story", "قصتك", "Add to story"),
                        preferGestureTap = true
                    )
                )
            ),
            AppSelectorProfile(
                "com.android.chrome",
                "Chrome",
                AppEngineType.WEBVIEW,
                1,
                false,
                ApprovalState.BUILTIN,
                mapOf(
                    SelectorSlot.SEARCH_TRIGGER to SlotMatcher(
                        viewIds = listOf("search_box_text", "url_bar"),
                        texts = listOf("Search or type web address", "ابحث أو اكتب عنوان الويب")
                    ),
                    SelectorSlot.SEARCH_INPUT to SlotMatcher(
                        viewIds = listOf("url_bar", "search_box_text")
                    ),
                    SelectorSlot.FIRST_RESULT to SlotMatcher(
                        viewIds = listOf("line_1", "omnibox_suggestions_dropdown")
                    ),
                    SelectorSlot.TAB_HOME to SlotMatcher(
                        viewIds = listOf("home_button"),
                        contentDescs = listOf("Home", "الرئيسية")
                    ),
                    SelectorSlot.BACK_BTN to SlotMatcher(
                        viewIds = listOf("back_button"),
                        contentDescs = listOf("Back", "رجوع")
                    )
                )
            )
        )
        return list.associateBy { it.packageName }
    }

    // =========================================================================
    // Pure-Kotlin JSON Serialization / Parsing
    // =========================================================================

    internal fun profileToJson(profile: AppSelectorProfile): String {
        val slotsObj = JSONObject()
        for ((slot, m) in profile.slots) {
            val mo = JSONObject()
                .put("viewIds", JSONArray(m.viewIds))
                .put("contentDescs", JSONArray(m.contentDescs))
                .put("texts", JSONArray(m.texts))
                .put("boundsPct", JSONArray(m.boundsPct))
                .put("preferGestureTap", m.preferGestureTap)
                .put("updatedAtMs", m.updatedAtMs)
            slotsObj.put(slot.name, mo)
        }
        return JSONObject()
            .put("schema", SCHEMA_VERSION)
            .put("packageName", profile.packageName)
            .put("appLabel", profile.appLabel)
            .put("appEngineType", profile.appEngineType.name)
            .put("version", profile.version)
            .put("approvedByUser", profile.approvedByUser)
            .put("approvalState", profile.approvalState.name)
            .put("updatedAtMs", profile.updatedAtMs)
            .put("slots", slotsObj)
            .toString()
    }

    internal fun parseProfileJson(rawJson: String): AppSelectorProfile? {
        if (rawJson.isBlank() || rawJson.length > MAX_JSON_BYTES) return null
        return try {
            val obj = JSONObject(rawJson)
            if (obj.optString("schema", "") != SCHEMA_VERSION) return null
            val pkg = obj.optString("packageName", "").trim()
            if (pkg.isEmpty()) return null
            val label = obj.optString("appLabel", pkg).trim().ifEmpty { pkg }
            val engine = runCatching {
                AppEngineType.valueOf(obj.optString("appEngineType", AppEngineType.NATIVE.name))
            }.getOrDefault(AppEngineType.NATIVE)
            val version = obj.optInt("version", 1).coerceAtLeast(1)
            val approved = obj.optBoolean("approvedByUser", false)
            val state = runCatching {
                ApprovalState.valueOf(obj.optString("approvalState", ApprovalState.BUILTIN.name))
            }.getOrDefault(ApprovalState.BUILTIN)
            val updatedAt = obj.optLong("updatedAtMs", 0L)
            val slotsObj = obj.optJSONObject("slots") ?: JSONObject()
            val slots = linkedMapOf<SelectorSlot, SlotMatcher>()
            for (slot in SelectorSlot.values()) {
                val mo = slotsObj.optJSONObject(slot.name) ?: continue
                val m = SlotMatcher(
                    viewIds = readStringList(mo.optJSONArray("viewIds")),
                    contentDescs = readStringList(mo.optJSONArray("contentDescs")),
                    texts = readStringList(mo.optJSONArray("texts")),
                    boundsPct = readIntList(mo.optJSONArray("boundsPct")),
                    preferGestureTap = mo.optBoolean("preferGestureTap", false),
                    updatedAtMs = mo.optLong("updatedAtMs", 0L)
                )
                if (m.hasAnyLocator()) slots[slot] = m
            }
            AppSelectorProfile(pkg, label, engine, version, approved, state, slots, updatedAt)
        } catch (_: Throwable) {
            null
        }
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty() && !WaSelectorConfig.isBlockedSafetyText(s)) out.add(s)
        }
        return out.distinct().take(6)
    }

    private fun readIntList(arr: JSONArray?): List<Int> {
        if (arr == null || arr.length() != 4) return emptyList()
        val out = ArrayList<Int>(4)
        for (i in 0 until 4) {
            out.add(arr.optInt(i, -1).coerceIn(0, 100))
        }
        return if (out[2] > out[0] && out[3] > out[1]) out else emptyList()
    }

    // =========================================================================
    // Automatic Ingestion & Diff-Approval from AppUiMapper JSON
    // =========================================================================

    private data class RawNode(
        val id: String,
        val cls: String,
        val text: String,
        val desc: String,
        val clk: Boolean,
        val scr: Boolean,
        val edt: Boolean,
        val bPct: List<Int>
    )

    /**
     * Parses an AppUiMapper export (`schema == "jarvis_app_ui_map_v1"`), filters blocked safety terms,
     * classifies semantic slots, and produces a `PENDING_APPROVAL` diff against `existing`.
     */
    internal fun proposeProfileFromUiMap(
        rawJson: String,
        existing: AppSelectorProfile? = null
    ): ProfileProposal? {
        if (rawJson.isBlank() || rawJson.length > MAX_JSON_BYTES) return null
        val root = try { JSONObject(rawJson) } catch (_: Throwable) { return null }
        if (root.optString("schema", "") != "jarvis_app_ui_map_v1") return null
        val pkg = root.optString("packageName", "").trim()
        if (pkg.isEmpty()) return null
        val label = root.optString("appLabel", existing?.appLabel ?: pkg).trim().ifEmpty { pkg }
        val screensArr = root.optJSONArray("screens") ?: return null
        if (screensArr.length() == 0) return null

        val allNodes = ArrayList<RawNode>()
        var blockedCount = 0
        var webViewCount = 0
        var clickableTotal = 0
        var opaqueClickable = 0

        for (sIdx in 0 until screensArr.length()) {
            val sObj = screensArr.optJSONObject(sIdx) ?: continue
            val nodesArr = sObj.optJSONArray("nodes") ?: continue
            for (nIdx in 0 until nodesArr.length()) {
                val nObj = nodesArr.optJSONObject(nIdx) ?: continue
                val id = nObj.optString("id", "").trim()
                val cls = nObj.optString("cls", "").trim()
                val t = nObj.optString("t", "").trim()
                val d = nObj.optString("d", "").trim()
                val clk = nObj.optBoolean("clk", false)
                val scr = nObj.optBoolean("scr", false)
                val edt = nObj.optBoolean("edt", false)
                val bPct = readIntList(nObj.optJSONArray("bPct"))
                if (cls.equals("WebView", ignoreCase = true)) webViewCount++
                if (clk) {
                    clickableTotal++
                    if (id.isEmpty() && t.isEmpty() && d.isEmpty()) opaqueClickable++
                }
                if (WaSelectorConfig.isBlockedSafetyText("$id $t $d")) {
                    blockedCount++
                    continue
                }
                allNodes.add(RawNode(id, cls, t, d, clk, scr, edt, bPct))
            }
        }

        val inferredEngine = existing?.appEngineType ?: when {
            allNodes.isNotEmpty() && (webViewCount.toDouble() / allNodes.size) >= 0.30 -> AppEngineType.WEBVIEW
            pkg in setOf("com.alibaba.intl.android.apps.poseidon", "com.einnovation.temu", "com.zzkko") -> AppEngineType.WEEX_HYBRID
            clickableTotal > 0 && (opaqueClickable.toDouble() / clickableTotal) >= 0.40 -> AppEngineType.FLUTTER_CANVAS
            else -> AppEngineType.NATIVE
        }
        val forceGesture = inferredEngine == AppEngineType.WEEX_HYBRID || inferredEngine == AppEngineType.FLUTTER_CANVAS

        val bestPerSlot = linkedMapOf<SelectorSlot, Pair<Double, RawNode>>()
        fun consider(slot: SelectorSlot, score: Double, node: RawNode) {
            if (score <= 0.0) return
            val prev = bestPerSlot[slot]
            if (prev == null || score > prev.first) {
                bestPerSlot[slot] = score to node
            }
        }

        var listBounds: List<Int>? = null
        for (n in allNodes) {
            val idLow = n.id.lowercase(Locale.US)
            val tLow = n.text.lowercase(Locale.US)
            val dLow = n.desc.lowercase(Locale.US)
            val allText = "$idLow $tLow $dLow"
            val hasBounds = n.bPct.size == 4
            val l = if (hasBounds) n.bPct[0] else 0
            val t = if (hasBounds) n.bPct[1] else 0
            val r = if (hasBounds) n.bPct[2] else 100
            val b = if (hasBounds) n.bPct[3] else 100
            val wPct = r - l
            val hPct = b - t

            if (n.scr && (n.cls.contains("RecyclerView") || n.cls.contains("ListView") || n.cls.contains("ScrollView")) && wPct >= 75 && hPct >= 40) {
                consider(SelectorSlot.CHAT_LIST, 0.90 + (hPct / 1000.0), n)
                if (listBounds == null && hasBounds) listBounds = n.bPct
            }
            if (n.edt) {
                val searchHint = allText.contains("search") || allText.contains("بحث") || allText.contains("query") || idLow.contains("url_bar")
                if (searchHint || (t <= 24 && wPct >= 45)) {
                    consider(SelectorSlot.SEARCH_INPUT, if (searchHint) 0.95 else 0.78, n)
                }
            }
            if (n.clk && !n.edt) {
                val isSearchLabel = allText.contains("search") || allText.contains("بحث") || allText.contains("find") || idLow.contains("menuitem_search")
                if (isSearchLabel && t <= 22) {
                    if (l >= 72) {
                        consider(SelectorSlot.SEARCH_SUBMIT, 0.85, n)
                    } else {
                        consider(SelectorSlot.SEARCH_TRIGGER, 0.88, n)
                    }
                } else if (forceGesture && t in 2..20 && wPct >= 45 && hPct in 3..12 && n.id.isEmpty() && n.text.isEmpty() && n.desc.isEmpty()) {
                    consider(SelectorSlot.SEARCH_TRIGGER, 0.62, n)
                }
                if (b >= 84 && t >= 75) {
                    if (tLow == "home" || dLow == "home" || tLow == "الرئيسية" || tLow == "chats" || tLow == "الدردشات") {
                        consider(SelectorSlot.TAB_HOME, 0.90, n)
                    }
                    if (tLow == "updates" || tLow == "التحديثات" || tLow == "status" || tLow == "الحالة") {
                        consider(SelectorSlot.TAB_UPDATES, 0.90, n)
                    }
                }
                if ((tLow.startsWith("my status") || tLow.startsWith("حالتي") || dLow.startsWith("my status") || dLow.startsWith("حالتي")) &&
                    !allText.contains("privacy") && !allText.contains("updates")
                ) {
                    consider(SelectorSlot.MY_STATUS, 0.92, n)
                }
                if ((b >= 70 || r >= 70) && (idLow.contains("next") || tLow == "next" || tLow == "التالي" || idLow.contains("done") || tLow == "تم")) {
                    consider(SelectorSlot.NEXT_BTN, 0.86, n)
                }
                if (r >= 70 && b >= 65 && (idLow == "send" || idLow.contains("send_btn") || tLow == "send" || tLow == "إرسال" || tLow == "ارسال")) {
                    consider(SelectorSlot.SEND_BTN, 0.90, n)
                }
                if (idLow.contains("status_mentions") || dLow.contains("mention") || dLow.contains("منشن") || tLow == "@") {
                    consider(SelectorSlot.MENTION_BTN, 0.88, n)
                }
                if (t <= 16 && (l <= 25 || r >= 75) && (idLow.contains("back") || dLow.contains("back") || dLow.contains("navigate up") || dLow.contains("رجوع"))) {
                    consider(SelectorSlot.BACK_BTN, 0.88, n)
                }
            }
        }

        // Second pass for FIRST_RESULT inside list area
        for (n in allNodes) {
            if (!n.clk || n.edt || n.bPct.size != 4) continue
            val l = n.bPct[0]
            val t = n.bPct[1]
            val r = n.bPct[2]
            val wPct = r - l
            val insideList = listBounds == null || (t >= listBounds[1] && t <= listBounds[3])
            if (insideList && t in 14..45 && wPct >= 50) {
                consider(SelectorSlot.FIRST_RESULT, 0.72, n)
                break
            }
        }

        val now = System.currentTimeMillis()
        val mergedSlots = LinkedHashMap<SelectorSlot, SlotMatcher>(existing?.slots.orEmpty())
        val diffs = ArrayList<SlotDiff>()

        for ((slot, pair) in bestPerSlot) {
            val (conf, node) = pair
            val prev = existing?.slots?.get(slot)
            val newIds = (listOf(node.id).filter { it.isNotEmpty() } + prev?.viewIds.orEmpty()).distinct().take(5)
            val newDescs = (listOf(node.desc).filter { it.isNotEmpty() } + prev?.contentDescs.orEmpty()).distinct().take(5)
            val newTexts = (listOf(node.text).filter { it.isNotEmpty() } + prev?.texts.orEmpty()).distinct().take(5)
            val newBounds = if (node.bPct.size == 4) node.bPct else prev?.boundsPct.orEmpty()
            val opaque = node.id.isEmpty() && node.text.isEmpty() && node.desc.isEmpty()
            val proposed = SlotMatcher(
                viewIds = newIds,
                contentDescs = newDescs,
                texts = newTexts,
                boundsPct = newBounds,
                preferGestureTap = forceGesture || opaque || (prev?.preferGestureTap == true),
                updatedAtMs = now
            )
            if (!proposed.hasAnyLocator()) continue
            mergedSlots[slot] = proposed
            val changeType = when {
                prev == null -> "ADDED"
                prev.viewIds != proposed.viewIds || prev.contentDescs != proposed.contentDescs ||
                    prev.texts != proposed.texts || prev.boundsPct != proposed.boundsPct -> "MODIFIED"
                else -> "UNCHANGED"
            }
            diffs.add(
                SlotDiff(
                    slot = slot,
                    changeType = changeType,
                    previous = prev,
                    proposed = proposed,
                    confidence = conf,
                    reason = "Captured ${node.cls} id='${node.id}' t='${node.text.take(20)}'"
                )
            )
        }

        val baseVer = existing?.version ?: 0
        val proposedProfile = AppSelectorProfile(
            packageName = pkg,
            appLabel = label,
            appEngineType = inferredEngine,
            version = baseVer + 1,
            approvedByUser = false,
            approvalState = ApprovalState.PENDING_APPROVAL,
            slots = mergedSlots,
            updatedAtMs = now
        )
        return ProfileProposal(
            packageName = pkg,
            appLabel = label,
            approvalState = ApprovalState.PENDING_APPROVAL,
            baseVersion = baseVer,
            proposedProfile = proposedProfile,
            diffs = diffs,
            blockedCount = blockedCount,
            sourceScreenCount = screensArr.length(),
            createdAtMs = now
        )
    }

    // =========================================================================
    // Disk Persistence & Explicit Approval Gate
    // =========================================================================

    private fun selectorsDir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    private fun profileFile(context: Context, packageName: String): File =
        File(selectorsDir(context), "${AppSkillStore.safePackageFilename(packageName)}.json")

    private fun pendingFile(context: Context, packageName: String): File =
        File(selectorsDir(context), "${AppSkillStore.safePackageFilename(packageName)}$PENDING_SUFFIX")

    @Synchronized
    private fun atomicWrite(target: File, content: String): Boolean {
        return RegistryAtomicWrite.write(target, content)
    }

    fun getProfile(context: Context, packageName: String): AppSelectorProfile {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) {
            return AppSelectorProfile("", "", AppEngineType.NATIVE)
        }
        profilesCache[pkg]?.let { return it }
        val disk = profileFile(context, pkg)
        if (disk.exists()) {
            parseProfileJson(runCatching { disk.readText(Charsets.UTF_8) }.getOrDefault(""))?.let { parsed ->
                profilesCache[pkg] = parsed
                return parsed
            }
        }
        builtInProfiles[pkg]?.let { return it }
        return AppSelectorProfile(pkg, pkg, AppEngineType.NATIVE)
    }

    fun getSlot(context: Context, packageName: String, slot: SelectorSlot): SlotMatcher? =
        getProfile(context, packageName).slots[slot]

    fun hasPendingProposal(packageName: String? = null): Boolean {
        val pkg = packageName ?: lastPendingPackage ?: return false
        return pendingCache.containsKey(pkg)
    }

    fun getPendingProposal(packageName: String? = null): ProfileProposal? {
        val pkg = packageName ?: lastPendingPackage ?: return null
        return pendingCache[pkg]
    }

    @Synchronized
    fun stageProposal(context: Context, proposal: ProfileProposal): Boolean {
        pendingCache[proposal.packageName] = proposal
        lastPendingPackage = proposal.packageName
        return atomicWrite(pendingFile(context, proposal.packageName), profileToJson(proposal.proposedProfile))
    }

    @Synchronized
    fun approveProposal(context: Context, packageName: String? = null): AppSelectorProfile? {
        val pkg = packageName ?: lastPendingPackage ?: return null
        val pending = pendingCache.remove(pkg)
        val candidate = pending?.proposedProfile ?: run {
            val pf = pendingFile(context, pkg)
            if (!pf.exists()) return null
            parseProfileJson(runCatching { pf.readText(Charsets.UTF_8) }.getOrDefault("")) ?: return null
        }
        val approved = candidate.copy(
            approvedByUser = true,
            approvalState = ApprovalState.APPROVED,
            updatedAtMs = System.currentTimeMillis()
        )
        if (!atomicWrite(profileFile(context, pkg), profileToJson(approved))) return null
        runCatching { pendingFile(context, pkg).delete() }
        profilesCache[pkg] = approved
        if (lastPendingPackage == pkg) lastPendingPackage = pendingCache.keys.firstOrNull()
        runCatching {
            JarvisDb.getInstance(context).logAudit(
                "USER", "PROMOTE_SELECTOR_PROFILE", pkg, "LOCAL", "EXECUTE",
                "v=${approved.version},slots=${approved.slots.size}"
            )
        }
        return approved
    }

    @Synchronized
    fun rejectProposal(context: Context, packageName: String? = null): Boolean {
        val pkg = packageName ?: lastPendingPackage ?: return false
        pendingCache.remove(pkg)
        if (lastPendingPackage == pkg) lastPendingPackage = pendingCache.keys.firstOrNull()
        return runCatching { pendingFile(context, pkg).delete() }.getOrDefault(false)
    }

    @Synchronized
    fun saveApprovedSlot(
        context: Context,
        packageName: String,
        appLabel: String,
        slot: SelectorSlot,
        matcher: SlotMatcher
    ): AppSelectorProfile? {
        if (!matcher.hasAnyLocator()) return null
        val current = getProfile(context, packageName)
        val merged = LinkedHashMap<SelectorSlot, SlotMatcher>(current.slots)
        merged[slot] = matcher.copy(updatedAtMs = System.currentTimeMillis())
        val updated = current.copy(
            packageName = packageName,
            appLabel = appLabel.ifBlank { current.appLabel },
            version = current.version + 1,
            approvedByUser = true,
            approvalState = ApprovalState.APPROVED,
            slots = merged,
            updatedAtMs = System.currentTimeMillis()
        )
        if (!atomicWrite(profileFile(context, packageName), profileToJson(updated))) return null
        profilesCache[packageName] = updated
        return updated
    }

    @Synchronized
    fun clearApp(context: Context, packageName: String): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        profilesCache.remove(pkg)
        pendingCache.remove(pkg)
        if (lastPendingPackage == pkg) lastPendingPackage = null
        val deletedProfile = runCatching { profileFile(context, pkg).delete() }.getOrDefault(false)
        val deletedPending = runCatching { pendingFile(context, pkg).delete() }.getOrDefault(false)
        return deletedProfile || deletedPending
    }

    @Synchronized
    fun clearAll(context: Context): Int {
        profilesCache.clear()
        pendingCache.clear()
        lastPendingPackage = null
        var count = 0
        runCatching {
            val dir = File(context.applicationContext.filesDir, DIR_NAME)
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.delete()) count++
            }
        }
        return count
    }
}
