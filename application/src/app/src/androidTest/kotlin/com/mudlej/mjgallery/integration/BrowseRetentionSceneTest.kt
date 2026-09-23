package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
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

    @Test fun oneHiddenViewportRetainsPresentationWithoutDemandAndPressureDisposesIt() {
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
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(stack.last(), entries.last().contentKey)),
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
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE, RootDestination.FOLDERS), live)
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
        compose.runOnIdle { assertEquals(setOf(RootDestination.FOLDERS), live) }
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
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(stack.last(), entries.last().contentKey)),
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
}
