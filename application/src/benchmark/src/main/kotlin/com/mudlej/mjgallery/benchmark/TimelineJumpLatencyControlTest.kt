package com.mudlej.mjgallery.benchmark

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@TimelinePerformanceControl
@RunWith(AndroidJUnit4::class)
class TimelineJumpLatencyControlTest {
    private val fixture = TimelinePerformanceControllerFixture()

    @After
    fun restoreDeviceState() {
        fixture.close()
    }

    @Test
    fun deepTimelineJumpsMeetDevelopmentHardLimits() {
        fixture.runLatencyControl()
    }
}
