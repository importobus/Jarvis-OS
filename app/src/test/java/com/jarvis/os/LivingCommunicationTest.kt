package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test
import com.jarvis.os.ui.cp07.Cp07EyeMotion
import com.jarvis.os.ui.cp07.Cp07SystemState

class LivingCommunicationTest {
    @Test fun adsAreNotLeadsEvenWithProductWords() {
        for(s in listOf("عرض خاص! عطر عود وشحن مجاني اطلب الآن", "خصم 50% على كل الكراتين",
            "Limited time discount on shipping", "Special offer: perfume price today")) {
            val d=CommunicationIntelligence.assess(s)
            assertEquals(s,CommunicationIntelligence.Kind.ADVERTISEMENT,d.kind)
            assertFalse(s,d.lead);assertTrue(d.silent);assertNull(WaCommerceController.scoreBuyingIntent(s))
        }
    }
    @Test fun distinguishBusinessStages() {
        val cases=mapOf("كم سعر مكينة الآيس كريم مع الشحن؟" to CommunicationIntelligence.Kind.PRICE,
            "أبغى استيراد جملة من الصين" to CommunicationIntelligence.Kind.IMPORT,
            "عندكم توصيل صنعاء؟" to CommunicationIntelligence.Kind.SHIPPING,
            "وصلت البضاعة لكن فيها مشكلة" to CommunicationIntelligence.Kind.COMPLAINT,
            "Please find the updated quotation attached" to CommunicationIntelligence.Kind.QUOTATION,
            "وين الشحنة" to CommunicationIntelligence.Kind.FOLLOW_UP,
            "تم الدفع" to CommunicationIntelligence.Kind.PAYMENT,
            "شكرًا" to CommunicationIntelligence.Kind.GREETING,
            "عطر عود الصين" to CommunicationIntelligence.Kind.UNKNOWN,
            "أكد الطلبية 48 كرتون" to CommunicationIntelligence.Kind.PURCHASE)
        cases.forEach { (s,k)-> assertEquals(s,k,CommunicationIntelligence.assess(s).kind) }
    }
    @Test fun relationshipPriorityAndSecurityAreIndependent() {
        val ordinary=CommunicationIntelligence.assess("وينك؟ طمني عليك")
        val partner=CommunicationIntelligence.assess("وينك؟ طمني عليك",relation=CommunicationIntelligence.Relationship.PARTNER)
        assertTrue(partner.score>ordinary.score);assertFalse(partner.lead)
        assertTrue(CommunicationIntelligence.assess("اتصل بي ضروري",relation=CommunicationIntelligence.Relationship.FAMILY).score>=80)
        assertTrue(CommunicationIntelligence.assess("اتصل بي ضروري",relation=CommunicationIntelligence.Relationship.MUTED).silent)
        assertEquals(CommunicationIntelligence.Kind.SECURITY,CommunicationIntelligence.assess("رمز التحقق 123456",corrected=CommunicationIntelligence.Kind.PURCHASE).kind)
    }
    @Test fun actualRouterNoBrandOnlyLeadAndAccountDedup() {
        AppAwareIslandRouter.clearDedupCacheForTesting()
        val pkg=AppAwareIslandRouter.PKG_WA_BUSINESS
        val a=AppAwareIslandRouter.evaluateNotification(pkg,"A","عطر عود من الصين",1000,false,true,"primary")
        assertNotNull(a);assertFalse(a!!.isBuyingLead);assertNull(a.detectedBrand)
        assertNull(AppAwareIslandRouter.evaluateNotification(pkg,"A","عطر عود من الصين",1001,false,true,"primary"))
        assertNotNull(AppAwareIslandRouter.evaluateNotification(pkg,"A","عطر عود من الصين",1001,false,true,"twin"))
        assertNull(AppAwareIslandRouter.evaluateNotification(pkg,"A","خصم 50% على عطر عود",1002,false))
    }
    @Test fun genericChannelOptInAndCallGuard() {
        AppAwareIslandRouter.clearDedupCacheForTesting()
        assertNull(AppAwareIslandRouter.evaluateNotification("org.telegram.messenger","A","Hello",2000,false))
        assertEquals(AppAwareIslandRouter.Channel.GENERIC_MESSAGE,AppAwareIslandRouter.evaluateNotification("org.telegram.messenger","A","Hello",2000,false,allowGeneric=true)?.channel)
        assertNull(AppAwareIslandRouter.evaluateNotification("org.telegram.messenger","A","Urgent",2001,true,allowGeneric=true))
    }
    @Test fun upgradeRequiresSamePackageAndAllSignersAndHigherVersion() {
        val s=setOf("a","b")
        assertNull(UpdateCompatibility.validate("p","p",1,2,s,s))
        assertNotNull(UpdateCompatibility.validate("p","p",2,2,s,s))
        assertNotNull(UpdateCompatibility.validate("p","q",1,2,s,s))
        assertNotNull(UpdateCompatibility.validate("p","p",1,2,s,setOf("a")))
        assertNotNull(UpdateCompatibility.validate("p","p",1,2,emptySet(),emptySet()))
    }
    @Test fun eyePoseConvergesAndGuardsInvalidInputs() {
        val engine=Cp07EyeMotion()
        var pose=engine.step(Cp07SystemState.IDLE,0f,0f,0f,.016f,0f,0f,0f)
        repeat(60){pose=engine.step(Cp07SystemState.LISTENING,1f,1f,0f,.016f,1f,0f,0f)}
        assertTrue(pose.height>1f);assertTrue(pose.x>0f)
        pose=engine.step(Cp07SystemState.THINKING,Float.NaN,Float.NaN,0f,.016f,1f,1f,2f)
        assertEquals(0f,pose.visibility,0f);assertTrue(pose.height.isFinite())
    }
    @Test fun socialExpressionAndGazeStayScoped() {
        val warm=CommunicationIntelligence.presentation(CommunicationIntelligence.assess("وينك؟",relation=CommunicationIntelligence.Relationship.PARTNER))
        val urgent=CommunicationIntelligence.presentation(CommunicationIntelligence.assess("اتصل بي ضروري"))
        val customer=CommunicationIntelligence.presentation(CommunicationIntelligence.assess("كم السعر؟",relation=CommunicationIntelligence.Relationship.CUSTOMER))
        assertEquals(com.jarvis.os.ui.cp07.Cp07SocialExpression.WARM,warm)
        assertEquals(com.jarvis.os.ui.cp07.Cp07SocialExpression.URGENT,urgent)
        assertEquals(com.jarvis.os.ui.cp07.Cp07SocialExpression.ATTENTIVE,customer)
        val eyes=Cp07EyeMotion()
        var pose=Cp07EyeMotion.Pose()
        repeat(60){pose=eyes.step(Cp07SystemState.IDLE,0f,0f,0f,.016f,1f,0f,0f,warm,1f,-1f)}
        assertTrue(pose.height < .9f);assertTrue(pose.x > .1f);assertTrue(pose.y < 0f)
        repeat(60){pose=eyes.step(Cp07SystemState.IDLE,0f,0f,0f,.016f,1f,0f,0f)}
        assertEquals(0f,pose.x,.01f);assertEquals(1f,pose.height,.01f)
    }
    @Test fun discountQuestionsAreNotMarketing() {
        listOf("هل يوجد خصم 20 بالمئة؟", "ممكن خصم؟", "Can I get a discount?", "Do you offer a discount?").forEach {
            assertEquals(it,CommunicationIntelligence.Kind.PRICE,CommunicationIntelligence.assess(it).kind)
        }
        listOf("خصم 20% على منتجاتنا", "Limited time discount!", "Special offer: discount 20%").forEach {
            assertEquals(it,CommunicationIntelligence.Kind.ADVERTISEMENT,CommunicationIntelligence.assess(it).kind)
        }
    }
    @Test fun securityPreviewNeverIncludesCodeEvenInTitle() {
        AppAwareIslandRouter.clearDedupCacheForTesting()
        val channels=listOf(AppAwareIslandRouter.PKG_WA_BUSINESS,AppAwareIslandRouter.PKG_WA_PERSONAL,
            AppAwareIslandRouter.PKG_INSTAGRAM,"org.telegram.messenger","com.google.android.apps.messaging")
        channels.forEachIndexed { i,pkg ->
            val item=AppAwareIslandRouter.evaluateNotification(pkg,"Verification code 123456","Your OTP is 123456",7000L+i,false,allowGeneric=true)
            assertNotNull(pkg,item)
            assertFalse(pkg,(item!!.title+" "+item.subtitle).contains("123456"))
            assertFalse(item.isBuyingLead)
        }
    }
    @Test fun javaHashCollisionDoesNotSuppressDistinctMessages() {
        AppAwareIslandRouter.clearDedupCacheForTesting()
        assertEquals("Aa".hashCode(),"BB".hashCode())
        val pkg=AppAwareIslandRouter.PKG_WA_BUSINESS
        assertNotNull(AppAwareIslandRouter.evaluateNotification(pkg,"Client","Aa",9000L,false))
        assertNotNull(AppAwareIslandRouter.evaluateNotification(pkg,"Client","BB",9001L,false))
        assertNull(AppAwareIslandRouter.evaluateNotification(pkg,"Client","Aa",9002L,false))
    }
    @Test fun otpRequiresVerificationCueNotJustBankName() {
        assertNull(AppAwareIslandRouter.extractOtpCode("Bank statement", "Invoice 20261227 paid"))
        assertNull(AppAwareIslandRouter.extractOtpCode("البنك", "رقم الفاتورة 123456"))
        assertEquals("123456", AppAwareIslandRouter.extractOtpCode("Verification code", "123456"))
        assertEquals("123456", AppAwareIslandRouter.extractOtpCode("رمز التحقق", "١٢٣٤٥٦"))
    }

}
