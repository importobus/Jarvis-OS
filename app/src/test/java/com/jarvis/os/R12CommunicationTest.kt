package com.jarvis.os
import org.junit.Test
import org.junit.Assert.*

class R12CommunicationTest {
    @Test fun personalChannelOffByDefaultAndIndependent(){
        val d=FeatureFlagsSnapshot()
        assertFalse(d.isChannelEnabled(AppAwareIslandRouter.Channel.WHATSAPP_PERSONAL))
        assertTrue(d.copy(capsuleWaPersonal=true,capsuleWaBusinessLeads=false).isChannelEnabled(AppAwareIslandRouter.Channel.WHATSAPP_PERSONAL))
        assertFalse(d.copy(capsuleWaPersonal=true,dynamicIslandMaster=false).isChannelEnabled(AppAwareIslandRouter.Channel.WHATSAPP_PERSONAL))
    }
    @Test fun personalNeverClassifiesLeadOrExposesText(){
        AppAwareIslandRouter.clearDedupCacheForTesting()
        val p=AppAwareIslandRouter.PKG_WA_PERSONAL
        val r=AppAwareIslandRouter.evaluateNotification(p,"Name","أريد شراء عطر",1234,false,true)!!
        assertEquals(AppAwareIslandRouter.Channel.WHATSAPP_PERSONAL,r.channel)
        assertFalse(r.isBuyingLead);assertNull(r.detectedBrand)
        assertFalse(r.subtitle.contains("عطر"))
        assertNull(AppAwareIslandRouter.evaluateNotification(p,"Name","أريد شراء عطر",1235,false,true))
        assertNull(AppAwareIslandRouter.evaluateNotification(p,"Name","Other",1235,false,false))
        assertNull(AppAwareIslandRouter.evaluateNotification(p,"Name","Other",1235,true,true))
    }
}
