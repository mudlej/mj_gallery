package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.localCaptureMillis
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureDateResolverTest {
    private val volume = "external_primary"
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val now = 1_750_000_000_000L
    private val added = 1_700_000_000L
    private val fileTime = added * 1_000L
    private val embedded = 1_500_000_000_000L
    private val state = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
    private val source = Source()
    private val store = Store()
    private var scope = full
    private var mounted = setOf(volume)
    private var republished = 0
    private var zone: ZoneId = ZoneOffset.UTC
    private lateinit var resolver: CaptureDateResolver

    @Test
    fun `a pass reads every image and only lists the dates a file decided without touching the index`() = runTest {
        source.images[volume] = listOf(row(1), row(2, name = "IMG_20240315_143022.jpg"), row(3), row(4))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        source.dates[2] = EmbeddedCaptureDate(embedded, weak = true)
        source.dates[3] = null
        start()
        ready()

        assertEquals(listOf(1L, 2L, 3L, 4L), source.probed)
        assertEquals(
            mapOf(1L to entity(1, embedded, false), 2L to entity(2, embedded, true), 3L to entity(3, null, false)),
            store.cache.getValue(volume),
        )
        assertEquals(mapOf(1L to PendingDateEntity(volume, MediaKind.IMAGE, 1, 7, embedded)), store.pending)
        assertEquals(fileTime, store.index.getValue(1).timelineInstant)
        assertEquals(1, resolver.pending.value)
        assertEquals(0, republished)
        assertEquals(0, store.applies)
        assertEquals(listOf(Query(MediaKind.IMAGE, null)), source.queries)
    }

    @Test
    fun `a dated photo taken in another zone is corrected to its wall clock with or without an offset tag`() = runTest {
        val losAngeles = ZoneId.of("America/Los_Angeles")
        zone = losAngeles
        val taken = LocalDateTime.of(2025, 5, 4, 1, 0).atZone(ZoneId.of("America/New_York")).toInstant().toEpochMilli()
        val wall = LocalDateTime.of(2025, 5, 4, 1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        source.images[volume] = listOf(row(1, taken = taken), row(2, taken = taken), row(3, taken = taken))
        source.dates[1] = EmbeddedCaptureDate(wall, weak = false, offsetSeconds = -4 * 3_600)
        source.dates[2] = EmbeddedCaptureDate(wall, weak = false)
        source.dates[3] = EmbeddedCaptureDate(wall, weak = true)
        (1L..3L).forEach { store.index[it] = IndexedDate(it, localCaptureMillis(taken, losAngeles), 7) }
        start()
        ready()

        assertEquals(LocalDateTime.of(2025, 5, 3, 22, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), store.index.getValue(1).timelineInstant)
        assertEquals(listOf(1L, 2L, 3L), source.probed)
        assertEquals(mapOf(1L to wall, 2L to wall), store.pending.mapValues { it.value.timelineInstant })
        assertEquals(-4 * 3_600, store.cache.getValue(volume).getValue(1).offsetSeconds)
        assertNull(store.cache.getValue(volume).getValue(2).offsetSeconds)
    }

    @Test
    fun `a zone change stages nothing for items already indexed with their local time`() = runTest {
        val losAngeles = ZoneId.of("America/Los_Angeles")
        val taken = LocalDateTime.of(2025, 5, 4, 1, 0).atZone(losAngeles).toInstant().toEpochMilli()
        val wall = LocalDateTime.of(2025, 5, 4, 1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        source.images[volume] = listOf(row(1, taken = taken), row(2, taken = taken), row(3))
        source.dates[1] = EmbeddedCaptureDate(wall, weak = false)
        source.dates[2] = null
        source.dates[3] = null
        store.index[1] = IndexedDate(1, wall, 7)
        store.index[2] = IndexedDate(2, wall, 7)
        store.index[3] = IndexedDate(3, localCaptureMillis(fileTime, losAngeles), 7)
        zone = ZoneId.of("America/New_York")
        start()
        ready()

        assertEquals(listOf(1L, 2L, 3L), source.probed)
        assertTrue(store.pending.isEmpty())
        assertEquals(0, resolver.pending.value)
    }

    @Test
    fun `the count is published only when the whole pass has finished`() = runTest {
        source.images[volume] = (1L..900L).map { row(it) }
        (1L..900L).forEach { source.dates[it] = EmbeddedCaptureDate(embedded, weak = false) }
        val seen = ArrayList<Int>()
        source.onProbe = { seen += resolver.pending.value }
        start()
        ready()

        assertEquals(listOf(400, 400, 100), store.savedPendingSizes)
        assertTrue(seen.all { it == 0 })
        assertEquals(900, resolver.pending.value)
        assertEquals(0, republished)
    }

    @Test
    fun `valid cache entries skip the file read and stale or skipped rows follow their own path`() = runTest {
        source.images[volume] = listOf(
            row(1), row(2), row(3, size = 99), row(4, mime = "image/GIF"),
            row(5, mime = "image/bmp"), row(6, mime = "image/svg+xml"),
        )
        store.cache[volume] = mutableMapOf(
            1L to entity(1, embedded, false), 2L to entity(2, null, false), 3L to entity(3, embedded, false),
            9L to entity(9, embedded, false),
        )
        source.dates[3] = null
        start()
        ready()

        assertEquals(listOf(3L), source.probed)
        assertEquals(setOf(1L, 2L, 3L), store.cache.getValue(volume).keys)
        assertNull(store.cache.getValue(volume).getValue(3).localMillis)
        assertEquals(99L, store.cache.getValue(volume).getValue(3).size)
        assertEquals(setOf(1L), store.pending.keys)
    }

    @Test
    fun `later passes only read newer generations and do not prune`() = runTest {
        source.images[volume] = listOf(row(1))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        start()
        ready()
        store.cache.getValue(volume)[50] = entity(50, embedded, false)
        source.images[volume] = listOf(row(1), row(2, generation = 9))
        source.dates[2] = null
        ready(revision = 5)

        assertEquals(listOf(1L, 2L), source.probed)
        assertEquals(Query(MediaKind.IMAGE, 7L), source.queries.last())
        assertTrue(50L in store.cache.getValue(volume))
        ready(revision = 6)
        assertEquals(Query(MediaKind.IMAGE, 9L), source.queries.last())
    }

    @Test
    fun `denied images refreshing libraries and failed reads leave no trace`() = runTest {
        source.images[volume] = listOf(row(1))
        store.cache[volume] = mutableMapOf(9L to entity(9, embedded, false))
        start()
        state.value = LibraryState.Denied(full)
        testScheduler.runCurrent()
        ready(refreshing = true)
        assertTrue(source.queries.isEmpty())

        scope = MediaAccessScope(MediaGrant.DENIED, MediaGrant.FULL)
        ready(revision = 2, readyScope = scope)
        assertTrue(source.queries.isEmpty())
        assertTrue(9L in store.cache.getValue(volume))

        scope = full
        mounted = emptySet()
        ready(revision = 3)
        assertTrue(source.queries.isEmpty())

        mounted = setOf(volume)
        ready(revision = 4)
        assertEquals(listOf(1L), source.probed)
        assertTrue(store.cache[volume].isNullOrEmpty())
        assertTrue(store.pending.isEmpty())
        assertEquals(0, resolver.pending.value)
        assertEquals(0, republished)
    }

    @Test
    fun `a changed date rule compares every image and video once and survives an interrupted pass`() = runTest {
        store.ruleCurrent.clear()
        source.images[volume] = listOf(row(1), row(2, taken = 1_600_000_000_000L), row(3, name = "IMG_20240315_143022.jpg"))
        source.videos[volume] = listOf(row(4, kind = MediaKind.VIDEO, name = "VID_20240315_143022.mp4"))
        source.dates[1] = null
        source.dates[3] = null
        store.index[2] = IndexedDate(2, fileTime, 7)
        store.index[3] = IndexedDate(3, 1_710_513_022_000L, 7)
        source.onProbe = { state.value = (state.value as LibraryState.Ready).copy(refreshing = true) }
        start()
        ready()
        assertFalse(volume in store.ruleCurrent)
        assertEquals(0, resolver.pending.value)

        source.onProbe = {}
        ready(revision = 2)
        assertEquals(
            listOf(Query(MediaKind.IMAGE, null), Query(MediaKind.VIDEO, null)),
            source.queries.takeLast(2),
        )
        assertEquals(
            mapOf(
                2L to PendingDateEntity(volume, MediaKind.IMAGE, 2, 7, 1_600_000_000_000L),
                4L to PendingDateEntity(volume, MediaKind.VIDEO, 4, 7, 1_710_513_022_000L),
            ),
            store.pending,
        )
        assertTrue(volume in store.ruleCurrent)
        assertEquals(2, resolver.pending.value)

        ready(revision = 3)
        assertEquals(Query(MediaKind.IMAGE, 7L), source.queries.last())
    }

    @Test
    fun `a refresh that starts mid pass publishes nothing and the next pass restarts complete`() = runTest {
        source.images[volume] = (1L..3L).map { row(it) }
        (1L..3L).forEach { source.dates[it] = EmbeddedCaptureDate(embedded, weak = false) }
        source.onProbe = { if (source.probed.size == 2) state.value = (state.value as LibraryState.Ready).copy(refreshing = true) }
        start()
        ready()
        assertEquals(0, resolver.pending.value)

        source.onProbe = {}
        ready(revision = 2)
        assertEquals(listOf(Query(MediaKind.IMAGE, null), Query(MediaKind.IMAGE, null)), source.queries)
        assertEquals(3, source.probed.size)
        assertEquals(3, resolver.pending.value)
    }

    @Test
    fun `applying moves the list into the index in one step republishes once and rechecks from the cache`() = runTest {
        source.images[volume] = listOf(row(1), row(2))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        source.dates[2] = null
        start()
        ready()
        assertEquals(1, resolver.pending.value)

        resolver.applyNow()
        testScheduler.runCurrent()

        assertEquals(embedded, store.index.getValue(1).timelineInstant)
        assertEquals(1, republished)
        assertEquals(0, resolver.pending.value)
        assertTrue(store.pending.isEmpty())
        assertEquals(Query(MediaKind.IMAGE, null), source.queries.last())
        assertEquals(2, source.queries.size)
        assertEquals(listOf(1L, 2L), source.probed)

        resolver.applyNow()
        testScheduler.runCurrent()
        assertEquals(1, store.applies)
        assertEquals(1, republished)
    }

    @Test
    fun `the first ready state of a process applies what an earlier run left even while refreshing`() = runTest {
        store.pending[1] = PendingDateEntity(volume, MediaKind.IMAGE, 1, 7, embedded)
        start()
        ready(refreshing = true)

        assertEquals(embedded, store.index.getValue(1).timelineInstant)
        assertEquals(1, republished)
        assertTrue(source.queries.isEmpty())
    }

    @Test
    fun `a file date found before the sync indexed the row waits and is counted once the row arrives`() = runTest {
        source.images[volume] = listOf(row(1))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        store.index.remove(1)
        start()
        ready()
        assertEquals(setOf(1L), store.pending.keys)
        assertEquals(0, resolver.pending.value)

        store.index[1] = IndexedDate(1, fileTime, 7)
        ready(revision = 2)
        assertEquals(1, resolver.pending.value)
        assertEquals(1, source.probed.size)
    }

    @Test
    fun `a defect in the store is not swallowed`() {
        val failure = assertThrows(IllegalStateException::class.java) {
            runTest {
                source.images[volume] = listOf(row(1))
                source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
                store.failSave = true
                start()
                ready()
            }
        }
        assertEquals("defect", failure.message)
    }

    @Test
    fun `an apply refused outside a ready phase moves nothing and keeps the list for the next pass`() = runTest {
        source.images[volume] = listOf(row(1))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        start()
        ready()
        assertEquals(1, resolver.pending.value)

        store.phaseReady = false
        resolver.applyNow()
        testScheduler.runCurrent()
        assertEquals(1, store.applies)
        assertEquals(setOf(1L), store.pending.keys)
        assertEquals(fileTime, store.index.getValue(1).timelineInstant)
        assertEquals(0, republished)
        assertEquals(0, resolver.pending.value)

        store.phaseReady = true
        ready(revision = 2)
        assertEquals(1, resolver.pending.value)
        resolver.applyNow()
        testScheduler.runCurrent()
        assertEquals(embedded, store.index.getValue(1).timelineInstant)
        assertEquals(0, resolver.pending.value)
        assertEquals(1, republished)
    }

    @Test
    fun `an apply for another epoch is refused and the count stays`() = runTest {
        source.images[volume] = listOf(row(1))
        source.dates[1] = EmbeddedCaptureDate(embedded, weak = false)
        start()
        ready()
        store.epoch = 2
        resolver.applyNow()
        testScheduler.runCurrent()
        assertEquals(setOf(1L), store.pending.keys)
        assertEquals(0, republished)

        ready(revision = 2, epoch = 2)
        assertEquals(1, resolver.pending.value)
    }

    @Test
    fun `nothing pending skips the count`() = runTest {
        source.images[volume] = listOf(row(1))
        source.dates[1] = null
        start()
        ready()
        assertEquals(0, resolver.pending.value)
        assertEquals(0, store.counts)
    }

    @Test
    fun `the first pass waits for startup to settle`() = runTest {
        source.images[volume] = listOf(row(1))
        start(settleMillis = 3_000)
        ready()
        assertTrue(source.queries.isEmpty())
        testScheduler.advanceTimeBy(3_001)
        testScheduler.runCurrent()
        assertEquals(1, source.queries.size)
    }

    private fun TestScope.start(settleMillis: Long = 0) {
        resolver = CaptureDateResolver(
            state = state,
            republish = {
                republished++
                val ready = state.value as LibraryState.Ready
                state.value = ready.copy(presentationRevision = ready.presentationRevision + 100)
            },
            permissions = object : MediaPermissionGateway {
                override fun currentScope() = scope
            },
            mounts = object : MountedVolumeGateway {
                override suspend fun currentSpecificVolumes() = mounted
            },
            source = source,
            store = store,
            worker = StandardTestDispatcher(testScheduler),
            nowMillis = { now },
            zone = { zone },
            settleMillis = settleMillis,
        )
        resolver.start(backgroundScope)
    }

    private fun TestScope.ready(
        revision: Long = 1,
        refreshing: Boolean = false,
        readyScope: MediaAccessScope = full,
        epoch: Long = 1,
    ) {
        state.value = LibraryState.Ready(
            readyScope, 0, revision, refreshing = refreshing, visibility = LibraryVisibility(epoch, mapOf(volume to "v1")),
        )
        testScheduler.runCurrent()
    }

    private fun row(
        id: Long,
        name: String = "photo.jpg",
        mime: String = "image/jpeg",
        size: Long = 10,
        generation: Long = 7,
        taken: Long = 0,
        kind: MediaKind = MediaKind.IMAGE,
    ) = DateRow(kind, id, name, mime, size, taken, added + 500, added, generation)

    private fun entity(id: Long, instant: Long?, weak: Boolean) =
        CaptureDateEntity(volume, MediaKind.IMAGE, id, added + 500, 10, instant, weak)

    private data class Query(val kind: MediaKind, val generationAfter: Long?)

    private inner class Source : CaptureDateSource {
        val images = HashMap<String, List<DateRow>>()
        val videos = HashMap<String, List<DateRow>>()
        val dates = HashMap<Long, EmbeddedCaptureDate?>()
        val queries = ArrayList<Query>()
        val probed = ArrayList<Long>()
        var onProbe: () -> Unit = {}

        override fun rows(volumeName: String, kind: MediaKind, generationAfter: Long?): List<DateRow>? {
            queries += Query(kind, generationAfter)
            return (if (kind == MediaKind.IMAGE) images else videos)[volumeName].orEmpty().filter {
                generationAfter == null || it.generationModified > generationAfter
            }
        }

        override fun probe(volumeName: String, mediaStoreId: Long, nowMillis: Long): CaptureProbe {
            probed += mediaStoreId
            onProbe()
            return if (mediaStoreId in dates) CaptureProbe.Read(dates[mediaStoreId]) else CaptureProbe.Failed
        }
    }

    private inner class Store : CaptureDateStore {
        val cache = HashMap<String, MutableMap<Long, CaptureDateEntity>>()
        val pending = HashMap<Long, PendingDateEntity>()
        val index = HashMap<Long, IndexedDate>().apply { (1L..1_000L).forEach { put(it, IndexedDate(it, fileTime, 7)) } }
        val ruleCurrent = hashSetOf(volume)
        val savedPendingSizes = ArrayList<Int>()
        var applies = 0
        var counts = 0
        var failSave = false
        var epoch = 1L
        var phaseReady = true

        override suspend fun cached(volumeName: String, mediaStoreIds: List<Long>?): Map<Long, CaptureDateEntity> =
            cache[volumeName].orEmpty().filterKeys { mediaStoreIds == null || it in mediaStoreIds }

        override suspend fun prune(volumeName: String, mediaStoreIds: List<Long>) {
            cache[volumeName]?.keys?.removeAll(mediaStoreIds.toSet())
        }

        override suspend fun indexed(volumeName: String, kind: MediaKind, epoch: Long, mediaStoreIds: List<Long>) =
            index.filterKeys { it in mediaStoreIds }

        override suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>) {
            check(!failSave) { "defect" }
            cache.forEach { this.cache.getOrPut(it.volumeName, ::HashMap)[it.mediaStoreId] = it }
            if (pending.isNotEmpty()) savedPendingSizes += pending.size
            pending.forEach { this.pending[it.mediaStoreId] = it }
        }

        override suspend fun ruleCurrent(volumeName: String) = volumeName in ruleCurrent

        override suspend fun markRuleCurrent(volumeName: String) {
            ruleCurrent += volumeName
        }

        override suspend fun hasPending() = pending.isNotEmpty()

        override suspend fun visiblePendingCount(epoch: Long): Int {
            counts++
            return if (epoch == this.epoch && phaseReady) pending.values.count(::effective) else 0
        }

        override suspend fun applyPending(epoch: Long): Boolean {
            applies++
            if (epoch != this.epoch || !phaseReady) return false
            val moved = pending.values.filter(::effective)
            moved.forEach { index[it.mediaStoreId] = IndexedDate(it.mediaStoreId, it.timelineInstant, it.generationModified) }
            pending.clear()
            return moved.isNotEmpty()
        }

        private fun effective(row: PendingDateEntity) = index[row.mediaStoreId]?.let {
            it.generationModified == row.generationModified && it.timelineInstant != row.timelineInstant
        } == true
    }
}
