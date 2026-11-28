package com.mudlej.mjgallery.integration

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.design.HorizontalNavigationGesture
import com.mudlej.mjgallery.design.excludeHorizontalNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RootSwipeGestureTest {
    @get:Rule val compose = createComposeRule()
    private var destination = RootDestination.TIMELINE
    private lateinit var scroll: ScrollState
    private lateinit var motion: RouteMotionState
    private val navigationGesture = HorizontalNavigationGesture()

    @Test fun horizontalSwipeWithVerticalDriftChangesPageOnItsFirstAttempt() {
        show()
        swipe()
        compose.runOnIdle {
            assertEquals(RootDestination.ALBUMS, destination)
            assertEquals("A page swipe must not move the grid", 0, scroll.value)
        }
        swipe(sign = 1f)
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
    }

    @Test fun shortSlowSwipeChangesPageInBothDirections() {
        destination = RootDestination.ALBUMS
        show()
        shortSwipe(1f, 300)
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
        shortSwipe(-1f, 300)
        compose.runOnIdle { assertEquals(RootDestination.ALBUMS, destination) }
    }

    @Test fun shortSlowSwipeMirrorsInRtl() {
        destination = RootDestination.ALBUMS
        show(rtl = true)
        shortSwipe(-1f, 300)
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
        shortSwipe(1f, 300)
        compose.runOnIdle { assertEquals(RootDestination.ALBUMS, destination) }
    }

    @Test fun aSmallCancelledDragReturnsWithoutTheNinetyMillisecondSnap() {
        show(animated = true)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pages").performTouchInput {
            down(Offset(width * .6f, height * .4f))
            moveBy(Offset(-width * .06f, 0f), 100)
            advanceEventTime(200)
            up()
        }
        compose.mainClock.advanceTimeBy(112)
        compose.runOnIdle {
            assertTrue("Return animation should still be settling", motion.swiping)
            assertTrue(motion.swipeOffset < 0f)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(false, motion.swiping)
            assertEquals(0f, motion.swipeOffset)
            assertEquals(RootDestination.TIMELINE, destination)
        }
    }

    @Test fun shortFlingWithFewSamplesChangesPage() {
        destination = RootDestination.ALBUMS
        show()
        shortSwipe(1f, 32, .04f)
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
    }

    @Test fun newerTabTapWinsOverReleasedSwipe() {
        show(animated = true)
        compose.mainClock.autoAdvance = false
        shortSwipe(-1f, 300)
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle {
            assertTrue(motion.swiping)
            motion.navigation.selectRoot(RootDestination.TRASH)
        }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle {
            assertEquals(RootDestination.TRASH, destination)
            assertEquals(RootKey(RootDestination.TRASH), motion.navigation.state.shown.last())
            assertEquals(false, motion.swiping)
            assertEquals(0f, motion.swipeOffset)
        }
    }

    private fun shortSwipe(sign: Float, duration: Long, fraction: Float = .08f) {
        compose.onNodeWithTag("pages").performTouchInput {
            down(Offset(width * .4f, height * .4f))
            moveBy(Offset(sign * width * fraction, 0f), duration / 2)
            moveBy(Offset(sign * width * fraction, 0f), duration / 2)
            up()
        }
    }

    @Test fun horizontalSwipeMirrorsInRtl() {
        show(rtl = true)
        swipe(sign = 1f)
        compose.runOnIdle { assertEquals(RootDestination.ALBUMS, destination) }
        swipe()
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
    }

    @Test fun verticalDragStillScrollsTheGrid() {
        show()
        compose.onNodeWithTag("pages").performTouchInput {
            down(Offset(width * .5f, height * .7f))
            moveBy(Offset(-width * .075f, -height * .2f), 16)
            moveBy(Offset(-width * .15f, -height * .3f), 32)
            up()
        }
        compose.runOnIdle {
            assertEquals(RootDestination.TIMELINE, destination)
            assertTrue(scroll.value > 0)
        }
    }

    @Test fun controlsExcludeTheWholePressAndReleaseTheirExclusion() {
        show(control = true)
        swipe()
        compose.runOnIdle {
            assertEquals(RootDestination.TIMELINE, destination)
            assertEquals(false, navigationGesture.excluded)
        }
    }

    @Test fun aSecondPointerCancelsPageNavigation() {
        show()
        compose.onNodeWithTag("pages").performTouchInput {
            down(0, Offset(width * .8f, height * .4f))
            moveBy(Offset(-width * .2f, 0f), 16)
            down(1, Offset(width * .4f, height * .6f))
            moveBy(0, Offset(-width * .4f, 0f), 32)
            up(1)
            up(0)
        }
        compose.runOnIdle { assertEquals(RootDestination.TIMELINE, destination) }
        swipe()
        compose.runOnIdle { assertEquals(RootDestination.ALBUMS, destination) }
    }

    private fun show(rtl: Boolean = false, control: Boolean = false, animated: Boolean = false) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val swipe = remember {
                lateinit var navigation: NavigationTransitionOwner
                navigation = NavigationTransitionOwner(listOf(RootKey(destination))) { request, completed ->
                    destination = request.selectedRoot
                    navigation.accept(request.stack)
                    completed(true)
                    navigation.compositionApplied(request.stack)
                }
                motion = RouteMotionState(navigation).also { it.animated = animated }
                RootSwipe(motion, scope, excluded = { navigationGesture.excluded })
            }
            scroll = rememberScrollState()
            Box(Modifier.fillMaxSize().testTag("pages").pointerInput(swipe) { with(swipe) { detect(rtl) } }) {
                Box(Modifier.fillMaxSize()
                    .excludeHorizontalNavigation(navigationGesture.takeIf { control })
                    .verticalScroll(scroll)) {
                    Box(Modifier.height(3000.dp))
                }
            }
        }
    }

    private fun swipe(sign: Float = -1f) {
        compose.onNodeWithTag("pages").performTouchInput {
            down(Offset(width * (if (sign < 0) .8f else .2f), height * .4f))
            moveBy(Offset(sign * width * .2f, width * .075f), 16)
            moveBy(Offset(sign * width * .4f, width * .15f), 32)
            up()
        }
    }
}
