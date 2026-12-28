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

    @Test fun rapidRetargetStartsAtExactCurrentAnchorAndStopsAtRest() {
        val mid = path(100f).sample(150,true,7)!!
        val reverse = Cp08TransitionPath(mid.anchor,a,mid.velocityX,mid.velocityY,420L,7L)
        assertEquals(mid.anchor,reverse.sample(0,true,7)!!.anchor)
        val end = reverse.sample(420,true,7)!!
        assertEquals(a.centerX,end.anchor.centerX,.001f)
        assertEquals(a.centerY,end.anchor.centerY,.001f)
        assertEquals(0f,end.velocityX,.001f)
        assertEquals(0f,end.velocityY,.001f)
    }

    @Test fun extremeFiniteMomentumRemainsFinite() {
        val f = Cp08TransitionPath(a,b,Float.MAX_VALUE,-Float.MAX_VALUE,420L,7L).sample(120,true,7)!!
        assertTrue(f.anchor.isValid())
        assertTrue(f.velocityX.isFinite() && f.velocityY.isFinite())
    }

    @Test fun repeatedRetargetsKeepValidGeometryAndRejectStaleEpochs() {
        var anchor = a
        var vx = 0f
        var vy = 0f
        repeat(100) { i ->
            val epoch = i.toLong() + 10L
            val target = if (i % 2 == 0) b else a
            val p = Cp08TransitionPath(anchor,target,vx,vy,420L,epoch)
            assertEquals(anchor,p.sample(0,true,epoch)!!.anchor)
            assertNull(p.sample(80,true,epoch-1))
            assertNull(p.sample(80,false,epoch))
            val frame = p.sample(80,true,epoch)!!
            assertTrue(frame.anchor.isValid())
            assertTrue(frame.velocityX.isFinite() && frame.velocityY.isFinite())
            anchor = frame.anchor
            vx = frame.velocityX
            vy = frame.velocityY
        }
    }

    @Test fun cachedCoefficientsMatchOriginalTrajectory() {
        val p = path(100f)
        for (ms in 0L..420L) {
            val t = (ms.toDouble()/420L).toFloat()
            val q = t*t*(3f-2f*t)
            val carry = t*(1f-t)*(1f-t)
            val f = p.sample(ms,true,7)!!
            assertEquals(100f+200f*q+42f*carry,f.anchor.centerX,.001f)
            assertEquals(800f-720f*q,f.anchor.centerY,.001f)
        }
    }
}
