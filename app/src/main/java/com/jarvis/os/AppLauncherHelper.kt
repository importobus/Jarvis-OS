package com.jarvis.os

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import jarvis.core.TextNorm
import kotlin.math.max
import kotlin.math.min

/**
 * Resolves Arabic/English spoken app names (e.g. "كروم", "علي بابا", "تيمو", "يوتيوب")
 * into installed Android packages and launch intents at Layer 0 (0 tokens).
 * Uses ICU Arabic-Latin transliteration (API 29+) + phonetic fallback + Levenshtein + SharedPreferences cache.
 */
object AppLauncherHelper {

    private const val PREFS_CACHE = "jarvis_app_alias_cache"
    private const val SIMILARITY_THRESHOLD = 0.72

    // Specific/Lite aliases MUST appear before base app aliases so they match first.
    private val knownAliases: List<Pair<List<String>, List<String>>> = listOf(
        listOf("جوجل بلاي", "بلاي ستور", "متجر بلاي", "متجر جوجل", "سوق بلاي", "play store", "google play", "playstore") to listOf("com.android.vending"),
        listOf("خرائط جوجل", "جوجل ماب", "خرائط", "google maps", "maps") to listOf("com.google.android.apps.maps"),
        listOf("جوجل كروم", "متصفح كروم", "كروم", "المتصفح", "chrome", "google chrome") to listOf("com.android.chrome"),
        listOf("واتساب بزنس", "واتساب الاعمال", "whatsapp business", "wa business") to listOf("com.whatsapp.w4b"),
        listOf("واتساب", "واتس", "whatsapp") to listOf("com.whatsapp.w4b", "com.whatsapp"),
        listOf("انستغرام لايت", "انستقرام لايت", "انستا لايت", "instagram lite", "ig lite") to listOf("com.instagram.lite", "com.instagram.android"),
        listOf("انستقرام", "انستغرام", "انستجرام", "انستا", "instagram", "insta", "ig") to listOf("com.instagram.android", "com.instagram.lite"),
        listOf("تيك توك لايت", "تيكتوك لايت", "tiktok lite") to listOf("com.zhiliaoapp.musically.go", "com.zhiliaoapp.musically"),
        listOf("تيك توك", "تيكتوك", "tiktok", "tt") to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go"),
        listOf("يوتيوب", "يوتوب", "youtube", "yt") to listOf("com.google.android.youtube"),
        listOf("ماسنجر لايت", "مسنجر لايت", "messenger lite") to listOf("com.facebook.mlite", "com.facebook.orca"),
        listOf("ماسنجر", "الماسنجر", "مسنجر", "المسنجر", "messenger", "fb messenger") to listOf("com.facebook.orca", "com.facebook.mlite"),
        listOf("فيسبوك لايت", "فيس بوك لايت", "facebook lite", "fb lite") to listOf("com.facebook.lite", "com.facebook.katana"),
        listOf("فيسبوك", "فيس بوك", "فيس", "facebook", "fb") to listOf("com.facebook.katana", "com.facebook.lite"),
        listOf("تويتر لايت", "اكس لايت", "twitter lite", "x lite") to listOf("com.twitter.android.lite", "com.twitter.android"),
        listOf("تويتر", "تويت", "اكس", "إكس", "twitter", "x") to listOf("com.twitter.android", "com.twitter.android.lite"),
        listOf("تيليجرام", "تيليغرام", "تلجرام", "تلغرام", "تلقرام", "telegram", "tg") to listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"),
        listOf("علي اكسبريس", "علي إكسبريس", "aliexpress") to listOf("com.alibaba.aliexpresshd"),
        listOf("علي بابا", "عليبابا", "alibaba") to listOf("com.alibaba.intl.android.apps.poseidon", "com.alibaba.wireless"),
        listOf("تيمو", "temu") to listOf("com.einnovation.temu"),
        listOf("شي ان", "شي إن", "شين", "شيان", "shein") to listOf("com.zzkko"),
        listOf("سناب شات", "سناب", "snapchat") to listOf("com.snapchat.android"),
        listOf("الاعدادات", "إعدادات", "الضبط", "settings") to listOf("com.android.settings"),
        listOf("الكاميرا", "camera") to listOf("com.android.camera", "com.transsion.camera", "com.itel.camera")
    )

    fun resolveKnownPackage(spokenName: String): String? {
        val norm = TextNorm.key(spokenName)
        if (norm.isEmpty()) return null
        for ((aliases, pkgs) in knownAliases) {
            if (aliases.any { matchesAlias(norm, it) }) {
                return pkgs.firstOrNull()
            }
        }
        return null
    }

    internal fun matchesAlias(spokenNorm: String, aliasRaw: String): Boolean {
        val aliasNorm = TextNorm.key(aliasRaw)
        if (aliasNorm.isEmpty() || spokenNorm.isEmpty()) return false
        if (spokenNorm == aliasNorm) return true
        if (aliasNorm.length <= 3) {
            return spokenNorm.split(" ").any { it == aliasNorm }
        }
        return spokenNorm.contains(aliasNorm)
    }

    private val arabicPhoneticMap = mapOf(
        'ا' to "a", 'أ' to "a", 'إ' to "i", 'آ' to "a", 'ى' to "a",
        'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "j", 'ح' to "h",
        'خ' to "kh", 'د' to "d", 'ذ' to "dh", 'ر' to "r", 'ز' to "z",
        'س' to "s", 'ش' to "sh", 'ص' to "s", 'ض' to "d", 'ط' to "t",
        'ظ' to "z", 'ع' to "a", 'غ' to "gh", 'ف' to "f", 'ق' to "q",
        'ك' to "k", 'ل' to "l", 'م' to "m", 'ن' to "n", 'ه' to "h",
        'ة' to "a", 'و' to "o", 'ؤ' to "o", 'ي' to "i", 'ئ' to "i", 'پ' to "p", 'ڤ' to "v"
    )

