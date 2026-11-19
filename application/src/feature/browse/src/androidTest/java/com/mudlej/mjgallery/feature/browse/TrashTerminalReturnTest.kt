package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.assertIsDisplayed
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.compose.ui.platform.LocalView
import android.view.View
import android.view.ViewTreeObserver
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.TrashSnapshot
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashTerminalReturnTest {
    @get:Rule val compose = createComposeRule()

    @Test fun permissionDeniedReturnAcknowledgesItsAppliedTerminalSurface() = checkTerminal(permission = true)
    @Test fun projectionFailureReturnAcknowledgesItsAppliedTerminalSurface() = checkTerminal(failed = true)
    @Test fun pagingFailureReturnAcknowledgesItsAppliedTerminalSurface() = checkTerminal(pagingFailure = true)
    @Test fun emptyReturnAcknowledgesItsAppliedTerminalSurface() = checkTerminal()

    private fun checkTerminal(permission: Boolean = false, failed: Boolean = false, pagingFailure: Boolean = false) {
        val placed = mutableListOf<Long>()
        compose.setContent {
            MaterialTheme {
                val pages = remember {
                    val states = LoadStates(if (pagingFailure) LoadState.Error(IllegalStateException("controlled"))
                        else LoadState.NotLoading(true), LoadState.NotLoading(true), LoadState.NotLoading(true))
                    flowOf(PagingData.from(emptyList<TrashItem>(), states))
                }.collectAsLazyPagingItems()
                TrashScreen(
                    presentation = TrashPresentation(generation = 12, failed = failed,
                        snapshot = TrashSnapshot(true, if (pagingFailure) 1 else 0, false)),
                    items = pages, selection = MediaSelectionState(),
                    preview = TimelinePreview { _, _, _, _, _ -> }, onSearch = {}, onSort = { _, _ -> }, onRetry = {},
                    onPlaced = { error("A terminal surface cannot report ordinary media placement") },
                    onTerminalPlaced = { placed += it }, onAnchor = { _, _ -> }, onClearSelection = {},
                    onRetrySelection = {}, onMutation = { _, _ -> }, onOpenSettings = {}, onRequestAccess = {},
                    permissionRequired = permission, layoutRegions = emptyList(), modifier = Modifier.size(360.dp, 640.dp),
                )
            }
        }
        compose.waitUntil(5_000) { placed.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(12L), placed) }
    }

    @Test fun unchangedGridViewportStillAcknowledgesANewReturnGeneration() {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 5).getOrNull())
        val position = TrashPosition(null, key)
        val tile = MediaTile(key, "return.jpg", "image/jpeg", 40, 40, 0, 1, 1, 1, 10,
            readContext = MediaReadContext.TRASH, trashPosition = position)
        val rows = (1L..40L).map { id ->
            val itemKey = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
            TrashItem(tile.copy(key = itemKey, trashPosition = TrashPosition(null, itemKey)), null, null)
        }
        val state = mutableStateOf(TrashPresentation(generation = 1, snapshot = TrashSnapshot(true, rows.size, false),
            anchor = position, pixelOffset = 60))
        val placed = mutableListOf<Long>()
        compose.setContent {
            MaterialTheme {
                val pages = remember { flowOf(PagingData.from(rows)) }.collectAsLazyPagingItems()
                TrashScreen(
                    presentation = state.value, items = pages, selection = MediaSelectionState(),
                    preview = TimelinePreview { media, _, _, _, modifier ->
                        Box(if (media.key == key) modifier.testTag("trash-return-anchor") else modifier)
                    },
                    onSearch = {}, onSort = { _, _ -> }, onRetry = {},
                    onPlaced = { placed += it; state.value = state.value.copy(positioned = true) },
                    onTerminalPlaced = { error("A populated grid must place its media") },
                    onAnchor = { _, _ -> }, onClearSelection = {}, onRetrySelection = {}, onMutation = { _, _ -> },
                    onOpenSettings = {}, onRequestAccess = {}, permissionRequired = false,
                    layoutRegions = emptyList(), modifier = Modifier.size(360.dp, 640.dp),
                )
            }
        }
        compose.waitUntil(5_000) { placed == listOf(1L) }
        val before = compose.onNodeWithTag("trash-return-anchor").fetchSemanticsNode().boundsInRoot.top
        val viewportTop = compose.onNodeWithTag("trash-grid").fetchSemanticsNode().boundsInRoot.top
        assertTrue("A positive viewport offset must keep the anchor below the top edge", before - viewportTop >= 60f)
        compose.runOnIdle { state.value = state.value.copy(generation = 2, positioned = false) }
        compose.waitUntil(5_000) { placed == listOf(1L, 2L) }
        val after = compose.onNodeWithTag("trash-return-anchor").fetchSemanticsNode().boundsInRoot.top
        assertEquals("Returning must preserve the positive pixel offset", before, after, 1f)
    }

    @Test fun appliedTerminalTreeReleasesAnAlreadyBlockedAndroidPreDrawGate() {
        val terminal = mutableStateOf(false)
        val gateRef = AtomicReference<BlockedReturnGate>()
        val placed = CountDownLatch(1)
        compose.setContent {
            val terminalValue = terminal.value
            val view = LocalView.current.rootView
            val gate = remember(view) { BlockedReturnGate(view).also(gateRef::set) }
            Layout(modifier = Modifier.fillMaxSize().then(gate), content = {
                MjRegionAwareRootLayout(emptyList(), ready = false, header = { Text("Trash") }) { _, _, _, regionModifier ->
                    TrashTerminalLayout(7L, terminalValue, {
                        gate.release()
                        placed.countDown()
                    }, regionModifier) { modifier ->
                        if (terminalValue) Text("Trash is empty", modifier.testTag("terminal-trash"))
                        else Box(modifier.testTag("old-trash-grid"))
                    }
                }
            }) { measurables, constraints ->
                val children = measurables.map { it.measure(constraints) }
                layout(constraints.maxWidth, constraints.maxHeight) { children.forEach { it.place(0, 0) } }
            }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        try {
            instrumentation.runOnMainSync {
                gateRef.get().block()
                assertTrue("Pre-draw must actually be blocked before the terminal tree is applied",
                    gateRef.get().view.viewTreeObserver.dispatchOnPreDraw())
                terminal.value = true
            }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            assertTrue("An applied terminal tree must release the gate without waiting for deferred layout callbacks",
                placed.await(5, TimeUnit.SECONDS))
            compose.onNodeWithTag("terminal-trash").assertIsDisplayed()
            compose.onNodeWithTag("old-trash-grid").assertDoesNotExist()
        } finally { instrumentation.runOnMainSync { gateRef.get().release() } }
    }

    @Test fun acknowledgmentWaitsForAppliedTerminalTreeAndTracksReplacementGeneration() {
        val terminal = mutableStateOf(false)
        val generation = mutableStateOf(1L)
        val placed = mutableListOf<Long>()
        var appliedGeneration: Long? = null
        compose.setContent {
            TrashTerminalLayout(generation.value, terminal.value, {
                assertEquals("Terminal content must have been applied before acknowledgment", it, appliedGeneration)
                placed += it
            }, Modifier.size(240.dp)) { modifier ->
                val current = generation.value.takeIf { terminal.value }
                DisposableEffect(current) { appliedGeneration = current; onDispose {} }
                Box(modifier.fillMaxSize())
            }
        }
        compose.runOnIdle { assertTrue(placed.isEmpty()); terminal.value = true }
        compose.waitUntil(5_000) { placed == listOf(1L) }
        compose.runOnIdle { generation.value = 2L }
        compose.waitUntil(5_000) { placed == listOf(1L, 2L) }
    }
    private class BlockedReturnGate(val view: View) : ViewTreeObserver.OnPreDrawListener, RemeasurementModifier {
        private var blocked = false
        private var measurement: Remeasurement? = null
        override fun onRemeasurementAvailable(remeasurement: Remeasurement) { measurement = remeasurement }
        fun block() { blocked = true; view.viewTreeObserver.addOnPreDrawListener(this) }
        fun release() {
            blocked = false
            view.viewTreeObserver.removeOnPreDrawListener(this)
            view.invalidate()
        }
        override fun onPreDraw(): Boolean {
            if (blocked) measurement?.forceRemeasure()
            return !blocked
        }
    }

}
