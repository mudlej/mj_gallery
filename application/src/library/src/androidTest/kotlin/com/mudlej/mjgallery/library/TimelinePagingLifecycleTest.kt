package com.mudlej.mjgallery.library

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.paging.AsyncPagingDataDiffer
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelinePagingLifecycleTest {
    private lateinit var database: LibraryDatabase
    private lateinit var publication: LibraryProjectionDao
    private lateinit var dao: TimelineDao
    private lateinit var queryExecutor: ExecutorService
    private val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")

    @Before
    fun createDatabase() {
        queryExecutor = Executors.newSingleThreadExecutor()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).setQueryExecutor(queryExecutor).build()
        publication = database.libraryDao()
        dao = database.timelineDao()
    }

    @After
    fun closeDatabase() {
        database.close()
        queryExecutor.shutdown()
        assertTrue(queryExecutor.awaitTermination(5, TimeUnit.SECONDS))
    }

    @Test
    fun repeatedMainCollectionCancellationReleasesObserversWithoutProjectionChanges() = runTest {
        withContext(Dispatchers.Default) {
            publish()
            val reader = RoomTimelineReader(database, dao)
            val snapshot = requireNotNull(dao.presentationSnapshot())
            val baseline = observerCount()
            repeat(20) {
                val generation = requireNotNull(
                    reader.open(
                        query,
                        TimelineTarget.Ordinal(
                            0,
                            TimelineReaderSnapshot(
                                query,
                                snapshot.presentationRevision,
                                snapshot.itemCount,
                            ),
                        ),
                    ).getOrNull(),
                )
                assertEquals(baseline, observerCount())
                val emitted = CompletableDeferred<Unit>()
                val collection = launch(Dispatchers.Main) {
                    generation.pages.collect { emitted.complete(Unit) }
                }
                try {
                    withTimeout(5_000) { emitted.await() }
                    assertEquals(baseline + 1, observerCount())
                } finally {
                    collection.cancelAndJoin()
                }
                assertEquals(baseline, observerCount())
            }
            assertEquals(snapshot, dao.presentationSnapshot())
        }
    }

    @Test
    fun sourceReplacementSharesOneObserverAndCancellationInvalidatesTheFinalSourceOnIo() = runTest {
        withContext(Dispatchers.Default) {
            publish()
            val snapshot = requireNotNull(dao.presentationSnapshot())
            val baseline = observerCount()
            val created = Channel<Pair<TimelinePagingSource, CompletableDeferred<Boolean>>>(Channel.UNLIMITED)
            val emitted = Channel<Unit>(Channel.UNLIMITED)
            val collection = launch(Dispatchers.Main) {
                timelinePagingFlow(database, Dispatchers.IO, null) {
                    val invalidatedOffMain = CompletableDeferred<Boolean>()
                    TimelinePagingSource(dao, query, snapshot, MutableTimelineReaderCounters()).also { source ->
                        source.registerInvalidatedCallback {
                            invalidatedOffMain.complete(Looper.myLooper() != Looper.getMainLooper())
                        }
                        check(created.trySend(source to invalidatedOffMain).isSuccess)
                    }
                }.collect { emitted.send(Unit) }
            }
            try {
                withTimeout(5_000) {
                    emitted.receive()
                    val (first, firstInvalidated) = created.receive()
                    assertFalse(first.invalid)
                    assertEquals(baseline + 1, observerCount())
                    withContext(Dispatchers.IO) { first.invalidate() }
                    assertTrue(firstInvalidated.await())
                    emitted.receive()
                    val (last, lastInvalidated) = created.receive()
                    assertFalse(last.invalid)
                    assertEquals(baseline + 1, observerCount())
                    collection.cancelAndJoin()
                    assertTrue(last.invalid)
                    assertTrue(lastInvalidated.await())
                }
            } finally {
                collection.cancelAndJoin()
                created.close()
                emitted.close()
            }
            assertEquals(baseline, observerCount())
            assertEquals(snapshot, dao.presentationSnapshot())
        }
    }

    @Test
    fun busyRoomRegistrationDoesNotBlockMainAndCancellationStillRemovesTheObserver() = runTest {
        withContext(Dispatchers.Default) {
            publish()
            val snapshot = requireNotNull(dao.presentationSnapshot())
            val generation = requireNotNull(RoomTimelineReader(database, dao).open(query).getOrNull())
            val baseline = observerCount()
            val transactionStarted = CompletableDeferred<Unit>()
            val releaseTransaction = CompletableDeferred<Unit>()
            val transaction = launch {
                database.withTransaction {
                    transactionStarted.complete(Unit)
                    releaseTransaction.await()
                }
            }
            transactionStarted.await()
            val constructed = CompletableDeferred<TimelinePagingSource>()
            val emitted = CompletableDeferred<Unit>()
            val collection = launch(Dispatchers.Main) {
                constructed.complete(TimelinePagingSource(dao, query, snapshot, MutableTimelineReaderCounters()))
                generation.pages.collect { emitted.complete(Unit) }
            }
            try {
                withTimeout(5_000) {
                    assertFalse(constructed.await().invalid)
                    while (observerCount() == baseline) yield()
                    assertEquals(baseline + 1, observerCount())
                    val mainTick = CompletableDeferred<Unit>()
                    Handler(Looper.getMainLooper()).post { mainTick.complete(Unit) }
                    mainTick.await()
                    assertFalse(emitted.isCompleted)
                    collection.cancel()
                }
            } finally {
                releaseTransaction.complete(Unit)
                transaction.join()
                collection.cancelAndJoin()
            }
            assertEquals(baseline, observerCount())
            assertEquals(snapshot, dao.presentationSnapshot())
        }
    }

    @Test
    fun productionPagerBoundsPresenterAndReservedIncomingWindowsAndReleasesItsObserver() = runTest {
        withContext(Dispatchers.Default) {
            publish(itemCount = 1_000)
            val reader = RoomTimelineReader(database, dao)
            val generation = requireNotNull(reader.open(query).getOrNull())
            val baseline = observerCount()
            var presentedRows = 0
            var peakPresentedRows = 0
            val differ = AsyncPagingDataDiffer(
                diffCallback = object : DiffUtil.ItemCallback<TimelinePageItem>() {
                    override fun areItemsTheSame(
                        oldItem: TimelinePageItem,
                        newItem: TimelinePageItem,
                    ) = oldItem.media.key == newItem.media.key

                    override fun areContentsTheSame(
                        oldItem: TimelinePageItem,
                        newItem: TimelinePageItem,
                    ) = oldItem == newItem
                },
                updateCallback = object : ListUpdateCallback {
                    override fun onInserted(position: Int, count: Int) {
                        presentedRows += count
                        peakPresentedRows = maxOf(peakPresentedRows, presentedRows)
                    }

                    override fun onRemoved(position: Int, count: Int) {
                        presentedRows -= count
                        assertTrue(presentedRows >= 0)
                    }

                    override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
                    override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
                },
                mainDispatcher = Dispatchers.Main,
                workerDispatcher = Dispatchers.Default,
            )
            val collection = launch(Dispatchers.Main) {
                generation.pages.collectLatest(differ::submitData)
            }
            suspend fun cachedItems(): List<TimelinePageItem> = withContext(Dispatchers.Main) {
                differ.snapshot().items
            }
            try {
                assertNotNull("initial=${reader.counters()} items=${cachedItems().size}", withTimeoutOrNull(5_000) {
                    while (
                        cachedItems().isEmpty() ||
                        reader.counters().activePageLoads != 0L
                    ) {
                        yield()
                    }
                })
                repeat(7) { step ->
                    val cached = cachedItems()
                    val rowsBefore = reader.counters().pageRowsRead
                    val lastOrdinal = requireNotNull(cached.lastOrNull()).globalOrdinal
                    withContext(Dispatchers.Main) { differ.getItem(differ.itemCount - 1) }
                    assertNotNull("step=$step rowsBefore=$rowsBefore actual=${reader.counters()} items=${cachedItems().size}", withTimeoutOrNull(5_000) {
                        while (
                            reader.counters().pageRowsRead <= rowsBefore ||
                            reader.counters().activePageLoads != 0L ||
                            cachedItems().lastOrNull()?.globalOrdinal == lastOrdinal
                        ) {
                            yield()
                        }
                    })
                }
                val counters = reader.counters()
                assertTrue(counters.pageRowsRead >= 8L * DEEP_TIMELINE_PAGE_SIZE)
                assertEquals(cachedItems().size, presentedRows)
                assertTrue(peakPresentedRows <= DEEP_TIMELINE_MAX_SIZE + DEEP_TIMELINE_PAGE_SIZE)
                assertTrue(counters.peakPageRows <= DEEP_TIMELINE_PAGE_SIZE + 1L)
                assertEquals(1L, counters.activePagingObservers)
                assertEquals(1L, counters.peakPagingObservers)
                assertEquals(0L, counters.activePageLoads)
                assertEquals(0L, counters.activePageRows)
                assertEquals(baseline + 1, observerCount())
            } finally {
                collection.cancelAndJoin()
            }
            assertEquals(baseline, observerCount())
            assertEquals(0L, reader.counters().activePagingObservers)
        }
    }

    private fun observerCount(): Int {
        val method = InvalidationTracker::class.java.getDeclaredMethod("getAllObservers")
        method.isAccessible = true
        return (method.invoke(database.invalidationTracker) as List<*>).size
    }

    private suspend fun publish(itemCount: Int = 1) {
        val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val epoch = publication.beginScopeReplacement(scope)
        publication.insertStaging((1..itemCount).map { id ->
            ReconcileStagingEntity(
                runId = "lifecycle",
                volumeName = "external_primary",
                kind = MediaKind.IMAGE,
                mediaStoreId = id.toLong(),
                displayName = id.toString(),
                mimeType = "image/jpeg",
                width = 1,
                height = 1,
                durationMillis = 0,
                timelineInstant = id.toLong(),
                dateAdded = id.toLong(),
                generationModified = 1,
                size = 1,
                candidateAccessEpoch = epoch,
            )
        })
        assertTrue(publication.publishSnapshot("lifecycle", epoch, listOf(VolumeCheckpointEntity(
            volumeName = "external_primary",
            opaqueVersion = "v1",
            durableGeneration = 1,
            mounted = true,
            reconcileState = ReconcileState.READY,
            committedAccessEpoch = epoch,
        ))))
    }
}
