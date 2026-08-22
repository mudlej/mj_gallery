package com.mudlej.mjgallery.feature.memories

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjLayoutBounds
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoriesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun authorityUnavailableMountsOnlyRootHeader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MjGalleryTheme {
                MemoriesScreen(
                    state = MemoriesState(MemoriesContent.AuthorityUnavailable),
                    callbacks = callbacks(),
                    layoutRegions = listOf(
                        MjLayoutBounds(0f, 0f, 360f, 100f),
                        MjLayoutBounds(0f, 140f, 360f, 700f),
                    ),
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.memories_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.memories_empty_title)).assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun memoryCardMergesStateWithExactlyOneVisibleOpenAction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val opens = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                MemoriesScreen(
                    state = MemoriesState(
                        MemoriesContent.Ready(
                            listOf(
                                MemoryCard(
                                    cohortId = "last-year",
                                    milestone = "One year ago",
                                    exactDate = "August 17, 2025",
                                    localizedItemCount = "2 items",
                                    orderedMediaKeys = listOf("first", "second"),
                                    mosaicPreviews = emptyList(),
                                    seen = true,
                                ),
                            ),
                        ),
                    ),
                    callbacks = callbacks { _, _ -> opens.incrementAndGet() },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.memories_open)).assertIsDisplayed()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)
        compose.onNode(
            hasClickAction() and SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                context.getString(R.string.memories_seen),
            ),
        ).performClick()
        compose.runOnIdle { assertEquals(1, opens.get()) }
    }

    @Test
    fun verticalHingeKeepsCompactHeaderAndFlowsCardsThroughSafeRegions() {
        val reportedBodies = AtomicReference<List<MjLayoutBounds>>(emptyList())
        compose.setContent {
            MjGalleryTheme {
                MemoriesScreen(
                    state = MemoriesState(
                        MemoriesContent.Ready(
                            listOf(
                                memoryCard("first", "One year ago"),
                                memoryCard("second", "Two years ago"),
                            ),
                        ),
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
        assertTrue(bodies[0].topDp < 100f)
        assertTrue(bodies[0].rightDp <= 340f && bodies[0].bottomDp <= 628f)
        assertTrue(bodies[1].leftDp >= 360f)
        assertTrue(bodies.none { it.topDp < 788f && it.bottomDp > 640f && it.leftDp < 328f })
        compose.onNodeWithText("One year ago").assertExists()
        compose.onNodeWithText("Two years ago").assertExists()
    }

    private fun memoryCard(cohortId: String, milestone: String) = MemoryCard(
        cohortId = cohortId,
        milestone = milestone,
        exactDate = "August 17, 2025",
        localizedItemCount = "2 items",
        orderedMediaKeys = listOf("$cohortId-first", "$cohortId-second"),
        mosaicPreviews = emptyList(),
        seen = true,
    )

    private fun callbacks(
        onOpenMemory: (String, String) -> Unit = { _, _ -> },
    ): MemoriesCallbacks<String> = MemoriesCallbacks(
        onOpenMemory = onOpenMemory,
        onRetry = {},
        onRequestPermission = {},
        onOpenSettings = {},
    )
}
