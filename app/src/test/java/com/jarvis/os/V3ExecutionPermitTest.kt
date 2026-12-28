package com.jarvis.os

import org.junit.Assert.*
import org.junit.Test

class V3ExecutionPermitTest {
    @Test fun queuedRunRequiresOriginalLeaseAndEpoch() {
        assertTrue(V3TaskContract.executionPermit(10, 10, false, 7, 7))
        assertFalse(V3TaskContract.executionPermit(10, 10, true, 7, 7))
        assertFalse(V3TaskContract.executionPermit(10, 11, false, 7, 7))
        assertFalse(V3TaskContract.executionPermit(10, 10, false, 7, 8))
        assertFalse(V3TaskContract.executionPermit(10, 10, false, 7, null))
    }
}
