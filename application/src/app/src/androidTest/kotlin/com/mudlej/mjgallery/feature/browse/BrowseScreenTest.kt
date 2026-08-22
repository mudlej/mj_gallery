package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.resolveMjBackdropSampleBounds
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowseScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun authorityUnavailableMountsOnlyRootChrome() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MjGalleryTheme {
                BrowseScreen(
                    state = BrowseState(
                        root = BrowseRoot.TIMELINE,
                        layout = BrowseLayout.GRID,
                        content = BrowseContent.AuthorityUnavailable,
                    ),
                    callbacks = callbacks(),
                    layoutRegions = listOf(
                        MjLayoutBounds(0f, 0f, 360f, 180f),
                        MjLayoutBounds(0f, 200f, 360f, 700f),
                    ),
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.browse_title_timeline)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.browse_search)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.browse_empty_library_title)).assertDoesNotExist()
    }

    @Test
    fun spaceTogglesSelectionAndEnterOpensAcrossGridAndListWhileFocusIsRestored() {
        val layout = mutableStateOf(BrowseLayout.GRID)
        val selections = AtomicInteger()
        val opens = AtomicInteger()
        val focused = AtomicReference<BrowseFocusAnchor?>()
        compose.setContent {
            MjGalleryTheme {
                BrowseScreen(
                    state = BrowseState(
                        root = BrowseRoot.TIMELINE,
                        layout = layout.value,
                        content = BrowseContent.Ready(sections()),
                        focusAnchor = BrowseFocusAnchor("media-1", 0),
                    ),
                    callbacks = callbacks(
                        onOpenMedia = { opens.incrementAndGet() },
                        onToggleMediaSelection = { selections.incrementAndGet() },
                        onFocusChanged = focused::set,
                    ),
                )
            }
        }

        val media = compose.onNodeWithContentDescription("Photo one")
        waitUntilFocused("Photo one")
        media.assertIsFocused().assertIsNotSelected().performKeyInput { pressKey(Key.Spacebar) }
        compose.runOnIdle {
            assertEquals(1, selections.get())
            assertEquals(0, opens.get())
            assertEquals(BrowseFocusAnchor("media-1", 0), focused.get())
            layout.value = BrowseLayout.LIST
        }

        waitUntilFocused("Photo one")
        media.assertIsFocused().performKeyInput { pressKey(Key.Spacebar) }
        media.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle {
            assertEquals(2, selections.get())
            assertEquals(1, opens.get())
            assertEquals(BrowseFocusAnchor("media-1", 0), focused.get())
        }
    }

    @Test
    fun horizontalHingeKeepsHeaderCompactPermissionActionTouchSafeAndSampleBodyOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val content = mutableStateOf<BrowseContent<String>>(
            BrowseContent.PermissionRequired(MjPermissionScope.IMAGES_AND_VIDEOS),
        )
        val reportedBodies = AtomicReference<List<MjLayoutBounds>>(emptyList())
        val navigation = MjLayoutBounds(12f, 688f, 588f, 768f)
        compose.setContent {
            MjGalleryTheme {
                BrowseScreen(
                    state = BrowseState(
                        root = BrowseRoot.TIMELINE,
                        layout = BrowseLayout.LIST,
                        content = content.value,
                    ),
                    callbacks = callbacks(),
                    modifier = Modifier
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize(600.dp, 800.dp),
                    layoutRegions = listOf(
                        MjLayoutBounds(0f, 0f, 600f, 620f),
                        MjLayoutBounds(0f, 640f, 600f, 676f),
                    ),
                    onBodyRegionsChanged = reportedBodies::set,
                )
            }
        }

        compose.waitUntil { reportedBodies.get().isNotEmpty() }
        val bodies = reportedBodies.get()
        val titleBounds = compose.onNodeWithText(context.getString(R.string.browse_title_timeline))
            .getUnclippedBoundsInRoot()
        val actionBounds = compose.onNode(
            hasClickAction() and hasText(
                context.getString(com.mudlej.mjgallery.design.R.string.design_permission_action),
            ),
        ).getUnclippedBoundsInRoot()
        assertEquals(1, bodies.size)
        assertTrue(bodies.single().topDp < 200f)
        assertEquals(620f, bodies.single().bottomDp)
        assertTrue(titleBounds.bottom - titleBounds.top < 80.dp)
        assertTrue(actionBounds.bottom - actionBounds.top >= 48.dp)
        compose.runOnIdle { content.value = BrowseContent.Error("Failed to load") }
        compose.waitUntil {
            runCatching {
                compose.onNode(
                    hasClickAction() and hasText(
                        context.getString(com.mudlej.mjgallery.design.R.string.design_retry),
                    ),
                ).fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        val retryBounds = compose.onNode(
            hasClickAction() and hasText(
                context.getString(com.mudlej.mjgallery.design.R.string.design_retry),
            ),
        ).getUnclippedBoundsInRoot()
        assertTrue(retryBounds.bottom - retryBounds.top >= 48.dp)
        val sample = requireNotNull(resolveMjBackdropSampleBounds(navigation, bodies))
        assertTrue(sample.topDp >= bodies.single().topDp)
        assertTrue(sample.bottomDp <= bodies.single().bottomDp)
    }

    @Test
    fun verticalHingeDistributesReadyContentAcrossBothSafeBodyRegions() {
        val reportedBodies = AtomicReference<List<MjLayoutBounds>>(emptyList())
        compose.setContent {
            MjGalleryTheme {
                BrowseScreen(
                    state = BrowseState(
                        root = BrowseRoot.TIMELINE,
                        layout = BrowseLayout.LIST,
                        content = BrowseContent.Ready(twoRegionSections()),
                    ),
                    callbacks = callbacks(),
                    modifier = Modifier
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize(700.dp, 800.dp),
                    layoutRegions = listOf(
                        MjLayoutBounds(0f, 0f, 340f, 628f),
                        MjLayoutBounds(360f, 0f, 700f, 800f),
                    ),
                    onBodyRegionsChanged = reportedBodies::set,
                )
            }
        }

        compose.waitUntil { reportedBodies.get().size == 2 }
        val bodies = reportedBodies.get()
        assertTrue(bodies[0].rightDp <= 340f)
        assertTrue(bodies[0].bottomDp <= 628f)
        assertTrue(bodies[1].leftDp >= 360f)
        assertTrue(bodies.none { it.topDp < 788f && it.bottomDp > 640f && it.leftDp < 328f })
        compose.onNodeWithContentDescription("Photo one").assertIsDisplayed()
        compose.onNodeWithContentDescription("Photo two").assertExists()
    }

    private fun sections(): List<BrowseSection<String>> = listOf(
        BrowseSection(
            stableId = "section",
            heading = "Section",
            entries = listOf(
                BrowseEntry.Media(
                    mediaKey = "key-1",
                    stableId = "media-1",
                    title = "Photo one",
                    subtitle = "Today",
                    preview = null,
                    accessibilityDescription = "Photo one",
                ),
            ),
        ),
    )

    private fun twoRegionSections(): List<BrowseSection<String>> = listOf(
        BrowseSection(
            stableId = "section",
            heading = "Section",
            entries = listOf(
                BrowseEntry.Media(
                    mediaKey = "key-1",
                    stableId = "media-1",
                    title = "Photo one",
                    subtitle = "Today",
                    preview = null,
                    accessibilityDescription = "Photo one",
                ),
                BrowseEntry.Media(
                    mediaKey = "key-2",
                    stableId = "media-2",
                    title = "Photo two",
                    subtitle = "Yesterday",
                    preview = null,
                    accessibilityDescription = "Photo two",
                ),
            ),
        ),
    )

    private fun callbacks(
        onOpenMedia: (String) -> Unit = {},
        onToggleMediaSelection: (String) -> Unit = {},
        onFocusChanged: (BrowseFocusAnchor) -> Unit = {},
    ): BrowseCallbacks<String> = BrowseCallbacks(
        onSearch = {},
        onToggleLayout = {},
        onSortOrGroup = {},
        onToggleFavoritesFilter = {},
        onOpenSettings = {},
        onOpenMedia = onOpenMedia,
        onOpenCollection = {},
        onToggleMediaSelection = onToggleMediaSelection,
        onFocusChanged = onFocusChanged,
        onRetry = {},
        onRequestPermission = {},
        onCancelLoading = {},
    )
    private fun waitUntilFocused(contentDescription: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                compose.onNodeWithContentDescription(contentDescription).assertIsFocused()
                true
            }.getOrDefault(false)
        }
    }

}
