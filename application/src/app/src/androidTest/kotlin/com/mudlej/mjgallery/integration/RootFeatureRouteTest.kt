package com.mudlej.mjgallery.integration

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import com.mudlej.mjgallery.feature.memories.R as MemoriesR
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootFeatureRouteTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun everyRootShowsItsTitleAndPermissionCtaDispatchesToTheAppCallback() {
        val destination = mutableStateOf(RootDestination.TIMELINE)
        val requests = AtomicInteger()
        val settingsRequests = AtomicInteger()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val titleResources = mapOf(
            RootDestination.TIMELINE to BrowseR.string.browse_title_timeline,
            RootDestination.ALBUMS to BrowseR.string.browse_title_albums,
            RootDestination.FOLDERS to BrowseR.string.browse_title_folders,
            RootDestination.MEMORIES to MemoriesR.string.memories_title,
            RootDestination.TRASH to BrowseR.string.browse_title_trash,
        )
        compose.setContent {
            MjGalleryTheme {
                RootFeatureRoute(
                    destination.value,
                    mediaAccessAvailable = false,
                    onRequestMediaAccess = { requests.incrementAndGet() },
                    onOpenSettings = { settingsRequests.incrementAndGet() },
                )
            }
        }

        titleResources.forEach { (root, titleResource) ->
            compose.runOnIdle { destination.value = root }
            compose.onNodeWithText(context.getString(titleResource)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(DesignR.string.design_permission_action)).performClick()
            compose.onNodeWithContentDescription(context.getString(DesignR.string.design_settings)).performClick()
        }
        assertEquals(titleResources.size, requests.get())
        assertEquals(titleResources.size, settingsRequests.get())
    }

    @Test
    fun grantedAccessShowsRootChromeWithoutFabricatingAStageOneLibraryOutcome() {
        val destination = mutableStateOf(RootDestination.TIMELINE)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val titleResources = mapOf(
            RootDestination.TIMELINE to BrowseR.string.browse_title_timeline,
            RootDestination.ALBUMS to BrowseR.string.browse_title_albums,
            RootDestination.FOLDERS to BrowseR.string.browse_title_folders,
            RootDestination.MEMORIES to MemoriesR.string.memories_title,
            RootDestination.TRASH to BrowseR.string.browse_title_trash,
        )
        compose.setContent {
            MjGalleryTheme {
                RootFeatureRoute(
                    destination.value,
                    mediaAccessAvailable = true,
                    onRequestMediaAccess = {},
                    onOpenSettings = {},
                )
            }
        }

        titleResources.forEach { (root, titleResource) ->
            compose.runOnIdle { destination.value = root }
            compose.onNodeWithText(context.getString(titleResource)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(DesignR.string.design_permission_action)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(BrowseR.string.browse_empty_library_title)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(BrowseR.string.browse_empty_trash_title)).assertDoesNotExist()
            compose.onNodeWithText(context.getString(MemoriesR.string.memories_empty_title)).assertDoesNotExist()
        }
    }
}
