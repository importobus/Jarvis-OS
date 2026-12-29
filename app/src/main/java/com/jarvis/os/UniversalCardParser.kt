package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicLong

enum class SpatialRegion {
    TOP_LEFT,
    TOP_CENTER,
    TOP_RIGHT,
    MIDDLE_LEFT,
    CENTER,
    MIDDLE_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_CENTER,
    BOTTOM_RIGHT
}

enum class SemanticRole {
    SEARCH_BAR,
    NAV_TAB,
    BACK_OR_CLOSE,
    FAB_OR_PRIMARY,
    CARD_ROOT,
    VIDEO_CARD_LONG,
    VIDEO_CARD_SHORT,
    PRODUCT_CARD,
    CHAT_ROW,
    STORY_ITEM,
    REEL_ITEM,
    THUMBNAIL_MEDIA,
    AVATAR_PREVIEW,
    TITLE,
    PRICE,
    MOQ,
    SUPPLIER_BADGE,
    CHANNEL_NAME,
    VIEW_COUNT,
    DURATION,
    TIMESTAMP,
    MESSAGE_PREVIEW,
    ACTION_ICON,
    INPUT_FIELD,
    BUTTON_GENERIC,
    TEXT_STATIC
}

data class IndexedElement(
    val index: Int,
    val role: SemanticRole,
    val cardGroupId: Int?,
    val cardType: String?,
    val region: SpatialRegion,
    val label: String,
    val viewIdShort: String,
    val bounds: Rect,
    val clickableBounds: Rect,
    val isClickable: Boolean,
    val isScrollable: Boolean,
    val isEditable: Boolean,
    val isOffscreen: Boolean
)

data class CardGroup(
    val groupId: Int,
    val cardType: String,
    val bounds: Rect,
    val memberIndices: List<Int>,
    val summary: String
)

data class IndexedSpatialScreenMap(
    val snapshotId: Long,
    val packageName: String,
    val screenW: Int,
    val screenH: Int,
    val isRtl: Boolean,
    val capturedAtMs: Long,
    val cards: List<CardGroup>,
    val elements: List<IndexedElement>
) {
    fun toPromptText(maxChars: Int = 2600): String {
        val sb = StringBuilder(minOf(maxChars, 1024))
        sb.append("MAP #").append(snapshotId)
            .append(" pkg=").append(packageName)
            .append(" ").append(screenW).append("x").append(screenH)
            .append(if (isRtl) " RTL\n" else " LTR\n")

        if (cards.isNotEmpty()) {
            sb.append("CARDS:\n")
            for (c in cards) {
                val line = buildString {
                    append("[G").append(c.groupId).append(":").append(c.cardType).append("]")
                    if (c.summary.isNotBlank()) {
                        append(" \"").append(c.summary.take(72)).append('"')
                    }
                    if (c.memberIndices.isNotEmpty()) {
                        append(" (#").append(c.memberIndices.joinToString(",#")).append(')')
                    }
                    append('\n')
                }
                if (sb.length + line.length > maxChars) break
                sb.append(line)
            }
        }

        if (sb.length < maxChars - 16 && elements.isNotEmpty()) {
            sb.append("ELEMENTS:\n")
            for (e in elements) {
                val line = buildString {
                    append("[#").append(e.index).append("] ")
                    append(e.role.name).append(' ')
                    append(e.region.name)
                    if (e.cardGroupId != null) append(" G").append(e.cardGroupId)
                    if (e.label.isNotBlank()) {
                        append(" \"").append(e.label.take(48)).append('"')
                    }
                    if (e.isEditable) append(" [EDT]")
                    else if (e.isClickable) append(" [CLK]")
                    if (e.isOffscreen) append(" [OFF]")
                    append('\n')
                }
                if (sb.length + line.length > maxChars) break
                sb.append(line)
            }
        }

        return if (sb.length > maxChars) sb.substring(0, maxChars) else sb.toString().trimEnd()
    }
}

/**
 * Fast single-pass Accessibility tree parser that groups repeating UI cards
 * (YouTube long/Shorts, Alibaba products, WhatsApp chat rows, Instagram stories)
 * into a compact IndexedSpatialScreenMap.
 */
object UniversalCardParser {

    private const val MAX_VISITED_NODES = 500
    private const val MAX_ELEMENTS = 180
    private const val CACHE_TTL_MS = 10_000L

