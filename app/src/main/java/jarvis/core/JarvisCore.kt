// نواة مرجعية لـ v1.0-alpha: تطبيع الأسماء + حلّها + بوابة القرار.
// Kotlin خالص بلا أي استيراد من android.* لتُختبر على JVM داخل GitHub Actions.
package jarvis.core

import java.security.MessageDigest
import java.text.Normalizer

// ───────────────────────── 1) تطبيع النص ─────────────────────────
object TextNorm {
    /** مفتاح مقارنة فقط. خزّن الاسم الأصلي دائمًا بجانبه ولا تستبدله. */
    fun key(raw: String): String {
        val s = Normalizer.normalize(raw, Normalizer.Form.NFKD)
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == 0x0640 -> Unit                                   // ـ تطويل
                cp == 0x0649 || cp == 0x06CC -> out.append('ي')        // ى ، ی
                cp == 0x0629 -> out.append('ه')                        // ة
                cp == 0x0671 -> out.append('ا')                        // ٱ
                cp == 0x06A9 -> out.append('ك')                        // ک
                Character.isDigit(cp) -> out.append(Character.digit(cp, 10)) // ٣ → 3
                Character.isLetter(cp) ->
                    out.appendCodePoint(Character.toLowerCase(cp))     // مستقل عن لغة الجهاز
                isInvisibleOrMark(cp) -> Unit                          // تشكيل، ZWJ، VS16، RLM
                else -> out.append(' ')                                // إيموجي وترقيم
            }
        }
        return out.trim().replace(Regex("\\s+"), " ")
    }

    private fun isInvisibleOrMark(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK,
        Character.COMBINING_SPACING_MARK, Character.FORMAT -> true
        else -> false
    }
}

// ───────────────────────── 2) حلّ الأسماء ─────────────────────────
data class Contact(val id: String, val displayName: String)

sealed class Resolution {
    data class Unique(val contact: Contact) : Resolution()
    data class Ambiguous(val candidates: List<Contact>) : Resolution()
    object NotFound : Resolution()
}

class AliasResolver(contacts: List<Contact>, aliases: Map<String, String>) {
    private val all = contacts
    private val byKey = contacts.groupBy { TextNorm.key(it.displayName) }
    private val byId = contacts.associateBy { it.id }
    private val aliasToId = aliases.mapKeys { TextNorm.key(it.key) }

    fun resolve(spoken: String): Resolution {
        // الاسم الحرفي بالإيموجي يفوز أولًا، فهو الذي يميّز «Ali ❤️» عن «Ali 🔧».
        all.filter { it.displayName == spoken.trim() }.singleOrNull()?.let { return Resolution.Unique(it) }
        val k = TextNorm.key(spoken)
        if (k.isEmpty()) return Resolution.NotFound
        aliasToId[k]?.let { id -> byId[id]?.let { return Resolution.Unique(it) } }
        val hits = byKey[k].orEmpty()
        return when (hits.size) {
            0 -> Resolution.NotFound            // لا تطابق جزئي ولا تقريبي: اسأل المستخدم
            1 -> Resolution.Unique(hits[0])
            else -> Resolution.Ambiguous(hits)
        }
    }
}

// ───────────────────────── 3) بوابة القرار ─────────────────────────
enum class Risk { READ, LOCAL, EXTERNAL, DESTRUCTIVE, FORBIDDEN }

/** الخطورة مكتوبة هنا في الكود. لا يقرؤها أحد من رد النموذج. */
enum class Action(val risk: Risk, val needsTarget: Boolean = false) {
    SEARCH_MEMORY(Risk.READ),
    OPEN_CHAT(Risk.LOCAL, needsTarget = true),
    SAVE_MEMORY(Risk.LOCAL),
    SCHEDULE_REMINDER(Risk.LOCAL),
    SEND_MESSAGE(Risk.EXTERNAL, needsTarget = true),
    PUBLISH(Risk.EXTERNAL),
    CREATE_SKILL(Risk.EXTERNAL),
    CHANGE_SETTING(Risk.EXTERNAL),
    DELETE(Risk.DESTRUCTIVE),
    PAY_OR_ENTER_SECRET(Risk.FORBIDDEN);

    companion object { fun parse(s: String?) = values().firstOrNull { it.name.equals(s, ignoreCase = true) } }
}

/** من أين جاء الطلب؟ نص الإشعار أو الشاشة بيانات، وليس أمرًا. */
enum class Origin { USER, UNTRUSTED_CONTENT }

data class Request(
    val action: String?,
    val origin: Origin,
    val target: Resolution? = null,
    val payload: String = "",
    val modelConfidence: Double? = null,   // قد تكون null (كما في Needle بعد LoRA محلي)
)

data class DeviceState(val healthOk: Boolean, val killSwitch: Boolean)

sealed class Decision {
    object Execute : Decision()
    /** token يربط الموافقة بالمحتوى نفسه: أي تغيير في المستلم أو النص يبطلها. */
    data class Confirm(val reason: String, val token: String) : Decision()
    data class AskWho(val candidates: List<Contact>) : Decision()
    data class Refuse(val reason: String) : Decision()
}

data class Approval(val token: String, val expiresAtMs: Long)

object PolicyGate {
    private const val ASK_BELOW = 0.70
    const val MAX_APPROVAL_TTL_MS = 120_000L

    fun decide(
        r: Request,
        d: DeviceState,
        approval: Approval? = null,
        nowMs: Long,
        consumedTokens: Set<String> = emptySet()
    ): Decision {
        if (d.killSwitch) return Decision.Refuse("kill_switch")
        val a = Action.parse(r.action) ?: return Decision.Refuse("unknown_action")
        if (a.risk == Risk.FORBIDDEN) return Decision.Refuse("forbidden")
        if (r.origin == Origin.UNTRUSTED_CONTENT) return Decision.Refuse("content_is_not_a_command")
        if (!d.healthOk && a.risk != Risk.READ) return Decision.Refuse("device_protection")

        if (a.needsTarget) when (val t = r.target) {
            is Resolution.Unique -> Unit
            is Resolution.Ambiguous -> return Decision.AskWho(t.candidates)
            else -> return Decision.AskWho(emptyList())
        }

        val token = fingerprint(a, r)
        if (approval != null &&
            approval.token == token &&
            approval.token !in consumedTokens &&
            nowMs < approval.expiresAtMs &&
            (approval.expiresAtMs - nowMs) <= MAX_APPROVAL_TTL_MS
        ) return Decision.Execute
        if (a.risk >= Risk.EXTERNAL) return Decision.Confirm("risk_${a.risk.name.lowercase()}", token)

        // الثقة ترفع الحذر فقط، ولا تمنح إذنًا أبدًا. الغياب أو NaN يعني اسأل.
        val c = r.modelConfidence
        if (a.risk == Risk.LOCAL && (c == null || c.isNaN() || c < ASK_BELOW)) return Decision.Confirm("low_confidence", token)
        return Decision.Execute
    }

    private fun fingerprint(a: Action, r: Request): String {
        val id = (r.target as? Resolution.Unique)?.contact?.id.orEmpty()
        val canon = listOf(a.name, r.origin.name, id, r.payload).joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(canon.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
