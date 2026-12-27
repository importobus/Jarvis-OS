package com.jarvis.os

import android.os.Build

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Strictly opt-in, read-only WhatsApp UI & Share Chooser structure probe (Phase 1).
 * Armed only for 60 seconds when triggered by the user; never clicks or mutates anything.
 * Captures viewIds, class names, contentDescriptions, and short UI labels (never full chat bodies)
 * so Phase 2 (Group Indexer + Status Mention Engine) uses verified selectors for this device.
 */
object WaUiProbe {
    private const val PROBE_DURATION_MS = 60_000L
    private const val THROTTLE_MS = 1_100L
    private const val MAX_SNAPSHOTS = 14
    private const val MAX_NODES_PER_SNAPSHOT = 38

    private val allowedPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "android",
        "com.android.intentresolver",
        "com.transsion.resolver"
    )

    @Volatile private var armedUntilMs = 0L
    @Volatile private var lastCaptureMs = 0L
    private val lock = Any()
    private val snapshots = ArrayList<String>()
    private val seenSignatures = HashSet<String>()
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.US) }

    fun arm(): Long {
        synchronized(lock) {
            snapshots.clear()
            seenSignatures.clear()
            lastCaptureMs = 0L
            armedUntilMs = System.currentTimeMillis() + PROBE_DURATION_MS
            return armedUntilMs
        }
    }

    fun disarm() {
        armedUntilMs = 0L
    }

    fun isArmed(): Boolean {
        val now = System.currentTimeMillis()
        if (armedUntilMs == 0L) return false
        if (now > armedUntilMs) {
            armedUntilMs = 0L
            return false
        }
        return true
    }

    fun remainingSeconds(): Int {
        val rem = armedUntilMs - System.currentTimeMillis()
        return if (rem > 0) ((rem + 999L) / 1000L).toInt() else 0
    }

    fun snapshotCount(): Int = synchronized(lock) { snapshots.size }

    fun onAccessibilityEvent(service: AccessibilityService, event: AccessibilityEvent?) {
        if (!isArmed() || event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in allowedPackages) return

        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (now - lastCaptureMs < THROTTLE_MS) return
            lastCaptureMs = now
        }

        val root = try {
            service.rootInActiveWindow
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            val cls = event.className?.toString()?.substringAfterLast('.') ?: "?"
            val lines = ArrayList<String>()
            collectNodes(root, lines, depth = 0)
            if (lines.isEmpty()) return

            val sig = "$pkg|$cls|${lines.take(8).joinToString("|")}"
            synchronized(lock) {
                if (snapshots.size >= MAX_SNAPSHOTS) {
                    armedUntilMs = 0L
                    return
                }
                if (sig in seenSignatures) return
                seenSignatures.add(sig)
                lastCaptureMs = now
                val header = "=== [${(timeFmt.get()?.format(Date(now)).orEmpty())}] pkg=$pkg screen=$cls (nodes=${lines.size}) ==="
                snapshots.add(header + "\n" + lines.joinToString("\n"))
            }
        } finally {
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun collectNodes(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || out.size >= MAX_NODES_PER_SNAPSHOT || depth > 14) return
        val viewId = node.viewIdResourceName?.substringAfter(":id/") ?: ""
        val desc = node.contentDescription?.toString()?.trim()?.replace('\n', ' ')?.take(40) ?: ""
        val txt = node.text?.toString()?.trim()?.replace('\n', ' ')?.take(36) ?: ""
        val cls = node.className?.toString()?.substringAfterLast('.') ?: ""

        val flags = buildString {
            if (node.isClickable) append("C")
            if (node.isEditable) append("E")
            if (node.isScrollable) append("S")
            if (node.isCheckable) append("K")
            if (node.isSelected) append("*")
        }

        val interesting = viewId.isNotEmpty() || desc.isNotEmpty() || node.isEditable ||
            node.isScrollable || (node.isClickable && txt.isNotEmpty())

        if (interesting) {
            val parts = ArrayList<String>()
            if (viewId.isNotEmpty()) parts.add("id=$viewId")
            parts.add("cls=$cls")
            if (flags.isNotEmpty()) parts.add("f=$flags")
            if (desc.isNotEmpty()) parts.add("desc=\"$desc\"")
            if (txt.isNotEmpty()) parts.add("txt=\"$txt\"")
            out.add("  - " + parts.joinToString(" | "))
        }

        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_NODES_PER_SNAPSHOT) break
            val child = try {
                node.getChild(i)
            } catch (_: Throwable) {
                null
            }
            if (child != null) {
                try {
                    collectNodes(child, out, depth + 1)
                } finally {
                    try {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            @Suppress("DEPRECATION")
                            child.recycle()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    fun buildReport(): String = synchronized(lock) {
        if (snapshots.isEmpty()) {
            "لا توجد لقطات فحص بعد.\nاضغط «تشغيل الفحص (60 ثانية)»، ثم افتح واتساب (تبويب المجموعات + شاشة إضافة حالة + زر @) وارجع هنا."
        } else {
            "تقرير فحص واجهة الواتساب (لقطات: ${snapshots.size}):\n\n" + snapshots.joinToString("\n\n")
        }
    }
}
