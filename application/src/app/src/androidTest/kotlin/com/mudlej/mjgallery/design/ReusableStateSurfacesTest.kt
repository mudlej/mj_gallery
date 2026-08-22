package com.mudlej.mjgallery.design

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReusableStateSurfacesTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun loadingStateExposesProgressAndCancelAction() {
        val cancelled = AtomicBoolean(false)
        compose.setContent {
            MjGalleryTheme {
                MjLoadingState(status = "Indexing reviewed media", progress = 0.4f, onCancel = { cancelled.set(true) })
            }
        }

        compose.onNode(androidx.compose.ui.test.isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Indexing reviewed media").assertIsDisplayed()
        compose.onNode(hasProgress(0.4f)).assertRangeInfoEquals(ProgressBarRangeInfo(0.4f, 0f..1f, 0))
        compose.onNode(hasClickAction()).performClick()
        assertTrue(cancelled.get())
    }

    @Test
    fun emptyStateExposesIndependentMessageAndAction() {
        val acted = AtomicBoolean(false)
        compose.setContent {
            MjGalleryTheme {
                MjEmptyState("Nothing here", "The filtered collection is empty", actionLabel = "Reset filter", onAction = { acted.set(true) })
            }
        }

        compose.onNodeWithText("Nothing here").assertIsDisplayed()
        compose.onNodeWithText("The filtered collection is empty").assertIsDisplayed()
        compose.onNodeWithText("Reset filter").performClick()
        assertTrue(acted.get())
    }

    @Test
    fun permissionStateRequestsItsTypedScope() {
        val requested = AtomicBoolean(false)
        compose.setContent {
            MjGalleryTheme {
                MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, onRequestAccess = { requested.set(true) })
            }
        }

        compose.onNode(androidx.compose.ui.test.isHeading()).assertIsDisplayed()
        compose.onNode(hasClickAction()).performClick()
        assertTrue(requested.get())
    }

    @Test
    fun errorStateRetriesWithoutAProductionFakeRoot() {
        val retried = AtomicBoolean(false)
        compose.setContent {
            MjGalleryTheme {
                MjErrorState("Database could not be opened", onRetry = { retried.set(true) })
            }
        }

        compose.onNode(androidx.compose.ui.test.isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Database could not be opened").assertIsDisplayed()
        compose.onNode(hasClickAction()).performClick()
        assertTrue(retried.get())
    }

    private fun hasProgress(value: Float) = androidx.compose.ui.test.SemanticsMatcher.expectValue(
        androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
        ProgressBarRangeInfo(value, 0f..1f, 0),
    )
}
