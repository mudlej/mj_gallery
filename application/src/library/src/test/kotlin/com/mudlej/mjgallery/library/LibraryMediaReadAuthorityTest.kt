package com.mudlej.mjgallery.library

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LibraryMediaReadAuthorityTest {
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
        fixture.afterRead = { fixture.row = null }
        assertTrue(fixture.authority.authorize(fixture.source).isLeft())
        val racing = Fixture()
        racing.afterRead = { racing.state.value = racing.ready.copy(visibility = LibraryVisibility(2, mapOf("external_primary" to "volume-v1"))) }
        assertTrue(racing.authority.authorize(racing.source).isLeft())
    }

    @Test fun `provider failure fails closed and cancellation propagates`() = runBlocking<Unit> {
        val fixture = Fixture()
        fixture.failed = true
        assertTrue(fixture.authority.authorize(fixture.source).isLeft())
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
        var failed = false
        var afterRead: () -> Unit = {}
        val authority = LibraryMediaReadAuthority(state, this, this)
        override fun currentScope() = scope
        override suspend fun queryExact(key: MediaKey): Either<MediaStoreFailure, StagedMedia?> {
            afterRead()
            return if (failed) MediaStoreFailure.ProviderUnavailable(key.volumeName).left() else row.right()
        }
        override suspend fun currentFence(volumeNames: Set<String>) = SnapshotFence(mapOf("external_primary" to VolumeFence(version, 2))).right()
        override suspend fun stageFullReplacement(volumeNames: Set<String>, scope: MediaAccessScope, runSink: SnapshotRunSink):
            Either<MediaStoreFailure, SnapshotFence> = error("Not a synchronization operation")
        override suspend fun stageCanonicalDelta(volumeName: String, scope: MediaAccessScope, opaqueVersion: String,
            durableGeneration: Long, runSink: SnapshotRunSink): Either<MediaStoreFailure, VolumeFence> = error("Not a synchronization operation")
    }
}
