package com.jarvis.os

import org.junit.Test
import org.junit.Assert.*

class WorkspacePolicyTest {
    @Test fun reversedSelection() = assertEquals("قرار", WorkspacePolicy.excerpt("A قرار Z",6,2))
    @Test fun cursorKeepsBody() = assertEquals("ABC",WorkspacePolicy.excerpt(" ABC ",2,2))
    @Test fun staleIndices() = assertEquals("A",WorkspacePolicy.excerpt("A",-1,8))
    @Test fun differencesPreserveOrder() = assertEquals(listOf(listOf("١"),listOf("b","a"),listOf("B")),
        WorkspacePolicy.compare("b\na\nb\n ١ ","١\nB"))
    @Test fun narrowWindow() = assertNull(WorkspacePolicy.swipe(100,100,130,600,true,false))
    @Test fun splitWindow() {
        for(h in listOf(true,false)) for(r in listOf(true,false)) {
            val (x,y,u,v) = WorkspacePolicy.swipe(540,90,1080,1000,h,r)!!
            assertTrue(x in 541f..1079f && u in 541f..1079f && y in 91f..999f && v in 91f..999f)
            assertEquals(r,if(h) x<u else y<v)
            assertTrue(if(h) y==v else x==u)
        }
    }
    @Test fun rejectOffscreen() = assertNull(WorkspacePolicy.swipe(-50,0,300,200,false,false))
    @Test fun outcomes() {
        V3TaskContract.Outcome.entries.forEach {
            assertEquals(it == V3TaskContract.Outcome.VERIFIED,V3TaskContract.terminal(it)==V3TaskContract.State.COMPLETED)
        }
    }
    @Test fun approval() {
        V3TaskContract.Mode.entries.forEach { assertFalse(V3TaskContract.canExecute(it,true,false)) }
    }
}
