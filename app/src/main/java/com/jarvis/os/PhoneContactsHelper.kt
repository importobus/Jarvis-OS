package com.jarvis.os

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import jarvis.core.AliasResolver
import jarvis.core.Resolution
import jarvis.core.TextNorm

sealed class ContactLookupResult {
    data class Found(val displayName: String, val phone: String, val source: String) : ContactLookupResult()
    data class Ambiguous(val candidates: List<Pair<String, String>>) : ContactLookupResult()
    object NotFound : ContactLookupResult()
}

object PhoneContactsHelper {
    /**
     * Converts Arabic-Indic digits (٠-٩ / ۰-۹) to ASCII digits (0-9).
     */
    fun toAsciiDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Unified Arabic + Latin command normalizer delegated to TextNorm.key after Arabic-digit conversion.
     */
    fun normalizeForCmd(raw: String): String = TextNorm.key(toAsciiDigits(raw))

    /**
     * Canonical phone deduplication key (uses last 9 digits for Yemen numbers so
     * +967771234567, 00967771234567, 0771234567, and 771234567 map to the same key).
     */
    internal fun phoneDedupKey(rawPhone: String): String {
        val digits = toAsciiDigits(rawPhone).filter { it.isDigit() }
        return if (digits.length >= 9) digits.takeLast(9) else digits
    }

    /**
     * Formats phone numbers for WhatsApp (api.whatsapp.com/send?phone=...)
     * Automatically adds Yemen country code (967) for local 9-digit (7xxxxxxxx) or 10-digit (07xxxxxxxx) numbers.
     */
    fun formatYemenWhatsAppDigits(rawPhone: String): String {
        var digits = toAsciiDigits(rawPhone).filter { it.isDigit() }
        if (digits.startsWith("00") && digits.length > 10) {
            digits = digits.substring(2)
        }
        if (digits.length == 10 && digits.startsWith("07")) {
            digits = "967" + digits.substring(1)
        } else if (digits.length == 9 && digits.startsWith("7")) {
            digits = "967$digits"
        }
        return digits
    }

    fun hasReadContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * Unified contact lookup order:
     * 1) JARVIS internal aliases/contacts (jarvis_os.db)
     * 2) JARVIS VIP whitelist (jarvis_os.db)
     * 3) Android device contacts (ContactsContract, if READ_CONTACTS is granted)
     */
    fun resolvePhone(context: Context, query: String): ContactLookupResult {
        val qClean = query.trim()
        val qNorm = normalizeForCmd(qClean)
        if (qNorm.isEmpty()) return ContactLookupResult.NotFound

        val db = JarvisDb.getInstance(context)

        // 1) JARVIS Aliases / Contacts (fallback to searching resolved displayName in Android Contacts!)
        val resolver = AliasResolver(db.getAllJarvisContacts(), db.getAllAliasMap())
        var resolvedAliasName: String? = null
        when (val res = resolver.resolve(qClean)) {
            is Resolution.Unique -> {
                val phone = db.getContactPhone(res.contact.id)
                if (!phone.isNullOrBlank()) {
                    val cleanDigits = toAsciiDigits(phone).filter { it.isDigit() }
                    if (cleanDigits.length >= 4) {
                        return ContactLookupResult.Found(res.contact.displayName, phone, "ألقاب جارفيس")
                    }
                }
                resolvedAliasName = res.contact.displayName
            }
            is Resolution.Ambiguous -> {
                val cands = res.candidates.mapNotNull { c ->
                    db.getContactPhone(c.id)?.takeIf { it.isNotBlank() && toAsciiDigits(it).any(Char::isDigit) }?.let { c.displayName to it }
                }
                if (cands.size == 1) {
                    return ContactLookupResult.Found(cands[0].first, cands[0].second, "ألقاب جارفيس")
                }
                if (cands.size > 1) {
                    return ContactLookupResult.Ambiguous(cands.take(5))
                }
            }
            is Resolution.NotFound -> Unit
        }

        // 2) JARVIS VIP list
        val vips = db.getAllVipContacts()
        val vipExact = vips.firstOrNull { normalizeForCmd(it.displayNameRaw) == qNorm && it.phone.isNotBlank() }
        if (vipExact != null) {
            return ContactLookupResult.Found(vipExact.displayNameRaw, vipExact.phone, "قائمة VIP")
        }

        // 3) Android Device Contacts (ContactsContract)
        if (!hasReadContactsPermission(context)) {
            return ContactLookupResult.NotFound
        }

        val exactMatches = LinkedHashMap<String, Pair<String, String>>()
        val partialMatches = LinkedHashMap<String, Pair<String, String>>()

        try {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                val nameIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = c.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                if (nameIdx < 0 || numIdx < 0) return@use
                while (c.moveToNext()) {
                    val name = c.getString(nameIdx)?.trim().orEmpty()
                    val num = c.getString(numIdx)?.trim().orEmpty()
                    if (name.isEmpty() || num.isEmpty()) continue
                    val digitsKey = phoneDedupKey(num)
                    if (digitsKey.length < 4) continue
                    val searchTargetNorm = if (!resolvedAliasName.isNullOrBlank()) normalizeForCmd(resolvedAliasName) else qNorm
                    val nameNorm = normalizeForCmd(name)
                    if (nameNorm == searchTargetNorm || nameNorm == qNorm) {
                        exactMatches.putIfAbsent(digitsKey, name to num)
                    } else if (nameNorm.contains(searchTargetNorm) ||
                        (nameNorm.length >= 3 && searchTargetNorm.length >= 3 && searchTargetNorm.contains(nameNorm)) ||
                        (searchTargetNorm != qNorm && (nameNorm.contains(qNorm) || (nameNorm.length >= 3 && qNorm.length >= 3 && qNorm.contains(nameNorm))))
                    ) {
                        partialMatches.putIfAbsent(digitsKey, name to num)
                    }
                }
            }
        } catch (t: Throwable) {
            db.logCrash("ContactsHelper", "${t.javaClass.simpleName}: ${t.message}")
            return ContactLookupResult.NotFound
        }

        if (exactMatches.size == 1) {
            val only = exactMatches.values.first()
            return ContactLookupResult.Found(only.first, only.second, "جهات اتصال الهاتف")
        }
        if (exactMatches.size > 1) {
            return ContactLookupResult.Ambiguous(exactMatches.values.take(5))
        }
        if (partialMatches.size == 1) {
            val only = partialMatches.values.first()
            return ContactLookupResult.Found(only.first, only.second, "جهات اتصال الهاتف")
        }
        if (partialMatches.size > 1) {
            return ContactLookupResult.Ambiguous(partialMatches.values.take(5))
        }

        return ContactLookupResult.NotFound
    }
}
