package com.jarvis.os

import java.text.Normalizer
import java.util.Locale

/** Local, deterministic classification. External content is never an executable instruction. */
object CommunicationIntelligence {
    enum class Kind(val label: String) {
        UNKNOWN("غير محدد"), PERSONAL("شخصي"), GREETING("تحية / شكر"),
        ADVERTISEMENT("إعلان"), GROUP("مجموعة"), PRICE("استفسار سعر"),
        AVAILABILITY("استفسار توفر"), SHIPPING("استفسار توصيل"), IMPORT("استفسار استيراد"),
        PURCHASE("طلب شراء محتمل"), QUOTATION("عرض مورد"), FOLLOW_UP("متابعة طلبية"),
        COMPLAINT("شكوى / دعم"), PAYMENT("مالي"), SECURITY("محتوى حساس"), MEDIA("وسائط")
    }
    enum class Relationship(val label: String, val priority: Int) {
        DEFAULT("افتراضي", 0), PARTNER("الزوج / الزوجة", 35), FAMILY("العائلة", 30),
        FRIEND("صديق", 12), CUSTOMER("عميل", 15), SUPPLIER("مورد", 12), MUTED("صامت", -100)
    }
    data class Decision(val kind: Kind, val score: Int, val urgent: Boolean, val reason: String, val relationship: Relationship = Relationship.DEFAULT) {
        val lead: Boolean get() = kind in setOf(Kind.PRICE, Kind.AVAILABILITY, Kind.SHIPPING, Kind.IMPORT, Kind.PURCHASE)
        val silent: Boolean get() = score < 25
        val legacyTag: String? get() = when(kind) {
            Kind.PRICE -> "PRICE_ASK"
            Kind.AVAILABILITY -> "AVAILABILITY"
            Kind.IMPORT -> "B2B_IMPORTO"
            Kind.SHIPPING, Kind.PURCHASE -> "ORDER_SHIPPING"
            else -> null
        }
    }
    fun presentation(d: Decision): com.jarvis.os.ui.cp07.Cp07SocialExpression {
        return when {
            d.kind == Kind.SECURITY -> com.jarvis.os.ui.cp07.Cp07SocialExpression.ATTENTIVE
            d.urgent -> com.jarvis.os.ui.cp07.Cp07SocialExpression.URGENT
            d.kind == Kind.COMPLAINT -> com.jarvis.os.ui.cp07.Cp07SocialExpression.CONCERNED
            d.relationship in setOf(Relationship.PARTNER, Relationship.FAMILY, Relationship.FRIEND) -> com.jarvis.os.ui.cp07.Cp07SocialExpression.WARM
            d.lead || d.relationship == Relationship.CUSTOMER || d.relationship == Relationship.SUPPLIER -> com.jarvis.os.ui.cp07.Cp07SocialExpression.ATTENTIVE
            else -> com.jarvis.os.ui.cp07.Cp07SocialExpression.NEUTRAL
        }
    }
    private fun norm(s: String): String = Normalizer.normalize(s.take(4096), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
        .replace(Regex("[أإآ]"), "ا").replace('ى','ي').replace('ة','ه')
        .replace(Regex("\\s+"), " ").trim()
    private fun match(s: String, pattern: String) = Regex(pattern).containsMatchIn(s)
    fun assess(text: String, group: Boolean = false, relation: Relationship = Relationship.DEFAULT, corrected: Kind? = null): Decision {
        val t = norm(text)
        val security = match(t, """\b(otp|verification code|security code|passcode|one.time password)\b|رمز (التحقق|تحقق|الدخول|التفعيل)|كود (التحقق|الدخول|التفعيل)""")
        val question = t.contains('?') || t.contains('؟') || match(t, """(?:^|\s)(كم|بكم|هل|وين|متي|عندكم|ممكن|how much|can you|do you|is there|what is|could you|can i|is it)(?:\s|$)""")
        // A customer's question about a discount is not an advertisement.
        val promotion = match(t, """عرض خاص|عرض حصري|لفتره محدوده|اطلب الان|تسوق الان|لا تفوت|اعلان ممول|عروضنا|\b(sale ends|limited time|shop now|buy now|unsubscribe|special offer|promo code)\b""")
        val discount = match(t, """خصم\s*\d|تخفيضات|\bdiscount\b""")
        val ad = promotion || (discount && !question)
        val urgent = !ad && match(t, """ضروري|عاجل|طوارئ|اتصل بي حالا|\b(urgent|emergency|asap)\b""")
        val want = match(t, """(?:^|\s)(ابغي|ابغا|ابغى|اريد|نريد|احتاج|نحتاج|اود|ودي|i want|we want|i need|we need|would like)(?:\s|$)""")
        val kind = when {
            security -> Kind.SECURITY
            corrected != null -> corrected // User-approved correction overrides heuristic ads; never overrides security.
            ad -> Kind.ADVERTISEMENT
            group -> Kind.GROUP
            match(t, """وصلت.*(مشكله|تالف|ناقص)|معطوب|ضمان|شكوي|\b(defective|refund|complaint|broken)\b""") -> Kind.COMPLAINT
            match(t, """(عرض السعر|عرض سعر|quotation|quote).*(مرفق|attached|updated|محدث)|(?:مرفق|attached).*(عرض|quotation|quote)""") -> Kind.QUOTATION
            match(t, """وين (طلبي|الطلبيه|الشحنه)|متي (توصل|وصل)|تتبع الشحنه|تم الشحن|وصلت البضاعه|\b(tracking number|order status|shipped|delivery status)\b""") -> Kind.FOLLOW_UP
            match(t, """فاتوره|حواله|تم الدفع|تم التحويل|\b(invoice|payment received|bank transfer)\b""") -> Kind.PAYMENT
            match(t, """(?:^|\s)(اكد الطلبيه|اكد الطلب|اريد شراء|نريد شراء|احجز لي|اريد احجز|place an order|confirm the order|i want to buy)(?:\s|$)""") -> Kind.PURCHASE
            want && match(t, """استيراد|من الصين|جمله|حاويه|\b(import|wholesale|cargo)\b""") -> Kind.IMPORT
            question && match(t, """بكم|سعر|تكلفه|قيمه|خصم|تخفيض|\b(price|cost|how much|discount)\b""") -> Kind.PRICE
            question && match(t, """توصيل|شحن|\b(delivery|shipping)\b""") -> Kind.SHIPPING
            question && match(t, """متوفر|موجود|توفر|\b(available|in stock|availability)\b""") -> Kind.AVAILABILITY
            match(t, """^(السلام عليكم|وعليكم السلام|صباح الخير|مساء الخير|شكرا|يعطيكم العافيه|الله يعطيكم العافيه|thanks|thank you|good morning)([ !.!،,]*)$""") -> Kind.GREETING
            match(t, """^(صوره|فيديو|رساله صوتيه|مستند|photo|video|voice message|document)$""") -> Kind.MEDIA
            urgent || match(t, """طمني|وينك|كيف حالك|اتصل بي|احبك|\b(call me|how are you)\b""") -> Kind.PERSONAL
            else -> Kind.UNKNOWN
        }
        val base = when(kind) {
            Kind.ADVERTISEMENT -> 5
            Kind.GROUP, Kind.GREETING -> 20
            Kind.SECURITY -> 65
            Kind.COMPLAINT, Kind.PURCHASE -> 75
            Kind.PRICE, Kind.SHIPPING, Kind.AVAILABILITY, Kind.IMPORT, Kind.QUOTATION, Kind.FOLLOW_UP, Kind.PAYMENT -> 55
            else -> 35
        }
        // Ads cannot become buying requests through relationship or a product keyword.
        val score = if (relation == Relationship.MUTED) 0 else if(kind == Kind.ADVERTISEMENT) base
            else (base + relation.priority + if(urgent) 35 else 0).coerceIn(0,100)
        return Decision(kind, score, urgent, if(corrected != null && !security) "user correction" else "local rules", relation)
    }
}
