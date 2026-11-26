package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.show
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessageLengthTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aShortMessageLeavesAfterThreeSeconds() = check(MessageLength.SHORT, 3_000, action = false)

    @Test fun aMediumMessageLeavesAfterFiveSeconds() = check(MessageLength.MEDIUM, 5_000, action = false)

    @Test fun aLongMessageWithAnActionLeavesAfterEightSeconds() = check(MessageLength.LONG, 8_000, action = true)

    private fun check(length: MessageLength, millis: Long, action: Boolean) {
        val text = "Message ${length.name}"
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MjGalleryTheme {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { snackbar.show(text, length, actionLabel = if (action) "Undo" else null, withDismissAction = action) }
                Box(Modifier.fillMaxSize()) { MjSnackbarHost(snackbar) }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(millis - 1_000)
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_500)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(2_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }
}