    private val snapshotSeq = AtomicLong(0L)

    @Volatile private var cachedMap: IndexedSpatialScreenMap? = null
    @Volatile private var cachedAtMs: Long = 0L

    private val durationRegex = Regex("^\\d{1,2}:\\d{2}(?::\\d{2})?$")
    private val priceRegex = Regex(
        "(?:\\$|USD|SAR|ر\\.س|¥|CNY|RMB|€|EUR|دولار|ريال)\\s*\\d|\\d+(?:[.,]\\d+)?\\s*(?:\\$|USD|SAR|ر\\.س|¥|CNY|RMB|€|EUR|دولار|ريال)",
        RegexOption.IGNORE_CASE
    )
    private val moqRegex = Regex(
        "(?:\\bmoq\\b|\\bpcs\\b|\\bpieces?\\b|min\\.?\\s*order|قطعة|قطع|الحد الأدنى|حد أدنى)",
        RegexOption.IGNORE_CASE
    )
    private val viewCountRegex = Regex(
        "(?:\\bviews?\\b|مشاهدة|مشاهدات|ألف|مليون|\\b\\d+(?:\\.\\d+)?[kKmMbB]\\b)",
        RegexOption.IGNORE_CASE
    )
    private val supplierBadgeRegex = Regex(
        "(?:verified|trade\\s*assurance|gold\\s*supplier|موثوق|ضمان التجارة)",
        RegexOption.IGNORE_CASE
    )
    private val timestampRegex = Regex(
        "^(?:\\d{1,2}:\\d{2}\\s*(?:AM|PM|ص|م|صباحا|مساء)?|yesterday|today|أمس|اليوم|\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?)$",
        RegexOption.IGNORE_CASE
    )
    private val relativeAgoRegex = Regex("(?:\\bago\\b|منذ)", RegexOption.IGNORE_CASE)

    /**
     * Pure-JVM 3x3 spatial region classifier (zero Android dependencies).
     */
    fun classifyRegion(cx: Float, cy: Float, screenW: Int, screenH: Int): SpatialRegion {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val nx = (cx / w).coerceIn(0f, 1f)
        val ny = (cy / h).coerceIn(0f, 1f)
        val col = when {
            nx < 1f / 3f -> 0
            nx < 2f / 3f -> 1
            else -> 2
        }
        val row = when {
            ny < 1f / 3f -> 0
            ny < 2f / 3f -> 1
            else -> 2
        }
        return when (row * 3 + col) {
            0 -> SpatialRegion.TOP_LEFT
            1 -> SpatialRegion.TOP_CENTER
            2 -> SpatialRegion.TOP_RIGHT
            3 -> SpatialRegion.MIDDLE_LEFT
            4 -> SpatialRegion.CENTER
            5 -> SpatialRegion.MIDDLE_RIGHT
            6 -> SpatialRegion.BOTTOM_LEFT
            7 -> SpatialRegion.BOTTOM_CENTER
            else -> SpatialRegion.BOTTOM_RIGHT
        }
    }

