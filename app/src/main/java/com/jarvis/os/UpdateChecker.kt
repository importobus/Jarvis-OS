package com.jarvis.os

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Opt-in GitHub Releases update checker (inspired by gkd-plus).
 * Runs ONLY when the user explicitly taps "التحديثات".
 */
object UpdateChecker {

    internal fun isNewerVersion(current: String, latest: String): Boolean {
        val curParts = parseVersionParts(current)
        val latParts = parseVersionParts(latest)
        if (latParts.isEmpty()) return false
        val maxLen = maxOf(curParts.size, latParts.size)
        for (i in 0 until maxLen) {
            val c = curParts.getOrElse(i) { 0 }
            val l = latParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return emptyList()
        val core = cleaned.substringBefore('-').substringBefore('+')
        return core.split('.').mapNotNull { seg ->
            val digits = seg.takeWhile { it.isDigit() }
            digits.toIntOrNull()
        }
    }

    fun checkLatestRelease(activity: Activity, repoSlug: String = "importobus/Jarvis-OS") {
        Toast.makeText(activity, "جارٍ فحص أحدث إصدار على GitHub...", Toast.LENGTH_SHORT).show()
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL("https://api.github.com/repos/$repoSlug/releases/latest")
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "JARVIS-OS-Android")
                }
                val code = conn.responseCode
                if (code != 200) {
                    val msg = if (code == 404) {
                        "لا يوجد إصدار عام منشور في Releases حالياً (المستودع خاص أو لم يُنشأ Release بعد)."
                    } else {
                        "تعذر فحص التحديثات (HTTP $code)."
                    }
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "")
                val rawUrl = json.optString("html_url", "https://github.com/$repoSlug/releases")
                val safeUrl = if (rawUrl.startsWith("https://", ignoreCase = true)) {
                    rawUrl
                } else {
                    "https://github.com/$repoSlug/releases"
                }
                val notes = json.optString("body", "").take(350)
                val current = try {
                    activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
                } catch (_: Throwable) {
                    ""
                }
                val hasUpdate = isNewerVersion(current, tag)
                val statusLine = if (hasUpdate) {
                    "✨ يتوفر تحديث جديد!"
                } else {
                    "✅ أنت على أحدث إصدار متاح."
                }

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("فحص التحديثات")
                        .setMessage("$statusLine\nالنسخة الحالية: $current\nأحدث إصدار متاح: $tag\n\n$notes")
                        .setPositiveButton("فتح صفحة التحميل") { _, _ ->
                            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)))
                        }
                        .setNegativeButton("إغلاق", null)
                        .show()
                }
            } catch (t: Throwable) {
                JarvisDb.getInstance(activity).logCrash("UpdateChecker", t.message ?: "unknown")
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    Toast.makeText(activity, "فشل الاتصال بـ GitHub: ${t.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }.start()
    }
}
