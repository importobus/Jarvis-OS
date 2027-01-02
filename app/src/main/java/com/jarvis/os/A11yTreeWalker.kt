package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Bounded, leak-safe Accessibility tree walker and window layer resolver.
 * Automatically calls [recycleSafe] on API < 33 for every non-returned child/parent node.
 */
object A11yTreeWalker {
    const val MAX_DEPTH = 24
    const val MAX_NODES = 650

    fun recycleSafe(node: AccessibilityNodeInfo?) {
        if (node == null || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        try {
            @Suppress("DEPRECATION")
            node.recycle()
        } catch (_: Throwable) {
        }
    }

    /**
     * Breadth-first traversal bounded by [maxDepth] and [maxNodes].
     * Does NOT recycle [root]; caller retains ownership of [root].
     * Visitor returns `true` to continue, `false` to stop early.
     */
    fun walkBfs(
        root: AccessibilityNodeInfo,
        maxDepth: Int = MAX_DEPTH,
        maxNodes: Int = MAX_NODES,
        visitor: (node: AccessibilityNodeInfo, depth: Int) -> Boolean
    ) {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>(64)
        queue.addLast(root to 0)
        var visited = 0

        try {
            while (queue.isNotEmpty() && visited < maxNodes) {
                val (node, depth) = queue.removeFirst()
                visited++

                val keepGoing = try {
                    visitor(node, depth)
                } catch (_: Throwable) {
                    false
                }

                if (!keepGoing) {
                    if (node !== root) recycleSafe(node)
                    break
                }

                if (depth < maxDepth && visited + queue.size < maxNodes) {
                    val count = try { node.childCount } catch (_: Throwable) { 0 }
                    for (i in 0 until count) {
                        val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                        if (visited + queue.size >= maxNodes) {
                            recycleSafe(child)
                            break
                        }
                        queue.addLast(child to (depth + 1))
                    }
                }

                if (node !== root) recycleSafe(node)
            }
        } finally {
            while (queue.isNotEmpty()) {
                val (leftover, _) = queue.removeFirst()
                if (leftover !== root) recycleSafe(leftover)
            }
        }
    }

    /**
     * Depth-first traversal bounded by [maxDepth] and [maxNodes].
     * Does NOT recycle [root]; caller retains ownership of [root].
     * Visitor returns `true` to continue, `false` to stop early.
     */
    fun walkDfs(
        root: AccessibilityNodeInfo,
        maxDepth: Int = MAX_DEPTH,
        maxNodes: Int = MAX_NODES,
        visitor: (node: AccessibilityNodeInfo, depth: Int) -> Boolean
    ) {
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>(64)
        stack.addLast(root to 0)
        var visited = 0

        try {
            while (stack.isNotEmpty() && visited < maxNodes) {
                val (node, depth) = stack.removeLast()
                visited++

                val keepGoing = try {
                    visitor(node, depth)
                } catch (_: Throwable) {
                    false
                }

                if (!keepGoing) {
                    if (node !== root) recycleSafe(node)
                    break
                }

                if (depth < maxDepth && visited + stack.size < maxNodes) {
                    val count = try { node.childCount } catch (_: Throwable) { 0 }
                    for (i in count - 1 downTo 0) {
                        val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                        if (visited + stack.size >= maxNodes) {
                            recycleSafe(child)
                            break
                        }
                        stack.addLast(child to (depth + 1))
                    }
                }

                if (node !== root) recycleSafe(node)
            }
        } finally {
            while (stack.isNotEmpty()) {
                val (leftover, _) = stack.removeLast()
                if (leftover !== root) recycleSafe(leftover)
            }
        }
    }

    /**
     * Finds the first node matching [predicate] using bounded BFS.
     * Caller owns the returned node (if non-null and not [root]); all other fetched nodes are recycled.
     */
    fun findFirstBfs(
        root: AccessibilityNodeInfo,
        maxDepth: Int = MAX_DEPTH,
        maxNodes: Int = MAX_NODES,
        predicate: (node: AccessibilityNodeInfo, depth: Int) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>(64)
        queue.addLast(root to 0)
        var visited = 0
        var match: AccessibilityNodeInfo? = null

        try {
            while (queue.isNotEmpty() && visited < maxNodes) {
                val (node, depth) = queue.removeFirst()
                visited++

                val matched = try {
                    predicate(node, depth)
                } catch (_: Throwable) {
                    false
                }

                if (matched) {
                    match = node
                    break
                }

                if (depth < maxDepth && visited + queue.size < maxNodes) {
                    val count = try { node.childCount } catch (_: Throwable) { 0 }
                    for (i in 0 until count) {
                        val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
                        if (visited + queue.size >= maxNodes) {
                            recycleSafe(child)
                            break
                        }
                        queue.addLast(child to (depth + 1))
                    }
                }

                if (node !== root) recycleSafe(node)
            }
        } finally {
            while (queue.isNotEmpty()) {
                val (leftover, _) = queue.removeFirst()
                if (leftover !== root && leftover !== match) recycleSafe(leftover)
            }
        }
        return match
    }

    /**
     * Walks up parent nodes up to [maxLevels], returning the first ancestor matching [predicate].
     * Automatically recycles every intermediate non-returned parent node on API < 33.
     */
    fun findParent(
        node: AccessibilityNodeInfo,
        maxLevels: Int = 1,
        predicate: (ancestor: AccessibilityNodeInfo, level: Int) -> Boolean
    ): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = try { node.parent } catch (_: Throwable) { null }
        var level = 1
        while (current != null && level <= maxLevels) {
            val matched = try {
                predicate(current, level)
            } catch (_: Throwable) {
                false
            }
            if (matched) return current

            val next = try { current.parent } catch (_: Throwable) { null }
            recycleSafe(current)
            current = next
            level++
        }
        recycleSafe(current)
        return null
    }
}