    /**
     * Pure-JVM semantic role inference for text/id pairs (zero Android dependencies).
     */
    fun inferTextRole(text: String, viewIdShort: String, isEditable: Boolean): SemanticRole {
        val t = text.trim()
        val id = viewIdShort.trim().lowercase()

        if (id.contains("contact_photo") || id.contains("avatar") || id.contains("profile_photo")) {
            return SemanticRole.AVATAR_PREVIEW
        }
        if (isEditable) {
            return if (id.contains("search") || id.contains("query")) {
                SemanticRole.SEARCH_BAR
            } else {
                SemanticRole.INPUT_FIELD
            }
        }
        if (id.contains("search") || id.contains("query_box")) {
            return SemanticRole.SEARCH_BAR
        }
        if (t.isNotEmpty() && durationRegex.matches(t)) {
            return SemanticRole.DURATION
        }
        if (t.isNotEmpty() && supplierBadgeRegex.containsMatchIn(t)) {
            return SemanticRole.SUPPLIER_BADGE
        }
        if (t.isNotEmpty() && priceRegex.containsMatchIn(t)) {
            return SemanticRole.PRICE
        }
        if (t.isNotEmpty() && moqRegex.containsMatchIn(t)) {
            return SemanticRole.MOQ
        }
        if (id.contains("view_count") || (t.isNotEmpty() && viewCountRegex.containsMatchIn(t))) {
            return SemanticRole.VIEW_COUNT
        }
        if (id.contains("timestamp") || id.contains("date") ||
            (t.isNotEmpty() && (timestampRegex.matches(t) || relativeAgoRegex.containsMatchIn(t)))
        ) {
            return SemanticRole.TIMESTAMP
        }
        if (id.contains("back") || id.contains("close") || id.contains("dismiss") || id.contains("navigate_up")) {
            return SemanticRole.BACK_OR_CLOSE
        }
        if (id.contains("fab") || id.contains("floating_action")) {
            return SemanticRole.FAB_OR_PRIMARY
        }
        if (id.contains("tab") || id.contains("bottom_nav") || id.contains("nav_")) {
            return SemanticRole.NAV_TAB
        }
        if (id.contains("thumb") || id.contains("media") || id.contains("cover") || id.contains("poster")) {
            return SemanticRole.THUMBNAIL_MEDIA
        }
        if (id.contains("channel") || id.contains("author") || id.contains("creator") || id.contains("byline")) {
            return SemanticRole.CHANNEL_NAME
        }
        if (id.contains("single_msg") || id.contains("last_message") || id.contains("message_preview") || id.contains("row_message")) {
            return SemanticRole.MESSAGE_PREVIEW
        }
        if (id.contains("title") || id.contains("contact_name") || id.contains("heading") || id.contains("subject")) {
            return SemanticRole.TITLE
        }
        return SemanticRole.TEXT_STATIC
    }

    fun getCachedMap(): IndexedSpatialScreenMap? {
        val snap = cachedMap ?: return null
        return if (System.currentTimeMillis() - cachedAtMs <= CACHE_TTL_MS) snap else null
    }

    fun clearCache() {
        cachedMap = null
        cachedAtMs = 0L
    }

    private data class RawNode(
        val id: Int,
        val parentId: Int,
        val role: SemanticRole,
        val label: String,
        val viewIdShort: String,
        val classNameShort: String,
        val bounds: Rect,
        val clickableBounds: Rect,
        val isClickable: Boolean,
        val isScrollable: Boolean,
        val isEditable: Boolean,
        val isOffscreen: Boolean,
        val isContainer: Boolean
    )

    private data class DetectedCard(
        val rootNodeId: Int,
        val cardType: String,
        val bounds: Rect
    )

