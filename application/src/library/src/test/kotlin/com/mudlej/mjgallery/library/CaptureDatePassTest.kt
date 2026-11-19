package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.localCaptureMillis
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.IndexedDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureDatePassTest {
    private val volume = "external_primary"
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val selected = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
    private val now = 1_750_000_000_000L
    private val added = 1_700_000_000L
    private val fileTime = added * 1_000L
    private val wall = 1_500_000_000_000L
    private val state = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
    private val source = FakeDateSource()
    private val store = FakeDateStore(volume, fileTime)
    private var scope = full
    private var zone: ZoneId = ZoneOffset.UTC
    private lateinit var resolver: CaptureDateResolver
    private var process: Job? = null

    @Test
    fun `a camera date taken with milliseconds agrees with its whole second exif time`() = runTest {
        source.images[volume] = listOf(row(1, taken = wall + 347))
        source.dates[1] = EmbeddedCaptureDate(wall, weak = false)
        store.index[1] = IndexedDate(1, wall + 347, 7)
        start()
        ready()

        assertEquals(listOf(1L), source.probed)
        assertTrue(store.pending.isEmpty())
        assertEquals(0, resolver.pending.value)
    }

    @Test
    fun `a new process continues from the generation the last complete pass covered`() = runTest {
        source.images[volume] = listOf(row(1), row(2))
        source.dates[1] = EmbeddedCaptureDate(wall, weak = false)
        source.dates[2] = null
        start()
        ready()
        assertEquals(listOf(Query(MediaKind.IMAGE, null)), source.queries)
        assertEquals(1, store.wholeCacheReads)

        source.images[volume] = listOf(row(1), row(2), row(3, generation = 9))
        source.dates[3] = null
        start()
        ready()
        assertEquals(Query(MediaKind.IMAGE, 7L), source.queries.last())
        assertEquals(1, store.wholeCacheReads)
        assertEquals(listOf(1L, 2L, 3L), source.probed)

        start()
        ready(versions = mapOf(volume to "v2"))
        assertEquals(Query(MediaKind.IMAGE, null), source.queries.last())
        assertEquals(2, store.wholeCacheReads)
    }

    @Test
    fun `a failed file read is read again by the next process but not again and again in this one`() = runTest {
        source.images[volume] = listOf(row(1), row(2, generation = 9))
        source.dates[1] = EmbeddedCaptureDate(wall, weak = false)
        start()
        ready()
        assertEquals(listOf(1L, 2L), source.probed)
        assertEquals(8L, store.passes.getValue(volume).passGeneration)

        ready(revision = 2)
        assertEquals(Query(MediaKind.IMAGE, 8L), source.queries.last())
        assertEquals(listOf(1L, 2L), source.probed)

        source.dates[2] = EmbeddedCaptureDate(wall, weak = false)
        start()
        ready()
        assertEquals(listOf(1L, 2L, 2L), source.probed)
        assertEquals(9L, store.passes.getValue(volume).passGeneration)
    }

    @Test
    fun `a zone change while the first full pass is unfinished queues nothing for videos or images without exif`() = runTest {
        store.passes.clear()
        val taken = 1_600_000_000_000L
        val plus3 = ZoneOffset.ofHours(3)
        source.images[volume] = listOf(row(1, taken = taken), row(2, taken = taken))
        source.videos[volume] = listOf(row(3, kind = MediaKind.VIDEO, taken = taken))
        source.dates[1] = null
        source.dates[2] = null
        (1L..3L).forEach { store.index[it] = IndexedDate(it, localCaptureMillis(taken, plus3), 7) }
        source.onProbe = { state.value = (state.value as LibraryState.Ready).copy(refreshing = true) }
        zone = plus3
        start()
        ready()
        assertFalse(store.ruleCurrent(volume))

        source.onProbe = {}
        zone = ZoneOffset.UTC
        ready(revision = 2)
        assertTrue(store.ruleCurrent(volume))
        assertTrue(store.pending.isEmpty())
        assertEquals(0, resolver.pending.value)
        assertTrue(source.queries.none { it.kind == MediaKind.VIDEO })
    }

    @Test
    fun `selected photos access keeps the dates of every unselected image`() = runTest {
        store.cache[volume] = (1L..3L).associateWith { entity(it, wall) }.toMutableMap()
        source.images[volume] = listOf(row(1))
        scope = selected
        start()
        ready(readyScope = selected)

        assertEquals(setOf(1L, 2L, 3L), store.cache.getValue(volume).keys)
        assertTrue(source.probed.isEmpty())
    }

    @Test
    fun `a complete pass that sees no images keeps the cache and does not count as done`() = runTest {
        store.passes.clear()
        store.cache[volume] = (1L..3L).associateWith { entity(it, wall) }.toMutableMap()
        start()
        ready()

        assertEquals(setOf(1L, 2L, 3L), store.cache.getValue(volume).keys)
        assertFalse(store.ruleCurrent(volume))
    }

    private fun TestScope.start() {
        process?.cancel()
        process = Job(backgroundScope.coroutineContext[Job])
        resolver = CaptureDateResolver(
            state = state,
            republish = {},
            permissions = object : MediaPermissionGateway {
                override fun currentScope() = scope
            },
            mounts = object : MountedVolumeGateway {
                override suspend fun currentSpecificVolumes() = setOf(volume)
            },
            source = source,
            store = store,
            worker = StandardTestDispatcher(testScheduler),
            nowMillis = { now },
            zone = { zone },
            settleMillis = 0,
        )
        resolver.start(CoroutineScope(backgroundScope.coroutineContext + process!!))
    }

    private fun TestScope.ready(
        revision: Long = 1,
        readyScope: MediaAccessScope = full,
        versions: Map<String, String> = mapOf(volume to "v1"),
    ) {
        state.value = LibraryState.Ready(readyScope, 0, revision, refreshing = false, visibility = LibraryVisibility(1, versions))
        testScheduler.runCurrent()
    }

    private fun row(id: Long, taken: Long = 0, generation: Long = 7, kind: MediaKind = MediaKind.IMAGE) =
        DateRow(kind, id, "photo.jpg", if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4", 10, taken, added + 500, added, generation)

    private fun entity(id: Long, instant: Long?) = CaptureDateEntity(volume, MediaKind.IMAGE, id, added + 500, 10, instant, false)
}
