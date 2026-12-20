package com.mudlej.mjgallery.design

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
    fun loadingStateWithoutATitleShowsOnlyItsStatus() {
        val loadingTitle = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(com.mudlej.mjgallery.design.R.string.design_loading_title)
        compose.setContent {
            MjGalleryTheme {
                MjLoadingState(status = "Loading settings", progress = 0.4f, title = null)
            }
        }

        compose.onNodeWithText("Loading settings").assertIsDisplayed()
        compose.onNodeWithText(loadingTitle).assertDoesNotExist()
        compose.onNode(androidx.compose.ui.test.isHeading()).assertDoesNotExist()
    }

    @Test
    fun indeterminateLoadingStateRevealsAfterItsDelay() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MjGalleryTheme {
                MjLoadingState(status = "Indexing reviewed media")
            }
        }

        compose.onNodeWithText("Indexing reviewed media").assertDoesNotExist()
        compose.onNode(androidx.compose.ui.test.isHeading()).assertDoesNotExist()
        compose.mainClock.advanceTimeBy(399)
        compose.onNodeWithText("Indexing reviewed media").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(2)

        compose.onNode(androidx.compose.ui.test.isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Indexing reviewed media").assertIsDisplayed()
        compose.onNode(androidx.compose.ui.test.SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
            ProgressBarRangeInfo.Indeterminate,
        )).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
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
        val scope = mutableStateOf(MjPermissionScope.IMAGES)
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val messages = mapOf(
            MjPermissionScope.IMAGES to resources.getString(com.mudlej.mjgallery.design.R.string.design_permission_images),
            MjPermissionScope.VIDEOS to resources.getString(com.mudlej.mjgallery.design.R.string.design_permission_videos),
            MjPermissionScope.IMAGES_AND_VIDEOS to resources.getString(com.mudlej.mjgallery.design.R.string.design_permission_both),
        )
        compose.setContent {
            MjGalleryTheme {
                MjPermissionState(scope.value, onRequestAccess = { requested.set(true) })
            }
        }

        messages.forEach { (kind, message) ->
            compose.runOnIdle { scope.value = kind }
            compose.onNodeWithText(message).assertIsDisplayed()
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
