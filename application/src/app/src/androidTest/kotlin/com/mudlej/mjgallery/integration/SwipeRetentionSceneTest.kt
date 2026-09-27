package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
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

class SwipeRetentionSceneTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val live = mutableSetOf<RootDestination>()
    private val active = mutableMapOf<RootDestination, Boolean>()
    private val models = mutableMapOf<RootDestination, RetainedRootProbe>()
    private lateinit var motion: RouteMotionState

    @Test fun trimmedSwipeHistoryReleasesCompositionsAndKeepsIndependentRootModels() {
        show()
        val original = models.getValue(RootDestination.TIMELINE)
        val canceled = begin(RootDestination.ALBUMS)
        compose.runOnIdle { assertEquals(setOf(RootDestination.TIMELINE, RootDestination.ALBUMS), live) }
        finish(canceled, null)
        compose.runOnIdle { assertEquals(setOf(RootDestination.TIMELINE), live) }
        swipe(RootDestination.ALBUMS)
        swipe(RootDestination.FOLDERS)
        swipe(RootDestination.ALBUMS)
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS), live)
            assertFalse(active.getValue(RootDestination.TIMELINE))
            @Suppress("DEPRECATION")
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        }
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.ALBUMS), live)
            assertTrue(motion.neighbors.isEmpty())
            original.revision = 73
            motion.navigation.selectRoot(RootDestination.TIMELINE)
        }
        compose.onNodeWithText("TIMELINE:73").assertIsDisplayed()
        compose.runOnIdle {
            assertSame("Memory pressure must keep the independently retained root ViewModel", original,
                models.getValue(RootDestination.TIMELINE))
            assertTrue(active.getValue(RootDestination.TIMELINE))
        }
    }

    @Test fun memoryPressureDropsHiddenHistoryAndPreservesTheCurrentDragAndSettle() {
        show()
        swipe(RootDestination.ALBUMS)
        val id = begin(RootDestination.FOLDERS)
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS), live)
            compose.activity.application.onLowMemory()
        }
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.ALBUMS, RootDestination.FOLDERS), live)
            assertTrue(motion.navigation.isCurrent(id))
            assertTrue(active.getValue(RootDestination.FOLDERS))
            motion.navigation.releaseSwipe(id, RootDestination.FOLDERS)
            @Suppress("DEPRECATION")
            compose.activity.application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.ALBUMS, RootDestination.FOLDERS), live)
            assertTrue(motion.navigation.isCurrent(id))
            motion.navigation.animationFinished(id)
        }
        compose.onNodeWithText("FOLDERS:0").assertIsDisplayed()
        compose.runOnIdle { compose.activity.application.onLowMemory() }
        compose.runOnIdle {
            assertEquals(setOf(RootDestination.FOLDERS), live)
            assertTrue(motion.neighbors.isEmpty())
        }
    }

    private fun show() {
        val stack = mutableStateListOf<AppNavKey>(RootKey(RootDestination.TIMELINE))
        compose.activity.setContent {
            val navigation = remember {
                lateinit var owner: NavigationTransitionOwner
                owner = NavigationTransitionOwner(stack.toList()) { request, complete ->
                    stack.clear()
                    stack.addAll(request.stack)
                    owner.accept(request.stack)
                    complete(true)
                }
                owner
            }
            motion = remember { RouteMotionState(navigation).also { it.animated = false } }
            val provider = entryProvider<AppNavKey> {
                entry<RootKey> { root ->
                    val model = viewModel<RetainedRootProbe>()
                    DisposableEffect(root) {
                        live += root.destination
                        onDispose { live -= root.destination; active.remove(root.destination) }
                    }
                    val demand = LocalPreviewDemandActive.current
                    SideEffect { models[root.destination] = model; active[root.destination] = demand }
                    Text("${root.destination}:${model.revision}")
                }
            }
            val entries = rememberRetainedAppNavEntries(stack, provider, retainBrowseRoots = true)
            NavDisplay(entries = entries,
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(stack.last(), entries.last().contentKey,
                    stack.toList(), motion, swipesEnabled = true)), onBack = {})
        }
        compose.onNodeWithText("TIMELINE:0").assertIsDisplayed()
    }

    private fun begin(target: RootDestination): Long {
        var id = 0L
        compose.runOnIdle {
            val current = (motion.navigation.state.committed.single() as RootKey).destination
            id = requireNotNull(motion.navigation.beginSwipe())
            motion.dragOffset = if (target.ordinal > current.ordinal) -100f else 100f
        }
        compose.waitForIdle()
        return id
    }

    private fun finish(id: Long, target: RootDestination?) {
        compose.runOnIdle {
            motion.navigation.releaseSwipe(id, target)
            motion.navigation.animationFinished(id)
        }
        compose.waitForIdle()
    }

    private fun swipe(target: RootDestination) = finish(begin(target), target)
}

class RetainedRootProbe : ViewModel() {
    var revision by mutableIntStateOf(0)
}
