package com.jarvis.os.ui.cp07
import org.junit.Assert.*
import org.junit.Test

class Cp08TransitionPathTest {
    private val a = CoreScreenAnchor(100f,800f,200f,200f)
    private val b = CoreScreenAnchor(300f,80f,100f,40f)
    private fun path(v: Float = 0f) = Cp08TransitionPath(a,b,v,0f,420L,7L)
    @Test fun endpoints() {
        assertEquals(a,path().sample(0,true,7)!!.anchor)
        assertEquals(b,path().sample(420,true,7)!!.anchor)
        assertTrue(path().sample(500,true,7)!!.finished)
    }
    @Test fun interpolatesSize() {
        val f = path().sample(210,true,7)!!.anchor
        assertEquals(150f,f.width,0.001f)
        assertEquals(120f,f.height,0.001f)
    }
    @Test fun momentumChangesPath() {
        assertTrue(path(100f).sample(100,true,7)!!.anchor.centerX > path().sample(100,true,7)!!.anchor.centerX)
    }
    @Test fun safetyCancels() {
        assertNull(path().sample(100,false,7))
        assertNull(path().sample(100,true,8))
    }
    @Test fun negativeTimeClamps() {
        assertEquals(a,path().sample(-100,true,7)!!.anchor)
    }
}
