package com.jarvis.os.ui.cp07

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.os.EmergencyLatch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Cp08DeviceSafetyTest {
    @Test fun emergencyRevokesTrajectoryOnAndroidMainThread() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertSame(Looper.getMainLooper(), Looper.myLooper())
            val wasStopped = EmergencyLatch.isStopped()
            try {
                EmergencyLatch.resume()
                val epoch = SharedCoreContinuity.safetyEpoch()
                val a = CoreScreenAnchor(100f, 800f, 200f, 200f)
                val b = CoreScreenAnchor(300f, 80f, 100f, 40f)
                val path = Cp08TransitionPath(a, b, epoch = epoch)
                assertNotNull(path.sample(80, true, epoch))
                EmergencyLatch.stop()
                assertTrue(SharedCoreContinuity.safetyEpoch() > epoch)
                assertNull(path.sample(80, true, SharedCoreContinuity.safetyEpoch()))
                EmergencyLatch.resume()
                assertNull(path.sample(80, true, SharedCoreContinuity.safetyEpoch()))
            } finally {
                if (wasStopped) EmergencyLatch.stop() else EmergencyLatch.resume()
            }
        }
    }

    @Test fun cancellationWithoutActiveWindowIsIdempotent() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            Cp08TravelOverlay.cancelAll("instrumentation cleanup")
            Cp08TravelOverlay.cancelAll("instrumentation cleanup")
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }
}
