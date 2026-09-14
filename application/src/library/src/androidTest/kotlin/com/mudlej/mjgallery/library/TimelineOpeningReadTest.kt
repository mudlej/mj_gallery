package com.mudlej.mjgallery.library

import androidx.paging.AsyncPagingDataDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineQuery
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineOpeningReadTest {
    @Test
    fun hundredThousandRowsOpenAndPresentWithoutWaitingForNavigation() = runBlocking<Unit> {
        val fixture = TimelineReaderRoomFixture()
        try {
            fixture.publish((1L..100_000L).map { id ->
                fixture.staged("external_primary", MediaKind.IMAGE, id, id * 86_400_000, id)
            })
            val timings = mutableListOf<String>()
            repeat(4) { iteration ->
                val reader = RoomTimelineReader(fixture.database, fixture.timeline)
                val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
                val navigation = async(Dispatchers.Default) { reader.prepareNavigation(query) }
                val started = System.nanoTime()
                val generation = requireNotNull(reader.open(query).getOrNull())
                val openedMs = (System.nanoTime() - started) / 1_000_000.0
                assertEquals(60, generation.initialItems.size)
                assertEquals(100_000L, generation.initialItems.first().media.key.mediaStoreId)
                val inserted = CompletableDeferred<Unit>()
                val differ = AsyncPagingDataDiffer(
                    object : DiffUtil.ItemCallback<TimelinePageItem>() {
                        override fun areItemsTheSame(oldItem: TimelinePageItem, newItem: TimelinePageItem) = oldItem.media.key == newItem.media.key
                        override fun areContentsTheSame(oldItem: TimelinePageItem, newItem: TimelinePageItem) = oldItem == newItem
                    },
                    object : ListUpdateCallback {
                        override fun onInserted(position: Int, count: Int) { inserted.complete(Unit) }
                        override fun onRemoved(position: Int, count: Int) = Unit
                        override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
                        override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
                    },
                    mainDispatcher = Dispatchers.Main,
                    workerDispatcher = Dispatchers.Default,
                )
                val collection = launch(Dispatchers.Main) { generation.pages.collectLatest(differ::submitData) }
                try {
                    withTimeout(5_000) { inserted.await() }
                    val presentedMs = (System.nanoTime() - started) / 1_000_000.0
                    withContext(Dispatchers.Main) {
                        assertEquals(60, differ.itemCount)
                        assertEquals(100_000L, differ.peek(0)?.media?.key?.mediaStoreId)
                    }
                    assertEquals("Paging reread the seeded page", 60L, reader.counters().pageRowsRead)
                    timings += "iteration=$iteration openMs=$openedMs presentedMs=$presentedMs navigationFinished=${navigation.isCompleted}"
                } finally {
                    collection.cancelAndJoin()
                    navigation.cancelAndJoin()
                }
            }
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                File(it, "timeline-opening-read.txt").writeText(timings.joinToString("\n"))
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun cachedPageIsReadableWhileNavigationPreparationIsBlocked() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        val blocked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            fixture.publish((1L..100L).map { fixture.staged("external_primary", MediaKind.IMAGE, it, it, it) })
            val reader = RoomTimelineReader(fixture.database, fixture.timeline, TimelineSeekRebuildObserver {},
                TimelineGenerationReadObserver { boundary ->
                    if (boundary == TimelineGenerationReadBoundary.AFTER_NAVIGATION_BATCH) {
                        blocked.complete(Unit)
                        release.await()
                    }
                })
            val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
            val navigation = async(Dispatchers.Default) { reader.prepareNavigation(query) }
            try {
                withTimeout(5_000) { blocked.await() }
                val generation = withTimeout(5_000) { requireNotNull(reader.open(query).getOrNull()) }
                assertEquals(60, generation.initialItems.size)
                assertTrue(!navigation.isCompleted)
            } finally {
                release.complete(Unit)
                navigation.cancelAndJoin()
            }
        } finally { fixture.close() }
    }
}
