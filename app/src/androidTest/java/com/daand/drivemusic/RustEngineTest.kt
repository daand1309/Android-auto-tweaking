package com.daand.drivemusic

import org.junit.Assert.assertNotNull
import org.junit.Test

class RustEngineTest {
    @Test fun theEngineLoadsOnADevice() = assertNotNull(RustEngine.state, RustEngine.version)
}
