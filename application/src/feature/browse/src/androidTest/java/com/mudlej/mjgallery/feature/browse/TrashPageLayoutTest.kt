package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.runtime.CompositionLocalProvider
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.toTrashPosition
import com.mudlej.mjgallery.library.TrashDay
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.TrashSnapshot
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashPageLayoutTest {
    @get:Rule val compose = createComposeRule()
    private val now = System.currentTimeMillis() / 1_000L
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000L

    @Test fun summaryChipsAndTheSearchBehindItsIcon() {
        val rows = listOf(item(1, today, now + 2 * 86_400L), item(2, today, now + 20 * 86_400L), item(3, today, null))
        val searches = mutableListOf<String>()
        val query = mutableStateOf("")
        show(rows, onSearch = { searches += it; query.value = it }, query = query)
        compose.onNodeWithTag("trash-summary").assertExists()
        assertEquals(1, compose.onAllNodesWithContentDescription("3 items in Trash, ", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription("Next item is deleted in 2 days", substring = true)
            .fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithTag("trash-chip-urgent", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithTag("trash-chip", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Android removes", substring = true, useUnmergedTree = true)
            .fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("trash-search").fetchSemanticsNodes().size)
        compose.onNodeWithTag("trash-search-open").performClick()
        compose.onNodeWithTag("trash-search").performTextInput("cat")
        compose.waitUntil(5_000) { "cat" in searches }
        compose.onNodeWithTag("trash-search-close").performClick()
        compose.waitUntil(5_000) { searches.last() == "" }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("trash-search").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun changingTheOrderKeepsTheShownItemsUntilTheNewOrderIsLoaded() {
        val loaded = TrashSnapshot(true, 1, false, 1, null)
        val first = TrashPresentation(1, snapshot = loaded, pages = flowOf(PagingData.from(listOf(item(1, today, null)))))
        val presentation = mutableStateOf(first)
        lateinit var shown: ShownTrash
        compose.setContent {
            val current = presentation.value
            shown = rememberShownTrash(current,
                PagingCollection(current.generation, current.pages).collectAsPresentedPagingCollection().items)
        }
        compose.waitUntil(5_000) { shown.items.itemCount == 1 }

        val sorted = TrashPresentation(2, field = TrashSortField.NAME)
        presentation.value = sorted
        compose.waitForIdle()
        assertEquals(1L, shown.presentation.generation)
        assertEquals(1, shown.items.itemCount)

        presentation.value = TrashPresentation(2, field = first.field)
        compose.waitForIdle()
        assertEquals(1L, shown.presentation.generation)
        presentation.value = sorted
        compose.waitForIdle()
        assertEquals(1L, shown.presentation.generation)

        presentation.value = sorted.copy(snapshot = loaded, pages = flowOf(PagingData.from(listOf(item(2, today, null)))))
        compose.waitUntil(5_000) { shown.presentation.generation == 2L && shown.items.itemCount == 1 }

        presentation.value = TrashPresentation(3, query = "cat")
        compose.waitForIdle()
        assertEquals(3L, shown.presentation.generation)
    }

    @Test fun searchingWithNoMatchesShowsNoMatchesBodyAndDeleteMatchesLabel() {
        val query = mutableStateOf("zzz")
        show(emptyList(), query = query)
        compose.onNodeWithText("No matching items in Trash").assertIsDisplayed()
        compose.onNodeWithText("No items in Trash match this search.").assertIsDisplayed()
        compose.onNodeWithText("Items moved to Trash appear here until Android removes them.").assertDoesNotExist()
        compose.onNodeWithTag("trash-overflow").performClick()
        compose.onNodeWithText("Delete matches").assertExists()
        compose.onNodeWithText("Delete all matches forever").assertDoesNotExist()
    }

    @Test fun lastViewedTrashTileShowsLabelAndSpokenState() {
        val row = item(1, today, null)
        show(listOf(row), lastViewed = row.media.key)
        compose.onNodeWithTag("timeline-last-viewed", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("last viewed", substring = true).assertExists()
    }

    @Test fun aDayToggleSelectsItsWholeDayAndShowsWhenItIsSelected() {
        val rows = listOf(item(1, today, null), item(2, today, null), item(3, null, null))
        val day = trashDay(TrashSortField.DATE_DELETED, LocalDate.now(zone), zone)
        val toggled = mutableListOf<Pair<TrashDay, Boolean>>()
        val selection = mutableStateOf(MediaSelectionState())
        show(rows, toggles = { TrashDayToggles(selection.value, { 2 }) { span, select -> toggled += span to select } })
        compose.onNodeWithTag("trash-day-toggle:${day.start}").assertIsOff().performClick()
        compose.runOnIdle { assertEquals(listOf(day to true), toggled) }
        compose.runOnIdle { selection.value = MediaSelectionState(rows.take(2).associate { it.media.key to it.media }, true) }
        compose.onNodeWithTag("trash-day-toggle:${day.start}").assertIsOn()
        compose.onNodeWithTag("trash-day-toggle:null").assertIsOff()
    }

    private fun show(
        rows: List<TrashItem>,
        onSearch: (String) -> Unit = {},
        query: androidx.compose.runtime.MutableState<String> = mutableStateOf(""),
        toggles: () -> TrashDayToggles? = { null },
        lastViewed: MediaKey? = null,
    ) {
        val state = mutableStateOf(TrashPresentation(generation = 1, snapshot = TrashSnapshot(true, rows.size, false,
            rows.sumOf { it.media.size }, rows.mapNotNull { it.expiresAtSeconds }.minOrNull())))
        compose.setContent {
            CompositionLocalProvider(LocalLastViewedMedia provides remember { mutableStateOf(lastViewed) }) {
                MaterialTheme {
                    val pages = remember { flowOf(PagingData.from(rows)) }.collectAsLazyPagingItems()
                    TrashScreen(
                        presentation = state.value.copy(query = query.value), items = pages, selection = MediaSelectionState(),
                        preview = TimelinePreview { _, label, _, _, modifier ->
                            Box(modifier.semantics { contentDescription = label })
                        },
                        onSearch = onSearch, onSort = { _, _ -> }, onRetry = {},
                        onPlaced = { state.value = state.value.copy(positioned = true) },
                        onTerminalPlaced = { state.value = state.value.copy(positioned = true) },
                        onAnchor = { _, _ -> }, onClearSelection = {}, onRetrySelection = {}, onMutation = { _, _ -> },
                        onOpenSettings = {}, onRequestAccess = {}, permissionRequired = false,
                        layoutRegions = emptyList(), modifier = Modifier.size(400.dp, 800.dp), toggles = toggles(),
                    )
                }
            }
        }
        compose.waitUntil(5_000) { state.value.positioned }
    }

    private fun item(id: Long, deleted: Long?, expires: Long?): TrashItem {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
        val tile = MediaTile(key, "$id.jpg", "image/jpeg", 40, 40, 0, 1, 1, 1, 1_000_000, readContext = MediaReadContext.TRASH)
        return TrashItem(tile.copy(trashPosition = tile.toTrashPosition(deleted, expires)), deleted, expires)
    }
}