/**
 * Resolves z-ordered window layers from [AccessibilityService.getWindows],
 * detects IME bounds and active dialog/bottom-sheet overlays, and avoids leaking window roots.
 */
object WindowLayerResolver {

    data class WindowLayerInfo(
        val packageName: String,
        val type: Int,
        val layer: Int,
        val isFocused: Boolean,
        val isActive: Boolean,
        val bounds: Rect
    )

    fun getLayersByZOrder(svc: AccessibilityService): List<WindowLayerInfo> {
        val windows = try { svc.windows } catch (_: Throwable) { null } ?: return emptyList()
        val out = ArrayList<WindowLayerInfo>(windows.size)
        for (win in windows) {
            var root: AccessibilityNodeInfo? = null
            try {
                root = try { win.root } catch (_: Throwable) { null }
                val pkg = root?.packageName?.toString()?.trim().orEmpty()
                val rect = Rect()
                try { win.getBoundsInScreen(rect) } catch (_: Throwable) {}
                out.add(
                    WindowLayerInfo(
                        packageName = pkg,
                        type = win.type,
                        layer = win.layer,
                        isFocused = win.isFocused,
                        isActive = win.isActive,
                        bounds = rect
                    )
                )
            } catch (_: Throwable) {
            } finally {
                A11yTreeWalker.recycleSafe(root)
            }
        }
        out.sortByDescending { it.layer }
        return out
    }

    /**
     * Returns the top Y coordinate (in screen pixels) of the active IME window,
     * or `null` if no visible soft keyboard window is present.
     */
    fun getImeTopY(svc: AccessibilityService): Int? {
        val layers = getLayersByZOrder(svc)
        for (info in layers) {
            if (info.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                (info.isActive || info.isFocused || info.bounds.height() > 0) &&
                info.bounds.top > 0 &&
                info.bounds.height() > 0
            ) {
                return info.bounds.top
            }
        }
        return null
    }

    fun isImeVisible(svc: AccessibilityService): Boolean = getImeTopY(svc) != null

    /**
     * Detects whether a dialog, alert, or bottom-sheet overlay window is currently active
     * above the base application window.
     */
    fun hasActiveDialogOrBottomSheet(
        svc: AccessibilityService,
        screenW: Int = ScreenMetricsCompat.realWidth(svc),
        screenH: Int = ScreenMetricsCompat.realHeight(svc),
        targetPkg: String = ""
    ): Boolean {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val layers = getLayersByZOrder(svc)
        val appLayers = layers.filter { info ->
            info.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                info.packageName != svc.packageName &&
                (targetPkg.isBlank() || info.packageName == targetPkg)
        }
        if (appLayers.isEmpty()) return false
        val top = appLayers.first()
        val coversMostScreen = top.bounds.width() >= safeW * 0.92f && top.bounds.height() >= safeH * 0.85f
        val isPartialOverlay = !coversMostScreen &&
            top.bounds.width() > 0 &&
            top.bounds.height() > 0 &&
            (top.isFocused || top.isActive)
        if (isPartialOverlay) return true
        return appLayers.size >= 2 && (top.isFocused || top.isActive) && top.layer > appLayers.last().layer
    }
}
