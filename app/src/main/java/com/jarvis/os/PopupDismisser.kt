package com.jarvis.os

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

/**
 * Automatic Splash / Promo / Modal Popup Dismisser (JARVIS OS v2.7.0).
 *
 * Clears blocking promo banners in Alibaba, Temu, Shein, Messenger, etc. before
 * search or tap automation runs — strictly guarded by `WaSelectorConfig.isBlockedSafetyText`
 * so payment, checkout, buy, or destructive CTAs are NEVER tapped.
 */
object PopupDismisser {

    data class DismissCandidate(
        val label: String,
        val viewId: String,
        val boundsPct: List<Int>,
        val clickable: Boolean
    )

    private val exactCloseSymbols = setOf("✕", "✖", "×", "x", "╳")

    private val closeKeywords = listOf(
        "close", "skip", "dismiss", "not now", "later", "no thanks", "maybe later",
        "إغلاق", "اغلاق", "تخطي", "لاحقاً", "لاحقا", "ليس الآن", "ليس الان", "إلغاء", "الغاء"
    )

    private val closeIdHints = listOf(
        "iv_close", "btn_close", "close_btn", "dialog_close", "popup_close",
        "skip_btn", "btn_skip", "ad_close", "close_icon", "img_close"
    )

    fun isCloseLabel(label: String, viewId: String = ""): Boolean {
        val cleanLabel = label.trim()
        val cleanId = viewId.trim().lowercase(Locale.ROOT)
        if (cleanLabel.isEmpty() && cleanId.isEmpty()) return false
        if (WaSelectorConfig.isBlockedSafetyText(cleanLabel) || WaSelectorConfig.isBlockedSafetyText(cleanId)) {
            return false
        }
        val lower = cleanLabel.lowercase(Locale.ROOT)
        if (lower in exactCloseSymbols) return true
        if (closeKeywords.any { lower == it || lower.startsWith("$it ") || lower.contains(it) }) {
            // Avoid accidentally matching long sentences that happen to contain "later" or "close"
            if (cleanLabel.length <= 28) return true
        }
        val shortId = cleanId.substringAfterLast('/')
        if (closeIdHints.any { shortId.contains(it) }) return true
        return false
    }

    fun scoreDismissCandidate(c: DismissCandidate): Int {
        if (!isCloseLabel(c.label, c.viewId)) return 0
        var score = 0
        val lower = c.label.trim().lowercase(Locale.ROOT)
        val shortId = c.viewId.substringAfterLast('/').lowercase(Locale.ROOT)
        if (lower in exactCloseSymbols) score += 55
        if (closeKeywords.any { lower == it }) score += 50
        else if (closeKeywords.any { lower.contains(it) }) score += 35
        if (closeIdHints.any { shortId.contains(it) }) score += 45
        if (c.clickable) score += 15
        if (c.boundsPct.size == 4) {
            val l = c.boundsPct[0]
            val t = c.boundsPct[1]
            val r = c.boundsPct[2]
            val b = c.boundsPct[3]
            val w = (r - l).coerceAtLeast(0)
            val h = (b - t).coerceAtLeast(0)
            // Small corner or bottom-center close button inside modal
            if (w in 3..35 && h in 2..16) score += 15
            if (t in 3..35 && (r >= 72 || l <= 28)) score += 15
            if (t in 68..92 && l >= 30 && r <= 70) score += 10
        }
        return score
    }

    fun dismissBlockingPopupIfPresent(
        svc: AccessibilityService,
        expectedPkg: String = "",
        tapByGesture: ((Float, Float) -> Boolean)? = null
    ): Boolean {
        val root = try { svc.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val activePkg = root.packageName?.toString().orEmpty()
        if (expectedPkg.isNotBlank() && activePkg.isNotBlank() && activePkg != expectedPkg) {
            return false
        }
        val screenW = ScreenMetricsCompat.realWidth(svc).coerceAtLeast(1)
        val screenH = ScreenMetricsCompat.realHeight(svc).coerceAtLeast(1)

        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestRect = Rect()

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            val label = listOfNotNull(
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ).firstOrNull().orEmpty()
            val vid = node.viewIdResourceName.orEmpty()
            if (label.isNotEmpty() || vid.isNotEmpty()) {
                val r = Rect()
                try { node.getBoundsInScreen(r) } catch (_: Throwable) {}
                if (r.width() > 0 && r.height() > 0) {
                    val bPct = listOf(
                        ((r.left.toFloat() / screenW) * 100f).toInt().coerceIn(0, 100),
                        ((r.top.toFloat() / screenH) * 100f).toInt().coerceIn(0, 100),
                        ((r.right.toFloat() / screenW) * 100f).toInt().coerceIn(0, 100),
                        ((r.bottom.toFloat() / screenH) * 100f).toInt().coerceIn(0, 100)
                    )
                    val score = scoreDismissCandidate(
                        DismissCandidate(label = label, viewId = vid, boundsPct = bPct, clickable = node.isClickable)
                    )
                    if (score > bestScore) {
                        bestScore = score
                        bestNode = node
                        bestRect = Rect(r)
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                scan(ch, depth + 1)
            }
        }

        scan(root, 0)
        val target = bestNode ?: return false
        if (bestScore < 45) return false

        val clicked = try {
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Throwable) {
            false
        }
        val tapped = if (clicked) {
            true
        } else if (tapByGesture != null && bestRect.width() > 0 && bestRect.height() > 0) {
            tapByGesture(bestRect.exactCenterX(), bestRect.exactCenterY())
        } else {
            false
        }
        if (tapped) {
            try { Thread.sleep(450L) } catch (_: Throwable) {}
        }
        return tapped
    }
}
