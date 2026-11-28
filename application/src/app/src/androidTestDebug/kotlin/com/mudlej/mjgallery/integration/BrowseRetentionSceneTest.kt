package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BrowseRetentionSceneTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun visitedRootsStayRetainedWithoutDemandUntilMemoryPressure() {
        val stack = mutableStateListOf<AppNavKey>(RootKey(RootDestination.TIMELINE))
        val mounts = mutableMapOf<RootDestination, Int>()
        val live = mutableSetOf<RootDestination>()
        val active = mutableMapOf<RootDestination, Boolean>()
        compose.activity.setContent {
            val provider = entryProvider<AppNavKey> {
                entry<RootKey> { root ->
                    DisposableEffect(root) {
                        mounts[root.destination] = (mounts[root.destination] ?: 0) + 1
                        live.add(root.destination)
                        onDispose { live.remove(root.destination); active.remove(root.destination) }
                    }
                    val demand = LocalPreviewDemandActive.current
                    SideEffect { active[root.destination] = demand }
                    Text(root.destination.name)
                }
            }
            val entries = rememberRetainedAppNavEntries(stack, provider, retainBrowseRoots = true)
            NavDisplay(entries = entries,
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(stack.last(), entries.last().contentKey,
                    stack.toList(), testMotion(stack.toList()))),
                onBack = {})
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle { stack[0] = RootKey(RootDestination.ALBUMS) }
        compose.onNodeWithText("ALBUMS").assertIsDisplayed()
        compose.onNodeWithText("TIMELINE").assertIsNotDisplayed()
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE, RootDestination.ALBUMS), live)
            assertEquals(false, active[RootDestination.TIMELINE])
            assertEquals(true, active[RootDestination.ALBUMS])
            stack[0] = RootKey(RootDestination.TIMELINE)
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, mounts[RootDestination.TIMELINE])
            stack[0] = RootKey(RootDestination.FOLDERS)
        }
        compose.onNodeWithText("FOLDERS").assertIsDisplayed()
        val all = setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)
        compose.runOnIdle {
            assertEquals(all, live)
            assertEquals(false, active[RootDestination.TIMELINE])
            assertEquals(false, active[RootDestination.ALBUMS])
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            @Suppress("DEPRECATION") compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle {
            assertEquals(all, live)
            stack[0] = RootKey(RootDestination.TIMELINE)
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, mounts[RootDestination.TIMELINE])
            assertEquals(1, mounts[RootDestination.ALBUMS])
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE), live)
            stack[0] = RootKey(RootDestination.ALBUMS)
        }
        compose.onNodeWithText("ALBUMS").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE, RootDestination.ALBUMS), live)
            compose.activity.application.onLowMemory()
        }
        compose.runOnIdle { assertEquals(setOf(RootDestination.ALBUMS), live) }
    }

    @Test fun timelineToMemoriesAndBackKeepsTheDrawnViewport() {
        val stack = mutableStateListOf<AppNavKey>(RootKey(RootDestination.TIMELINE))
        var mounts = 0
        var mounted = false
        var demand = false
        compose.activity.setContent {
            val provider = entryProvider<AppNavKey> {
                entry<RootKey> { root ->
                    if (root.destination == RootDestination.TIMELINE) {
                        DisposableEffect(root) {
                            mounts++
                            mounted = true
                            onDispose { mounted = false }
                        }
                        val active = LocalPreviewDemandActive.current
                        SideEffect { demand = active }
                    }
                    Text(root.destination.name)
                }
            }
            val entries = rememberRetainedAppNavEntries(stack, provider, retainBrowseRoots = true)
            NavDisplay(entries = entries,
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(stack.last(), entries.last().contentKey,
                    stack.toList(), testMotion(stack.toList()))),
                onBack = {})
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle { stack[0] = RootKey(RootDestination.MEMORIES) }
        compose.onNodeWithText("MEMORIES").assertIsDisplayed()
        compose.onNodeWithText("TIMELINE").assertIsNotDisplayed()
        compose.runOnIdle {
            assertTrue("Timelines' already painted tiles must stay mounted", mounted)
            assertFalse("Hidden viewport must not issue new thumbnail demand", demand)
            stack[0] = RootKey(RootDestination.TIMELINE)
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("Return must reveal the same thumbnail presentation", 1, mounts)
            assertTrue(demand)
            stack[0] = RootKey(RootDestination.MEMORIES)
        }
        compose.onNodeWithText("MEMORIES").assertIsDisplayed()
        compose.runOnIdle { compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }
        compose.runOnIdle {
            assertFalse("Memory pressure must release the hidden viewport", mounted)
            stack[0] = RootKey(RootDestination.TIMELINE)
        }
        compose.onNodeWithText("TIMELINE").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, mounts) }
    }

    @Composable private fun testMotion(stack: List<AppNavKey>): RouteMotionState {
        val motion = remember { RouteMotionState(NavigationTransitionOwner(stack) { _, _ ->
            error("This retention fixture publishes its stack directly")
        }) }
        SideEffect { motion.navigation.accept(stack) }
        return motion
    }
}
