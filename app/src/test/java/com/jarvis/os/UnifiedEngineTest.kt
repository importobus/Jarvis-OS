package com.jarvis.os
import org.junit.Test
import org.junit.Assert.*

class UnifiedEngineTest {
    @Test fun writeRequiresApproval(){
        val m=LocalRunMachine{1L}
        val r=m.create(LocalTool.SAVE)!!
        assertEquals(LocalRunState.WAITING_APPROVAL,r.state)
        assertFalse(m.start(r.id,false))
        assertNull(m.finish(r.id,true))
        assertTrue(m.start(r.id,true))
        assertNull(m.cancel(r.id))
        assertEquals(LocalRunState.COMPLETED,m.finish(r.id,true)!!.state)
    }
    @Test fun rejectsDuplicateRuns(){
        val m=LocalRunMachine()
        val a=m.create(LocalTool.SEARCH)!!
        assertNull(m.create(LocalTool.SEARCH))
        assertTrue(m.start(a.id,false))
        assertFalse(m.start(a.id,false))
        assertNull(m.create(LocalTool.COMPARE))
    }
    @Test fun staleResultCannotCompleteNewRun(){
        val m=LocalRunMachine()
        val a=m.create(LocalTool.QWEN)!!
        m.start(a.id,false)
        assertEquals(LocalRunState.CANCELLED,m.cancel(a.id)!!.state)
        val b=m.create(LocalTool.SKILLS)!!
        m.start(b.id,false)
        assertNull(m.finish(a.id,true))
        assertEquals(b.id,m.current()!!.id)
        assertEquals(LocalRunState.FAILED,m.finish(b.id,false)!!.state)
    }
    @Test fun cancelledApprovalCannotExecute(){
        val m=LocalRunMachine()
        val a=m.create(LocalTool.SAVE)!!
        m.cancel(a.id)
        assertFalse(m.start(a.id,true))
    }
    @Test fun stalePendingHistoryReconcilesOnlyMatchingTerminalRun(){
        val stored=LocalRun("a",LocalTool.SAVE,LocalRunState.EXECUTING,10L)
        val completed=stored.copy(state=LocalRunState.COMPLETED,finished=12L)
        assertEquals(completed,RunRecoveryPolicy.reconcile(stored,completed,99L))
        val cancelled=stored.copy(state=LocalRunState.CANCELLED,finished=13L)
        assertEquals(cancelled,RunRecoveryPolicy.reconcile(stored,cancelled,99L))
        val expected=stored.copy(state=LocalRunState.INTERRUPTED,finished=99L)
        assertEquals(expected,RunRecoveryPolicy.reconcile(stored,null,99L))
        assertEquals(expected,RunRecoveryPolicy.reconcile(stored,completed.copy(id="b"),99L))
        assertEquals(expected,RunRecoveryPolicy.reconcile(stored,completed.copy(tool=LocalTool.SEARCH),99L))
        assertEquals(completed,RunRecoveryPolicy.reconcile(completed,stored,99L))
        assertEquals(stored,RunRecoveryPolicy.reconcile(stored,stored,99L))
    }
    @Test fun validation(){
        assertFalse(LocalToolPolicy.valid(LocalTool.SEARCH," "))
        assertFalse(LocalToolPolicy.valid(LocalTool.SAVE,"a".repeat(8001)))
        assertFalse(LocalToolPolicy.valid(LocalTool.COMPARE,"a",""))
        assertTrue(LocalToolPolicy.valid(LocalTool.SKILLS,""))
        assertTrue(LocalToolPolicy.valid(LocalTool.QWEN,"سؤال"))
    }
    @Test fun comparison(){assertTrue(LocalToolPolicy.comparison("مشترك\nقديمة","مشترك\nجديدة").contains("B only"))}
    @Test fun onlyHttps(){
        assertEquals("https://example.org/a?q=x",ResearchUrlPolicy.parse("https://example.org/a?q=x"))
        listOf("file:///etc/passwd","javascript:alert(1)","intent://x","http://example.org","https://user:pw@example.org","https://", "https://a.com\\evil","https://a.com/a b").forEach{assertNull(it,ResearchUrlPolicy.parse(it))}
    }
    @Test fun exactUniqueSelection(){
        assertEquals(2 to 6,SelectionPolicy.range("A قرار Z","قرار"))
        assertNull(SelectionPolicy.range("abc abc","abc"))
        assertNull(SelectionPolicy.range("test",""))
        assertNull(SelectionPolicy.range("test","TEST"))
        assertNull(SelectionPolicy.range("aaaa","aa"))
    }
    @Test fun unicodeSelection(){
        assertEquals(1 to 3,SelectionPolicy.range("x😀y","😀"))
        assertNull(SelectionPolicy.range("x😀y","\uD83D"))
        assertNull(SelectionPolicy.range("x😀y","\uDE00"))
    }
    @Test fun learningOptInPolicy(){
        assertNull(LearningPolicy.recommend(mapOf(LocalTool.SEARCH to ToolRating(1,0))))
        assertEquals(LocalTool.COMPARE,LearningPolicy.recommend(mapOf(LocalTool.SEARCH to ToolRating(4,4),LocalTool.COMPARE to ToolRating(2,0))))
    }
    @Test fun recallRank(){
        val a=RecallCandidate(1,"سعر العبوة 10","decision",1)
        val b=RecallCandidate(2,"سعر العبوة 12","decision",2)
        val c=RecallCandidate(3,"الشحن فقط","other",3)
        assertEquals(listOf(2L,1L),RecallPolicy.rank("سعر العبوة",listOf(a,b,b,c)).map{it.id})
        assertTrue(RecallPolicy.rank("x",listOf(a)).isEmpty())
    }
    @Test fun hybridStrategy(){
        assertTrue(HybridTapPolicy.preferGesture("com.alibaba.intl.android.apps.poseidon",emptyList()))
        assertTrue(HybridTapPolicy.preferGesture("com.google.android.apps.bard",listOf("android.webkit.WebView")))
        assertTrue(HybridTapPolicy.preferGesture("other",listOf("io.flutter.view.FlutterView")))
        assertFalse(HybridTapPolicy.preferGesture("com.android.settings",listOf("android.widget.Button")))
    }
    @Test fun selectionDoesNotSplitSurrogates(){
        assertEquals("😀", WorkspacePolicy.excerpt("x😀y",2,3))
        assertEquals("😀", WorkspacePolicy.excerpt("x😀y",1,2))
    }
    @Test fun aliasNamesCannotBeCommands(){
        assertEquals("my search",AliasPolicy.key("  MY   Search "))
        assertEquals("بحث سريع",AliasPolicy.key("بحث سريع"))
        assertNull(AliasPolicy.key("send: x; y"))
        assertNull(AliasPolicy.key("https://example.com"))
        assertNull(AliasPolicy.key("a"))
    }
    @Test fun uniqueAllSurfaces(){
        assertEquals((1..32).toList(),HubCatalog.items.map{it.id})
        assertEquals(32,HubCatalog.search("",null).size)
        assertTrue(HubCatalog.search("browser",null).any{it.id==10})
        assertEquals(listOf(20),HubCatalog.search("البحث الشامل",null).map{it.id})
        assertTrue(HubCatalog.search("zzz",null).isEmpty())
    }
}
