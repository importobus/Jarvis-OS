package com.jarvis.os.ui.cp07

import org.junit.Assert.*
import org.junit.Test

class Cp08FrameMetricsTest {
    @Test fun countsOnlySuccessfulSwapsAndBoundsSamples() {
        val m = Cp08FrameMetrics(4)
        repeat(10) { i -> m.record(i*20_000_000L,i*20_000_000L+3_000_000L,true) }
        m.record(300_000_000,301_000_000,false)
        val s = m.snapshot()
        assertEquals(10L,s.swaps)
        assertEquals(1L,s.failures)
        assertEquals(4,s.samples)
        assertEquals(50.0,s.fps,.001)
        assertEquals(3.0,s.p95SwapMs,.001)
    }
    @Test fun resumeDoesNotCountSleepAsAFrameInterval() {
        val m = Cp08FrameMetrics()
        m.record(0,2_000_000,true)
        m.record(16_000_000,18_000_000,true)
        m.resetCadence()
        m.record(10_000_000_000,10_002_000_000,true)
        assertEquals(0.0,m.snapshot().fps,.001)
        m.record(10_016_000_000,10_018_000_000,true)
        assertEquals(62.5,m.snapshot().fps,.001)
    }
}
