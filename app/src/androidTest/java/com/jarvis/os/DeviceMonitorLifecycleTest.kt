package com.jarvis.os

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceMonitorLifecycleTest {
    @Test fun balancedReferencesPreserveExistingOwners() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val monitor = DeviceContextMonitor
            val baseline = monitor.activeReferenceCount()
            var acquired = 0
            try {
                repeat(2) {
                    monitor.start(instrumentation.targetContext)
                    acquired++
                }
                assertEquals(baseline + 2, monitor.activeReferenceCount())
                monitor.stop()
                acquired--
                assertEquals(baseline + 1, monitor.activeReferenceCount())
            } finally {
                repeat(acquired) { monitor.stop() }
            }
            assertEquals(baseline, monitor.activeReferenceCount())
            if (baseline == 0) {
                monitor.stop()
                assertEquals(0, monitor.activeReferenceCount())
            }
        }
    }
}