    fun parse(svc: AccessibilityService, root: AccessibilityNodeInfo): IndexedSpatialScreenMap {
        val screenRect = ScreenMetricsCompat.realBounds(svc)
        val screenW = screenRect.width().coerceAtLeast(1)
        val screenH = screenRect.height().coerceAtLeast(1)
        val isRtl = try {
            svc.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        } catch (_: Throwable) {
            false
        }
        val pkg = root.packageName?.toString()?.trim().orEmpty().ifBlank { "unknown" }

        val rawNodes = ArrayList<RawNode>(160)
        val childrenMap = HashMap<Int, MutableList<Int>>(64)
        val nodeToParent = HashMap<Int, Int>(160)

        data class QueueEntry(val node: AccessibilityNodeInfo, val parentId: Int, val clickableAncestorRect: Rect?)

        val queue = ArrayDeque<QueueEntry>(128)
        queue.addLast(QueueEntry(root, -1, null))

        var visited = 0
        try {
            while (queue.isNotEmpty() && visited < MAX_VISITED_NODES) {
                val entry = queue.removeFirst()
                val n = entry.node
                visited++
                try {
                    val visible = try { n.isVisibleToUser && !n.isPassword } catch (_: Throwable) { false }
                    if (!visible) continue

                    val rect = Rect()
                    try { n.getBoundsInScreen(rect) } catch (_: Throwable) { continue }
                    if (rect.width() <= 0 || rect.height() <= 0) continue

                    val fullId = try { n.viewIdResourceName?.trim().orEmpty() } catch (_: Throwable) { "" }
                    val shortId = fullId.substringAfterLast('/')
                    val clsShort = try { n.className?.toString()?.substringAfterLast('.').orEmpty() } catch (_: Throwable) { "" }
                    val rawText = try { n.text?.toString().orEmpty() } catch (_: Throwable) { "" }
                    val rawDesc = try { n.contentDescription?.toString().orEmpty() } catch (_: Throwable) { "" }
                    val scrubbedText = scrubSafe(rawText)
                    val scrubbedDesc = scrubSafe(rawDesc)
                    val label = scrubbedText.ifBlank { scrubbedDesc }

                    val isClickable = try { n.isClickable } catch (_: Throwable) { false }
                    val isScrollable = try { n.isScrollable } catch (_: Throwable) { false }
                    val isEditable = try { n.isEditable } catch (_: Throwable) { false }
                    val isOffscreen = rect.right <= 0 || rect.left >= screenW || rect.bottom <= 0 || rect.top >= screenH

                    val effectiveClickableBounds = if (isClickable) Rect(rect) else (entry.clickableAncestorRect ?: Rect(rect))
                    val isContainer = clsShort.contains("Layout", ignoreCase = true) ||
                        clsShort.contains("ViewGroup", ignoreCase = true) ||
                        clsShort.contains("RecyclerView", ignoreCase = true) ||
                        clsShort.contains("ListView", ignoreCase = true) ||
                        clsShort.contains("CardView", ignoreCase = true)

                    val role = inferNodeRole(scrubbedText, scrubbedDesc, shortId, clsShort, isEditable, isClickable)
                    val nodeId = rawNodes.size

                    val keepNode = isClickable || isScrollable || isEditable ||
                        label.isNotEmpty() || shortId.isNotEmpty() ||
                        (isContainer && rect.width() >= screenW * 0.14f && rect.height() >= screenH * 0.05f)

                    val nextParentId: Int
                    if (keepNode) {
                        rawNodes.add(
                            RawNode(
                                id = nodeId,
                                parentId = entry.parentId,
                                role = role,
                                label = label,
                                viewIdShort = shortId,
                                classNameShort = clsShort,
                                bounds = rect,
                                clickableBounds = effectiveClickableBounds,
                                isClickable = isClickable,
                                isScrollable = isScrollable,
                                isEditable = isEditable,
                                isOffscreen = isOffscreen,
                                isContainer = isContainer
                            )
                        )
                        nodeToParent[nodeId] = entry.parentId
                        if (entry.parentId >= 0) {
                            childrenMap.getOrPut(entry.parentId) { mutableListOf() }.add(nodeId)
                        }
                        nextParentId = nodeId
                    } else {
                        nextParentId = entry.parentId
                    }

                    val childCount = try { n.childCount } catch (_: Throwable) { 0 }
                    for (i in 0 until childCount) {
                        val c = try { n.getChild(i) } catch (_: Throwable) { null } ?: continue
                        if (visited + queue.size >= MAX_VISITED_NODES) {
                            A11yTreeWalker.recycleSafe(c)
                            break
                        }
                        queue.addLast(QueueEntry(c, nextParentId, if (isClickable) Rect(rect) else entry.clickableAncestorRect))
                    }
                } finally {
                    if (n !== root) A11yTreeWalker.recycleSafe(n)
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                val leftover = queue.removeFirst().node
                if (leftover !== root) A11yTreeWalker.recycleSafe(leftover)
            }
        }

        // Detect repeating sibling card containers
        val detectedCards = detectCards(rawNodes, childrenMap, pkg, screenW, screenH)

        // Build ancestor -> cardGroup map
        val nodeToCard = HashMap<Int, Pair<Int, String>>()
        val cardGroupsRaw = ArrayList<Pair<CardGroup, Int>>(detectedCards.size)
        for ((idx, card) in detectedCards.withIndex()) {
            val gid = idx + 1
            assignSubtree(card.rootNodeId, gid, card.cardType, childrenMap, nodeToCard)
            cardGroupsRaw.add(
                CardGroup(
                    groupId = gid,
                    cardType = card.cardType,
                    bounds = card.bounds,
                    memberIndices = emptyList(),
                    summary = ""
                ) to card.rootNodeId
            )
        }

        // Build final IndexedElement list (skipping pure empty containers unless they represent a card root)
        val elements = ArrayList<IndexedElement>(minOf(rawNodes.size, MAX_ELEMENTS))
        val groupMembers = HashMap<Int, MutableList<Int>>()
        val groupLabels = HashMap<Int, MutableList<String>>()

        for (n in rawNodes) {
            if (elements.size >= MAX_ELEMENTS) break
            val cardAssignment = nodeToCard[n.id]
            val isCardRoot = cardGroupsRaw.any { it.second == n.id }
            val meaningful = n.label.isNotEmpty() || n.isClickable || n.isScrollable || n.isEditable ||
                n.role == SemanticRole.AVATAR_PREVIEW || n.role == SemanticRole.THUMBNAIL_MEDIA || isCardRoot
            if (!meaningful) continue

            val finalRole = if (isCardRoot && cardAssignment != null) {
                when (cardAssignment.second) {
                    "LONG_VIDEO" -> SemanticRole.VIDEO_CARD_LONG
                    "SHORT" -> SemanticRole.VIDEO_CARD_SHORT
                    "PRODUCT" -> SemanticRole.PRODUCT_CARD
                    "CHAT_ROW" -> SemanticRole.CHAT_ROW
                    "STORY" -> SemanticRole.STORY_ITEM
                    "REEL" -> SemanticRole.REEL_ITEM
                    else -> SemanticRole.CARD_ROOT
                }
            } else {
                n.role
            }

            val elemIndex = elements.size + 1
            val region = classifyRegion(n.bounds.exactCenterX(), n.bounds.exactCenterY(), screenW, screenH)
            elements.add(
                IndexedElement(
                    index = elemIndex,
                    role = finalRole,
                    cardGroupId = cardAssignment?.first,
                    cardType = cardAssignment?.second,
                    region = region,
                    label = n.label,
                    viewIdShort = n.viewIdShort,
                    bounds = n.bounds,
                    clickableBounds = n.clickableBounds,
                    isClickable = n.isClickable,
                    isScrollable = n.isScrollable,
                    isEditable = n.isEditable,
                    isOffscreen = n.isOffscreen
                )
            )
            if (cardAssignment != null) {
                groupMembers.getOrPut(cardAssignment.first) { mutableListOf() }.add(elemIndex)
                if (n.label.isNotBlank() && (groupLabels[cardAssignment.first]?.size ?: 0) < 3) {
                    groupLabels.getOrPut(cardAssignment.first) { mutableListOf() }.add(n.label.take(32))
                }
            }
        }

        val finalCards = cardGroupsRaw.map { (group, _) ->
            val members = groupMembers[group.groupId].orEmpty()
            val summary = groupLabels[group.groupId]?.joinToString(" | ").orEmpty()
            group.copy(memberIndices = members, summary = summary)
        }

        val now = System.currentTimeMillis()
        val result = IndexedSpatialScreenMap(
            snapshotId = snapshotSeq.incrementAndGet(),
            packageName = pkg,
            screenW = screenW,
            screenH = screenH,
            isRtl = isRtl,
            capturedAtMs = now,
            cards = finalCards,
            elements = elements
        )
        cachedMap = result
        cachedAtMs = now
        return result
    }

    private fun inferNodeRole(
        text: String,
        desc: String,
        viewIdShort: String,
        classNameShort: String,
        isEditable: Boolean,
        isClickable: Boolean
    ): SemanticRole {
        val candidate = text.ifBlank { desc }
        val base = inferTextRole(candidate, viewIdShort, isEditable)
        if (base != SemanticRole.TEXT_STATIC) return base

        val id = viewIdShort.lowercase()
        val cls = classNameShort.lowercase()
        if (cls.contains("image") && (id.contains("avatar") || id.contains("photo") || id.contains("profile"))) {
            return SemanticRole.AVATAR_PREVIEW
        }
        if (cls.contains("image") && (id.contains("thumb") || id.contains("media") || id.contains("cover"))) {
            return SemanticRole.THUMBNAIL_MEDIA
        }
        if (isClickable) {
            return if (text.isBlank() && cls.contains("image")) {
                SemanticRole.ACTION_ICON
            } else {
                SemanticRole.BUTTON_GENERIC
            }
        }
        return SemanticRole.TEXT_STATIC
    }

    private fun detectCards(
        rawNodes: List<RawNode>,
        childrenMap: Map<Int, List<Int>>,
        pkg: String,
        screenW: Int,
        screenH: Int
    ): List<DetectedCard> {
        val out = ArrayList<DetectedCard>()
        val usedRoots = HashSet<Int>()
        val pkgLower = pkg.lowercase()
        val isYouTube = pkgLower.contains("youtube")
        val isWhatsApp = pkgLower.contains("whatsapp")
        val isInstagram = pkgLower.contains("instagram")
        val isCommerce = pkgLower.contains("alibaba") || pkgLower.contains("aliexpress") ||
            pkgLower.contains("amazon") || pkgLower.contains("noon")

        for ((parentId, siblings) in childrenMap) {
            if (siblings.size < 2) continue
            val parentNode = rawNodes.getOrNull(parentId) ?: continue
            if (!parentNode.isContainer && !parentNode.isScrollable) continue

            val candidateChildren = siblings.mapNotNull { id -> rawNodes.getOrNull(id) }
                .filter { child ->
                    !child.isOffscreen &&
                        child.bounds.width() >= screenW * 0.14f &&
                        child.bounds.height() >= screenH * 0.05f &&
                        child.bounds.height() <= screenH * 0.75f
                }
            if (candidateChildren.size < 2) continue

            for (child in candidateChildren) {
                if (child.id in usedRoots) continue
                // Skip if an ancestor is already a detected card
                if (hasUsedAncestor(child.parentId, rawNodes, usedRoots)) continue

                val subtreeNodes = collectSubtreeNodes(child.id, rawNodes, childrenMap, limit = 24)
                val roles = subtreeNodes.map { it.role }.toSet()
                val idsText = subtreeNodes.joinToString(" ") { it.viewIdShort.lowercase() }
                val wRatio = child.bounds.width().toFloat() / screenW
                val hRatio = child.bounds.height().toFloat() / screenH
                val topRatio = child.bounds.top.toFloat() / screenH

                val cardType: String? = when {
                    (isInstagram || isWhatsApp) && topRatio < 0.28f && wRatio in 0.14f..0.28f && hRatio in 0.06f..0.20f ->
                        "STORY"
                    (isYouTube || idsText.contains("short") || idsText.contains("reel")) &&
                        wRatio in 0.24f..0.56f && child.bounds.height() > child.bounds.width() * 1.15f ->
                        if (isInstagram) "REEL" else "SHORT"
                    (isCommerce || SemanticRole.PRICE in roles || SemanticRole.MOQ in roles || SemanticRole.SUPPLIER_BADGE in roles) &&
                        wRatio in 0.36f..0.58f ->
                        "PRODUCT"
                    (isWhatsApp || SemanticRole.AVATAR_PREVIEW in roles || SemanticRole.MESSAGE_PREVIEW in roles) &&
                        wRatio >= 0.78f && hRatio in 0.05f..0.18f ->
                        "CHAT_ROW"
                    (isYouTube || SemanticRole.DURATION in roles || SemanticRole.VIEW_COUNT in roles) &&
                        wRatio >= 0.75f && hRatio >= 0.14f ->
                        "LONG_VIDEO"
                    else -> null
                }

                if (cardType != null) {
                    usedRoots.add(child.id)
                    out.add(DetectedCard(child.id, cardType, child.bounds))
                }
            }
        }
        return out
    }

    private fun hasUsedAncestor(parentId: Int, rawNodes: List<RawNode>, used: Set<Int>): Boolean {
        var cur = parentId
        var guard = 0
        while (cur >= 0 && guard < 24) {
            if (cur in used) return true
            cur = rawNodes.getOrNull(cur)?.parentId ?: -1
            guard++
        }
        return false
    }

    private fun collectSubtreeNodes(
        rootId: Int,
        rawNodes: List<RawNode>,
        childrenMap: Map<Int, List<Int>>,
        limit: Int
    ): List<RawNode> {
        val result = ArrayList<RawNode>(minOf(limit, 16))
        val q = ArrayDeque<Int>()
        q.addLast(rootId)
        while (q.isNotEmpty() && result.size < limit) {
            val id = q.removeFirst()
            rawNodes.getOrNull(id)?.let { result.add(it) }
            childrenMap[id]?.forEach { q.addLast(it) }
        }
        return result
    }

    private fun assignSubtree(
        nodeId: Int,
        groupId: Int,
        cardType: String,
        childrenMap: Map<Int, List<Int>>,
        out: MutableMap<Int, Pair<Int, String>>
    ) {
        val q = ArrayDeque<Int>()
        q.addLast(nodeId)
        var guard = 0
        while (q.isNotEmpty() && guard < 64) {
            val id = q.removeFirst()
            guard++
            out[id] = groupId to cardType
            childrenMap[id]?.forEach { q.addLast(it) }
        }
    }

    private fun scrubSafe(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            AppUiMapper.scrubSensitiveText(raw, maxLen = 160)
        } catch (_: Throwable) {
            raw.trim().replace(Regex("\\s+"), " ").take(160)
        }
    }
}
