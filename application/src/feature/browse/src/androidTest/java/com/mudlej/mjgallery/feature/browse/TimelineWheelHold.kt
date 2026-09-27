package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.test.junit4.ComposeTestRule

internal fun ComposeTestRule.holdOnWheel() {
    mainClock.advanceTimeBy(TimelineWheelHoldMillis + 32)
    waitForIdle()
}
