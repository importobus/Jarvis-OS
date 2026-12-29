package com.jarvis.os

import android.content.Context
import android.provider.ContactsContract
import org.json.JSONArray
import java.util.Locale

object GroupExclusionEngine {

    private val defaultPersonalBios = setOf(
        "hey there! i am using whatsapp.",
        "hey there! i am using whatsapp",
        "available",
        "busy",
        "at school",
        "at the movies",
        "at work",
        "battery about to die",
        "can't talk, whatsapp only",
        "in a meeting",
        "at the gym",
        "sleeping",
        "urgent calls only",
        "متاح",
        "مشغول",
        "في العمل",
        "في اجتماع"
    )

    private val rawPhoneRegex = Regex("^[+\\d\\s\\-()]{7,20}$")

    fun loadNormalizedDeviceContactNames(context: Context): Set<String> {
        if (!PhoneContactsHelper.hasReadContactsPermission(context)) return emptySet()
        val out = HashSet<String>()
        try {
            val proj = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                proj,
                null,
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val n = c.getString(0)?.trim().orEmpty()
                    val norm = PhoneContactsHelper.normalizeForCmd(n)
                    if (norm.length >= 2) out.add(norm)
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun loadNormalizedVipNames(context: Context): Set<String> {
        return JarvisDb.getInstance(context)
            .getAllVipContacts()
            .map { PhoneContactsHelper.normalizeForCmd(it.displayNameRaw) }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /**
     * Strict source filter for Group Indexer (especially important for App Twin where phone_type is often empty).
     */
    fun isLikelyIndividualRow(
        name: String,
        phoneType: String,
        statusSubtitle: String,
        deviceContactsNorm: Set<String>,
        vipNorm: Set<String>
    ): Boolean {
        if (phoneType.isNotEmpty()) return true
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        val asciiName = PhoneContactsHelper.toAsciiDigits(trimmed)
        if (rawPhoneRegex.matches(asciiName)) return true

        val lowBio = statusSubtitle.trim().lowercase(Locale.ROOT)
        if (lowBio.isNotEmpty() && lowBio in defaultPersonalBios) return true

        val norm = PhoneContactsHelper.normalizeForCmd(trimmed)
        if (norm in deviceContactsNorm || norm in vipNorm) return true
        return false
    }

    /**
     * Local one-tap cleanup: disables any saved group that matches a phone contact, VIP, raw phone number,
     * or any saved permanent exclusion keyword.
     */
    fun cleanIndividualsAndRules(context: Context, profile: String): Pair<Int, List<String>> {
        val db = JarvisDb.getInstance(context)
        val enabled = db.getWaGroups(profile, onlyEnabled = true)
        if (enabled.isEmpty()) return 0 to emptyList()

        val contacts = loadNormalizedDeviceContactNames(context)
        val vips = loadNormalizedVipNames(context)
        val rules = db.getExcludeKeywords().map { PhoneContactsHelper.normalizeForCmd(it) }.filter { it.isNotEmpty() }

        val toDisableIds = ArrayList<Long>()
        val disabledNames = ArrayList<String>()

        for (g in enabled) {
            val norm = PhoneContactsHelper.normalizeForCmd(g.groupName)
            val ascii = PhoneContactsHelper.toAsciiDigits(g.groupName.trim())
            val hitRule = rules.any { r -> norm.contains(r) }
            val hitPerson = rawPhoneRegex.matches(ascii) || norm in contacts || norm in vips
            if (hitRule || hitPerson) {
                toDisableIds.add(g.id)
                disabledNames.add(g.groupName)
            }
        }
        val changed = db.setWaGroupsEnabledByIds(toDisableIds, false)
        db.logAudit("USER", "CLEAN_WA_GROUPS", profile, "LOCAL", "EXECUTE", "disabled=$changed")
        return changed to disabledNames
    }

    /**
     * Whitelist Mode: disables all groups in [profile], then enables ONLY groups matching any keyword.
     */
    fun applyWhitelistMode(context: Context, profile: String, rawKeywords: String): Int {
        val keywords = rawKeywords
            .split(",", "،", "\n", ";", "؛")
            .map { PhoneContactsHelper.normalizeForCmd(it) }
            .filter { it.length >= 2 }
        if (keywords.isEmpty()) return -1
        val db = JarvisDb.getInstance(context)
        val enabledCount = db.enableOnlyMatchingKeywords(profile, keywords)
        db.logAudit("USER", "WHITELIST_WA_GROUPS", profile, "LOCAL", "EXECUTE", "enabled=$enabledCount")
        return enabledCount
    }

    /**
     * AI Smart Classification via Gemini (sends ONLY group names, zero messages!).
     * Returns (proposedGroupsToExclude, statusMessage) so the user confirms before disabling.
     */
    fun proposeExclusionsWithGemini(context: Context, profile: String): Pair<List<WaGroupItem>, String> {
        val db = JarvisDb.getInstance(context)
        val enabled = db.getWaGroups(profile, onlyEnabled = true)
        if (enabled.isEmpty()) return emptyList<WaGroupItem>() to "لا توجد قروبات مفعّلة في $profile للفرز."

        val proposed = ArrayList<WaGroupItem>()
        val seenIds = HashSet<Long>()
        val batchSize = 80
        var i = 0
        var apiErrors = 0
        var skippedBatches = 0

        while (i < enabled.size) {
            val batch = enabled.subList(i, minOf(i + batchSize, enabled.size))
            val numbered = batch.mapIndexed { idx, g ->
                "${idx + 1}. ${g.groupName.replace("\n", " ").replace("\r", " ").trim().take(60)}"
            }.joinToString("\n")
            val prompt = """
أنت مساعد فرز قوائم واتساب لتاجر في اليمن. القائمة التالية تحتوي أسماء قروبات وبعضها قد يكون أسماء أشخاص أفراد أو عائلة أو جامعة أو شحن أو محادثات خاصة وليست قروبات تسويق/بيع/عروض/إعلانات.
أعد فقط كائن JSON بصيغة {"exclude":[2,5,9]} يحتوي أرقام (1-based indices) للأسماء التي يُنصح باستبعادها من حملات الحالات التجارية (مثل: أسماء أشخاص أفراد، عائلة، أهل، جامعة، دراسة، طب، شحن، لوجستيك، أصدقاء، عمل خاص).
أبقِ قروبات السوق والبيع والشراء والتسويق والحراج والمتاجر والعروض والإعلانات والعملاء.

القائمة:
$numbered
""".trimIndent()

            val raw = GeminiClient.askRawText(context, prompt, maxOutputTokens = 800, jsonMode = true)
            if (raw.isNullOrBlank()) {
                apiErrors++
                skippedBatches = ((enabled.size - i) + batchSize - 1) / batchSize
                break
            }
            var parsedArr: JSONArray? = null
            try {
                val objStart = raw.indexOf('{')
                val objEnd = raw.lastIndexOf('}')
                if (objStart >= 0 && objEnd > objStart) {
                    parsedArr = org.json.JSONObject(raw.substring(objStart, objEnd + 1)).optJSONArray("exclude")
                }
            } catch (_: Throwable) {}
            if (parsedArr == null) {
                val start = raw.indexOf('[')
                val end = raw.lastIndexOf(']')
                if (start >= 0 && end > start) {
                    try { parsedArr = JSONArray(raw.substring(start, end + 1)) } catch (_: Throwable) {}
                }
            }
            if (parsedArr != null) {
                for (k in 0 until parsedArr.length()) {
                    val oneBased = parsedArr.optInt(k, -1)
                    if (oneBased in 1..batch.size) {
                        val item = batch[oneBased - 1]
                        if (seenIds.add(item.id)) proposed.add(item)
                    }
                }
            }
            i += batchSize
        }

        if (apiErrors > 0 && proposed.isEmpty()) {
            return emptyList<WaGroupItem>() to "تعذّر الاتصال بـ Gemini للفرز الذكي (تأكد من مفتاح API والإنترنت)."
        }
        val skippedNote = if (skippedBatches > 0) " (تبقّت $skippedBatches دفعة لم تُفحص بسبب الحد/الشبكة)" else ""
        return proposed to "اقترح الذكاء الاصطناعي استبعاد ${proposed.size} اسماً من أصل ${enabled.size} في $profile$skippedNote."
    }
}
