package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderReaderFailure
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaSortViewModelTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
    private val library = MutableStateFlow<LibraryState>(LibraryState.Ready(scope, 100, 7, visibility = visibility))
    private val timeline = TimelineFake()
    private val folders = FolderFake()
    private val closers = mutableListOf<() -> Unit>()

    @AfterEach
    fun close() = closers.forEach { it() }

    @Test
    fun `a new grid opens in the order saved for it and defaults to newest first`() {
        assertEquals(TimelineDirection.NEWEST_FIRST, content(timelineModel()).generationIdentity.query.direction)
        val saved = SavedStateHandle(mapOf("timeline.sort.direction" to "OLDEST_FIRST"))
        assertEquals(TimelineDirection.OLDEST_FIRST, content(timelineModel(saved)).generationIdentity.query.direction)
        assertEquals(listOf(TimelineDirection.NEWEST_FIRST, TimelineDirection.OLDEST_FIRST), timeline.queries.map { it.direction })
        val unknown = SavedStateHandle(mapOf("timeline.sort.direction" to "BY_NAME"))
        assertEquals(TimelineDirection.NEWEST_FIRST, content(timelineModel(unknown)).generationIdentity.query.direction)
    }

    @Test
    fun `changing the order reopens from the start and forgets the scrolled position`() {
        val saved = SavedStateHandle()
        val model = timelineModel(saved)
        val scrolled = anchor(content(model)).copy(globalOrdinal = 40, pixelOffset = 48)
        model.updateViewportAnchor(scrolled)
        assertEquals(scrolled.position, saved.readTimelineAnchor()?.position)

        model.updateSort(MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST)

        assertEquals(TimelineTarget.Start, timeline.targets.last())
        assertEquals(TimelineDirection.OLDEST_FIRST, timeline.queries.last().direction)
        val reopened = content(model)
        assertEquals(TimelineDirection.OLDEST_FIRST, reopened.generationIdentity.query.direction)
        assertTrue(reopened.settledPlacement!!.header)
        assertEquals(0, reopened.settledPlacement.pixelOffset)
        assertNull(saved.readTimelineAnchor())

        model.updateViewportAnchor(scrolled)
        assertNull(saved.readTimelineAnchor())
    }

    @Test
    fun `the chosen order survives recreation and the same order is not reopened`() {
        val saved = SavedStateHandle()
        val model = timelineModel(saved)
        model.updateSort(MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST)
        val opens = timeline.targets.size
        model.updateSort(MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST)
        assertEquals(opens, timeline.targets.size)
        model.viewModelScope.cancel()

        assertEquals(TimelineDirection.OLDEST_FIRST, content(timelineModel(saved)).generationIdentity.query.direction)
    }

    @Test
    fun `viewer return resolves in the shown order and rejects a request from the other order`() {
        val model = timelineModel()
        model.updateSort(MediaSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST)
        val oldest = MediaCollection(MediaCollectionMembership.Timeline, TimelineDirection.OLDEST_FIRST)
        model.returnFromViewer(ViewerReturnRequest("shown", oldest, position(40)))
        assertEquals(TimelineTarget.Media(position(40).key, position(40)), timeline.targets.last())
        assertEquals(TimelineDirection.OLDEST_FIRST, timeline.queries.last().direction)
        assertEquals(position(40).key, model.viewerReturn.value?.key)

        val opens = timeline.targets.size
        model.returnFromViewer(ViewerReturnRequest("other", MediaCollection(MediaCollectionMembership.Timeline), position(41)))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        assertEquals(opens, timeline.targets.size)
    }

    @Test
    fun `the Timeline in Date added order reopens from the start and survives recreation`() {
        val saved = SavedStateHandle()
        val model = timelineModel(saved)
        model.updateViewportAnchor(anchor(content(model)).copy(globalOrdinal = 40, pixelOffset = 48))

        model.updateSort(MediaSortField.DATE_ADDED, TimelineDirection.OLDEST_FIRST)

        assertEquals(TimelineTarget.Start, timeline.targets.last())
        assertEquals(MediaSortField.DATE_ADDED, timeline.queries.last().field)
        assertEquals(TimelineDirection.OLDEST_FIRST, timeline.queries.last().direction)
        assertEquals(MediaSortField.DATE_ADDED, content(model).generationIdentity.query.field)
        assertNull(saved.readTimelineAnchor())
        val opens = timeline.targets.size
        model.updateSort(MediaSortField.DATE_ADDED, TimelineDirection.OLDEST_FIRST)
        assertEquals(opens, timeline.targets.size)
        model.viewModelScope.cancel()

        val restored = content(timelineModel(saved)).generationIdentity.query
        assertEquals(MediaSortField.DATE_ADDED to TimelineDirection.OLDEST_FIRST, restored.field to restored.direction)
    }

    @Test
    fun `viewer return resolves only in the shown field`() {
        val model = timelineModel()
        model.updateSort(MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST)
        val opens = timeline.targets.size
        model.returnFromViewer(ViewerReturnRequest("taken", MediaCollection(MediaCollectionMembership.Timeline), position(41)))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        assertEquals(opens, timeline.targets.size)

        val added = MediaCollection(MediaCollectionMembership.Timeline, field = MediaSortField.DATE_ADDED)
        model.returnFromViewer(ViewerReturnRequest("added", added, position(40)))
        assertEquals(TimelineTarget.Media(position(40).key, position(40)), timeline.targets.last())
        assertEquals(MediaSortField.DATE_ADDED, timeline.queries.last().field)
        assertEquals(position(40).key, model.viewerReturn.value?.key)
    }

    @Test
    fun `changing the order reopens a folder scrolled into its media from the start`() {
        val saved = SavedStateHandle()
        val model = folderModel(saved)
        val query = FolderQuery(null, "en", "UTC")
        model.attach(query)
        val first = folderContent(model)
        val scrolled = FolderViewport(FolderTarget.Media(position(5), 0), -31)
        model.updateAnchor(first.identity, scrolled)
        assertEquals(scrolled, saved.folderViewport())

        model.detach()
        model.attach(query)
        assertEquals(1, folders.queries.size)

        model.attach(query.copy(direction = TimelineDirection.OLDEST_FIRST))

        assertEquals(TimelineDirection.OLDEST_FIRST, folders.queries.last().direction)
        assertNull(folders.targets.last())
        assertNull(saved.folderViewport())
        val reopened = folderContent(model)
        assertEquals(TimelineDirection.OLDEST_FIRST, reopened.identity.query.direction)
        assertEquals(0, reopened.anchor.pixelOffset)

        model.updateAnchor(first.identity, scrolled)
        assertNull(saved.folderViewport())
    }

    @Test
    fun `a changed order keeps a folder position that rests on a subfolder or volume`() {
        val saved = SavedStateHandle()
        val model = folderModel(saved)
        val query = FolderQuery(null, "en", "UTC")
        model.attach(query)
        val first = folderContent(model)
        model.updateAnchor(first.identity, first.anchor.copy(pixelOffset = -31))
        model.detach()

        model.attach(query.copy(direction = TimelineDirection.OLDEST_FIRST))

        assertEquals(TimelineDirection.OLDEST_FIRST, folders.queries.last().direction)
        assertEquals(FolderTarget.Volume("external_primary", 0), folders.targets.last())
        assertEquals(-31, folderContent(model).anchor.pixelOffset)
    }

    @Test
    fun `a restored folder keeps its saved position in the saved order`() {
        val saved = SavedStateHandle()
        val original = folderModel(saved)
        val oldest = FolderQuery(null, "en", "UTC", direction = TimelineDirection.OLDEST_FIRST)
        original.attach(oldest)
        val content = folderContent(original)
        original.updateAnchor(content.identity, content.anchor.copy(pixelOffset = -19))
        original.viewModelScope.cancel()

        val restored = folderModel(saved)
        restored.attach(oldest)
        assertEquals(FolderTarget.Volume("external_primary", 0), folders.targets.last())
        assertEquals(-19, folderContent(restored).anchor.pixelOffset)
    }

    private fun timelineModel(saved: SavedStateHandle = SavedStateHandle()) =
        TimelineViewModel(library, timeline, saved).also { model -> closers += { model.viewModelScope.cancel() } }

    private fun folderModel(saved: SavedStateHandle) =
        FoldersViewModel(library, folders, saved).also { model -> closers += { model.viewModelScope.cancel() } }

    private fun content(model: TimelineViewModel) = model.presentation.value.state as TimelineScreenState.Content

    private fun folderContent(model: FoldersViewModel) = model.presentation.value.state as FoldersState.Content

    private fun anchor(content: TimelineScreenState.Content) = TimelineViewportAnchor(
        content.settledPlacement!!.position.position, content.presentationRevision, 0,
        content.generationIdentity, content.settledPlacement.position.globalOrdinal,
    )

    private fun position(id: Long) = TimelinePosition(
        1_000, 1, requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
    )

    private inner class TimelineFake : TimelineReader {
        val queries = mutableListOf<TimelineQuery>()
        val targets = mutableListOf<TimelineTarget>()

        override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
            queries += query
            targets += target
            val snapshot = TimelineReaderSnapshot(query, 7, 100)
            val position = (target as? TimelineTarget.Media)?.fallbackPosition ?: position(1)
            return TimelineGeneration(
                snapshot, TimelineResolvedTarget(position, 0, snapshot), flowOf(PagingData.empty()),
            ).right()
        }

        override suspend fun prepareNavigation(query: TimelineQuery) =
            TimelineDayIndex.Builder(7, query.timeZoneId).apply { append(0, 100) }.build().right()

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }

    private class FolderFake : FolderReader {
        val queries = mutableListOf<FolderQuery>()
        val targets = mutableListOf<FolderTarget?>()

        override suspend fun open(query: FolderQuery, target: FolderTarget?): Either<FolderReaderFailure, FolderGeneration> {
            queries += query
            targets += target
            val item = FolderPageItem(FolderEntry.Volume("external_primary"), 0, 7)
            return FolderGeneration(query, 7, 1, item, listOf(item), flowOf(PagingData.from(listOf(item)))).right()
        }
    }
}
