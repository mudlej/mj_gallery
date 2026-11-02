package com.mudlej.mjgallery.library

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LibraryMediaReadAuthorityTest {
    @Test fun `trash permits are separate from active permits and cannot authorize restored content`() = runBlocking {
        val fixture = Fixture()
        val trash = fixture.source.copy(context = MediaReadContext.TRASH)
        assertTrue(fixture.authority.authorize(trash).isLeft())
        fixture.row = fixture.row!!.copy(isTrashed = true)
        assertTrue(fixture.authority.authorize(trash).isRight())
        assertNull(fixture.authority.currentPermit(fixture.source))
        assertTrue(fixture.authority.authorize(fixture.source).isLeft())
        fixture.row = fixture.row!!.copy(isTrashed = false)
        assertTrue(fixture.authority.authorize(trash).isLeft())
        assertNull(fixture.authority.currentPermit(trash))
        assertTrue(fixture.authority.authorize(fixture.source).isRight())
    }

    @Test fun `a verified permit outlives its observers and shared observers avoid another provider query`() = runBlocking {
        val fixture = Fixture()
        assertNull(fixture.authority.currentPermit(fixture.source))
        val first = Channel<MediaReadPermit?>(Channel.UNLIMITED)
        val second = Channel<MediaReadPermit?>(Channel.UNLIMITED)
        val one = launch { fixture.authority.observe(fixture.source).collect { first.send(it) } }
        val permit = withTimeout(2000) { first.receive() }
        assertEquals(permit, fixture.authority.currentPermit(fixture.source))
        val two = launch { fixture.authority.observe(fixture.source).collect { second.send(it) } }
        assertEquals(permit, withTimeout(2000) { second.receive() })
        assertEquals(1, fixture.reads)
        fixture.snapshot.value = fixture.snapshot.value!!.copy(generationModified = 3)
        withTimeout(2000) { while (first.receive() != null) Unit }
        withTimeout(2000) { while (second.receive() != null) Unit }
        assertNull(fixture.authority.currentPermit(fixture.source))
        fixture.snapshot.value = fixture.snapshot.value!!.copy(generationModified = 2)
        assertEquals(permit, withTimeout(2000) { first.receive() })
        assertEquals(permit, withTimeout(2000) { second.receive() })
        one.cancel(); one.join()
        two.cancel(); two.join()
        val reads = fixture.reads
        assertEquals(permit, fixture.authority.currentPermit(fixture.source))
        assertEquals(reads, fixture.reads)
        assertNull(fixture.authority.currentPermit(fixture.source.copy(generationModified = 3)))
    }

    @Test fun `verified permits end with access epoch volume scope item revocation or failed verification`() = runBlocking {
        val selected = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        for (change in listOf<suspend (Fixture) -> Unit>(
            { it.state.value = it.ready.copy(visibility = LibraryVisibility(2, mapOf("external_primary" to "volume-v1"))) },
            { it.scope = selected; it.state.value = it.ready.copy(scope = selected) },
            { it.state.value = it.ready.copy(visibility = LibraryVisibility(1, mapOf("external_primary" to "volume-v2"))) },
            { it.state.value = it.ready.copy(visibility = LibraryVisibility(1, emptyMap())) },
            { it.scope = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED) },
            { it.state.value = LibraryState.Bootstrapping },
            { it.row = it.row!!.copy(generationModified = 3); it.authority.authorize(it.source); it.row = it.row!!.copy(generationModified = 2) },
            { fixture ->
                val events = Channel<MediaReadPermit?>(Channel.UNLIMITED)
                val job = launch { fixture.authority.observe(fixture.source).collect { events.send(it) } }
                assertNotNull(withTimeout(2000) { events.receive() })
                fixture.snapshot.value = null
                assertNull(withTimeout(2000) { events.receive() })
                job.cancel(); job.join()
            },
        )) {
            val fixture = Fixture()
            assertTrue(fixture.authority.authorize(fixture.source).isRight())
            assertNotNull(fixture.authority.currentPermit(fixture.source))
            change(fixture)
            assertNull(fixture.authority.currentPermit(fixture.source))
        }
    }

    @Test fun `the verified record is bounded`() = runBlocking {
        val fixture = Fixture()
        val sources = (1L..VERIFIED_READ_LIMIT + 1L).map {
            fixture.source.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, it).getOrNull()!!)
        }
        sources.forEach { assertTrue(fixture.authority.authorize(it).isRight()) }
        assertNull(fixture.authority.currentPermit(sources.first()))
        assertNotNull(fixture.authority.currentPermit(sources.last()))
    }

    @Test fun `an unrelated provider publication during validation does not revoke unchanged pixels`() = runBlocking {
        val fixture = Fixture()
        fixture.afterRead = { fixture.generation++; fixture.afterRead = {} }
        assertEquals(MediaReadPermit("volume-v1", 1), fixture.authority.authorize(fixture.source).getOrNull())
        assertEquals(2, fixture.reads)
    }

    @Test fun `access loss cancels pending display validation and cannot resurrect pixels`() = runBlocking {
        val fixture = Fixture()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        fixture.afterRead = { entered.complete(Unit); release.await() }
        val events = Channel<MediaReadPermit?>(Channel.UNLIMITED)
        val job = launch { fixture.authority.observe(fixture.source).collect { events.send(it) } }
        try {
            withTimeout(2000) { entered.await() }
            fixture.state.value = LibraryState.Denied(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
            assertNull(withTimeout(2000) { events.receive() })
            release.complete(Unit)
            repeat(5) { yield() }
            assertTrue(events.tryReceive().isFailure)
        } finally { job.cancel() }
    }

    @Test fun `display observation ignores unrelated publication but revokes changed sources and epochs`() = runBlocking {
        val fixture = Fixture()
        val events = Channel<MediaReadPermit?>(Channel.UNLIMITED)
        val job = launch { fixture.authority.observe(fixture.source).collect { events.send(it) } }
        try {
            assertEquals(MediaReadPermit("volume-v1", 1), withTimeout(2000) { events.receive() })
            val reads = fixture.reads
            fixture.state.value = fixture.ready.copy(presentationRevision = 2, refreshing = true)
            repeat(5) { yield() }
            assertTrue(events.tryReceive().isFailure)
            assertEquals(reads, fixture.reads)
            fixture.snapshot.value = fixture.snapshot.value!!.copy(generationModified = 3)
            assertNull(withTimeout(2000) { events.receive() })
            fixture.snapshot.value = fixture.snapshot.value!!.copy(generationModified = 2)
            assertEquals(MediaReadPermit("volume-v1", 1), withTimeout(2000) { events.receive() })
            fixture.state.value = fixture.ready.copy(visibility = LibraryVisibility(2, emptyMap()))
            assertNull(withTimeout(2000) { events.receive() })
        } finally { job.cancel() }
    }

    @Test fun `provider mutation after exact row capture cannot authorize stale pixels`() = runBlocking {
        val fixture = Fixture()
        fixture.afterRead = { fixture.generation++ }
        assertEquals(MediaReadFailure.CHANGED, fixture.authority.authorize(fixture.source).leftOrNull())
    }

    @Test fun `permit requires current source version and survives unrelated publication`() = runBlocking {
        val fixture = Fixture()
        assertEquals(MediaReadPermit("volume-v1", 1), fixture.authority.authorize(fixture.source).getOrNull())
        fixture.state.value = fixture.ready.copy(presentationRevision = 2)
        assertTrue(fixture.authority.authorize(fixture.source).isRight())
        fixture.row = fixture.row!!.copy(generationModified = 3)
        assertEquals(MediaReadFailure.CHANGED, fixture.authority.authorize(fixture.source).leftOrNull())
        fixture.row = fixture.row!!.copy(generationModified = 2, size = 11)
        assertEquals(MediaReadFailure.CHANGED, fixture.authority.authorize(fixture.source).leftOrNull())
    }

    @Test fun `revocation deletion inactive rows and provider reset deny cached pixels`() = runBlocking {
        for (change in listOf<(Fixture) -> Unit>(
            { it.scope = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED) },
            { it.row = null },
            { it.row = it.row!!.copy(isPending = true) },
            { it.row = it.row!!.copy(isTrashed = true) },
            { it.version = "rebuilt-provider" },
            { it.state.value = LibraryState.Bootstrapping },
            { it.state.value = it.ready.copy(visibility = LibraryVisibility(1, emptyMap())) },
        )) {
            val fixture = Fixture()
            change(fixture)
            assertTrue(fixture.authority.authorize(fixture.source).isLeft())
        }
    }

    @Test fun `selected access is checked against provider and races cannot publish`() = runBlocking {
        val fixture = Fixture()
        fixture.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        fixture.state.value = fixture.ready.copy(scope = fixture.scope)
        assertTrue(fixture.authority.authorize(fixture.source).isRight())
        fixture.afterRead = { fixture.row = null; fixture.generation++ }
        assertTrue(fixture.authority.authorize(fixture.source).isLeft())
        val racing = Fixture()
        racing.afterRead = { racing.state.value = racing.ready.copy(visibility = LibraryVisibility(2, mapOf("external_primary" to "volume-v1"))) }
        assertTrue(racing.authority.authorize(racing.source).isLeft())
    }

    @Test fun `provider failure fails closed and cancellation propagates`() = runBlocking<Unit> {
        val fixture = Fixture()
        fixture.failed = true
        assertEquals(MediaReadFailure.TEMPORARY, fixture.authority.authorize(fixture.source).leftOrNull())
        fixture.afterRead = { throw CancellationException("cancelled") }
        assertThrows(CancellationException::class.java) { runBlocking { fixture.authority.authorize(fixture.source) } }
    }

    private class Fixture : MediaStoreGateway, MediaPermissionGateway {
        var scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val ready = LibraryState.Ready(scope, 1, 1, visibility = LibraryVisibility(1, mapOf("external_primary" to "volume-v1")))
        val state = MutableStateFlow<LibraryState>(ready)
        val source = MediaReadIdentity(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!, 2, 10)
        var row: StagedMedia? = StagedMedia("external_primary", MediaKind.IMAGE, 1, "Pictures/", "one.jpg", "image/jpeg",
            10, 10, 0, 1, 1, 2, 10)
        var version = "volume-v1"
        var generation = 2L
        var reads = 0
        var failed = false
        var afterRead: suspend () -> Unit = {}
        val snapshot = MutableStateFlow<com.mudlej.mjgallery.library.db.PreviewReadSnapshot?>(
            com.mudlej.mjgallery.library.db.PreviewReadSnapshot(2, 10, 1, version))
        val authority = LibraryMediaReadAuthority(state, this, this) { snapshot }
        override fun currentScope() = scope
        override suspend fun queryExact(key: MediaKey): Either<MediaStoreFailure, StagedMedia?> {
            reads++
            val captured = row
            afterRead()
            return if (failed) MediaStoreFailure.ProviderUnavailable(key.volumeName).left() else captured.right()
        }
        override suspend fun currentFence(volumeNames: Set<String>) = SnapshotFence(mapOf("external_primary" to VolumeFence(version, generation))).right()
        override suspend fun stageFullReplacement(volumeNames: Set<String>, scope: MediaAccessScope, runSink: SnapshotRunSink):
            Either<MediaStoreFailure, SnapshotFence> = error("Not a synchronization operation")
        override suspend fun stageCanonicalDelta(volumeName: String, scope: MediaAccessScope, opaqueVersion: String,
            durableGeneration: Long, runSink: SnapshotRunSink): Either<MediaStoreFailure, VolumeFence> = error("Not a synchronization operation")
    }
}