    private val icuTransliterator: Any? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                android.icu.text.Transliterator.getInstance("Arabic-Latin")
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
    }

    internal fun toCompactLatin(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ""
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && icuTransliterator != null) {
            try {
                (icuTransliterator as android.icu.text.Transliterator).transliterate(trimmed)
            } catch (_: Throwable) {
                phoneticFallback(trimmed)
            }
        } else {
            phoneticFallback(trimmed)
        }
        return raw.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
    }

    private fun phoneticFallback(input: String): String {
        val sb = StringBuilder(input.length * 2)
        for (ch in input) {
            val mapped = arabicPhoneticMap[ch]
            if (mapped != null) {
                sb.append(mapped)
            } else if (ch in 'a'..'z' || ch in 'A'..'Z' || ch.isDigit()) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun normalizedSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val n = a.length
        val m = b.length
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..m) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        val dist = prev[m]
        return 1.0 - (dist.toDouble() / max(n, m).toDouble())
    }

    data class AppMatch(
        val packageName: String,
        val displayLabel: String
    )

    fun resolveApp(context: Context, spokenName: String): AppMatch? {
        val norm = TextNorm.key(spokenName)
        if (norm.isEmpty()) return null
        val pm = context.packageManager
        val sp = context.applicationContext.getSharedPreferences(PREFS_CACHE, Context.MODE_PRIVATE)

        // 0) Persistent alias cache (instant 0ms lookup)
        val cachedPkg = sp.getString(norm, null)
        if (!cachedPkg.isNullOrBlank()) {
            val launch = try { pm.getLaunchIntentForPackage(cachedPkg) } catch (_: Throwable) { null }
            if (launch != null) {
                val label = labelForPackage(context, cachedPkg)
                return AppMatch(cachedPkg, label)
            }
        }

        // 1) Fast exact/alias match for popular apps
        for ((aliases, pkgs) in knownAliases) {
            if (aliases.any { matchesAlias(norm, it) }) {
                for (pkg in pkgs) {
                    val launch = try { pm.getLaunchIntentForPackage(pkg) } catch (_: Throwable) { null }
                    if (launch != null) {
                        val label = try {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        } catch (_: Throwable) {
                            spokenName.trim()
                        }
                        sp.edit().putString(norm, pkg).apply()
                        return AppMatch(pkg, label)
                    }
                }
            }
        }

        // 2) Scan launchable apps by normalized label, then bilingual transliteration + Levenshtein
        val queryLatin = toCompactLatin(spokenName)
        return try {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val apps = pm.queryIntentActivities(mainIntent, 0)
            var bestContain: AppMatch? = null
            var bestFuzzy: AppMatch? = null
            var bestScore = 0.0

            for (ri in apps) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName) continue
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isEmpty()) continue
                val lNorm = TextNorm.key(label)
                if (lNorm == norm) {
                    sp.edit().putString(norm, pkg).apply()
                    return AppMatch(pkg, label)
                }
                if (bestContain == null && (lNorm.contains(norm) || norm.contains(lNorm))) {
                    bestContain = AppMatch(pkg, label)
                }
                if (queryLatin.length >= 3) {
                    val labelLatin = toCompactLatin(label)
                    if (labelLatin.length >= 3) {
                        val score = normalizedSimilarity(queryLatin, labelLatin)
                        if (score >= SIMILARITY_THRESHOLD && score > bestScore) {
                            bestScore = score
                            bestFuzzy = AppMatch(pkg, label)
                        }
                    }
                }
            }
            val chosen = bestContain ?: bestFuzzy
            if (chosen != null) {
                sp.edit().putString(norm, chosen.packageName).apply()
            }
            chosen
        } catch (_: Throwable) {
            null
        }
    }

    fun launchApp(context: Context, match: AppMatch): Boolean {
        val intent = try {
            context.packageManager.getLaunchIntentForPackage(match.packageName)
        } catch (_: Throwable) {
            null
        } ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        // Prefer AccessibilityService context first (BAL-exempt on Android 15)
        val svcCtx = ActionEngine.getServiceContext()
        if (svcCtx != null) {
            try {
                svcCtx.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openWebSearchFallback(context: Context, query: String): Boolean {
        val clean = query.trim()
        if (clean.isEmpty()) return false
        return try {
            val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(clean))
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openPlayStoreSearch(context: Context, appQuery: String): Boolean {
        val clean = appQuery.trim()
        if (clean.isEmpty()) return false
        return try {
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(clean))).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(market)
            true
        } catch (_: Throwable) {
            try {
                val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(clean))).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(web)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun isAlibabaPackage(packageName: String): Boolean =
        packageName == "com.alibaba.intl.android.apps.poseidon" || packageName == "com.alibaba.wireless"

    /**
     * Pure-JVM builder for Alibaba direct search deep-link (bypasses fragile Weex search-bar taps).
     */
    fun buildAlibabaSearchDeepLink(query: String): String? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        val encoded = java.net.URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        return "https://www.alibaba.com/trade/search?SearchText=$encoded"
    }

    fun launchAlibabaDirectSearch(context: Context, query: String, preferredPkg: String = "com.alibaba.intl.android.apps.poseidon"): Boolean {
        val url = buildAlibabaSearchDeepLink(query) ?: return false
        val pkg = if (isAlibabaPackage(preferredPkg)) preferredPkg else "com.alibaba.intl.android.apps.poseidon"
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun labelForPackage(context: Context, packageName: String): String {
        if (packageName.isBlank()) return "الشاشة الحالية"
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (_: Throwable) {
            packageName.substringAfterLast('.')
        }
    }
}
