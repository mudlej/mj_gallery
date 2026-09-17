package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import arrow.core.left
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumCatalogGeneration
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumCatalogTarget
import com.mudlej.mjgallery.library.AlbumContentGeneration
import com.mudlej.mjgallery.library.AlbumContentTarget
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.library.AlbumReaderFailure
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumViewModelRaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun refreshActivityDoesNotRestartPendingReadsOrReplaceCachedPages() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1).copy(refreshing = true))
        val reader = DelayedReader().apply { blockRevision = 1 }
        val store = ViewModelStore()
        lateinit var catalog: AlbumsViewModel
        lateinit var detail: AlbumDetailViewModel
        onMain {
            catalog = AlbumsViewModel(library, reader, SavedStateHandle())
            detail = AlbumDetailViewModel(library, reader, SavedStateHandle())
            store.put("catalog-refresh", catalog)
            store.put("detail-refresh", detail)
            detail.attach(ALBUM)
        }
        try {
            withTimeout(5_000) {
                reader.catalogStarted.await()
                reader.detailStarted.await()
            }
            onMain { library.value = ready(1) }
            reader.releaseCatalog.complete(Unit)
            reader.releaseDetail.complete(Unit)
            val catalogBefore = awaitCatalog(catalog, 1)
            val detailBefore = awaitDetail(detail, 1)
            assertFalse((catalogBefore.state as AlbumsScreenState.Content).refreshing)
            assertFalse((detailBefore.state as AlbumDetailScreenState.Content).refreshing)

            library.value = ready(1).copy(refreshing = true)
            withTimeout(5_000) {
                catalog.presentation.first { (it.state as? AlbumsScreenState.Content)?.refreshing == true }
                detail.presentation.first { (it.state as? AlbumDetailScreenState.Content)?.refreshing == true }
            }
            assertSame(catalogBefore.pages, catalog.presentation.value.pages)
            assertSame(detailBefore.pages, detail.presentation.value.pages)

            library.value = ready(1).copy(refreshFailed = true)
            withTimeout(5_000) {
                catalog.presentation.first {
                    (it.state as? AlbumsScreenState.Content)?.let { it.refreshFailed && !it.refreshing } == true
                }
                detail.presentation.first {
                    (it.state as? AlbumDetailScreenState.Content)?.let { it.refreshFailed && !it.refreshing } == true
                }
            }
            assertEquals(1, reader.catalogCalls.get())
            assertEquals(1, reader.albumTargets.size)
            assertSame(catalogBefore.pages, catalog.presentation.value.pages)
            assertSame(detailBefore.pages, detail.presentation.value.pages)

            library.value = LibraryState.Denied(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
            withTimeout(5_000) {
                catalog.presentation.first { it.state is AlbumsScreenState.PermissionRequired }
                detail.presentation.first { it.state is AlbumDetailScreenState.PermissionRequired }
            }
            Unit
        } finally {
            reader.releaseCatalog.complete(Unit)
            reader.releaseDetail.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun catalogRetiresChangedGenerationBeforeReadAndCancelledReadCannotReturn() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumsViewModel
        onMain {
            model = AlbumsViewModel(library, reader, SavedStateHandle())
            store.put("albums", model)
        }
        val installed = CopyOnWriteArrayList<Long>()
        val observations = launch {
            model.presentation.collect { presentation ->
                (presentation.state as? AlbumsScreenState.Content)
                    ?.identity?.presentationRevision?.let(installed::add)
            }
        }
        try {
            awaitCatalog(model, 1)
            reader.revision = 2
            reader.blockRevision = 2
            library.value = ready(2)
            reader.catalogStarted.await()
            assertEquals(AlbumsScreenState.Opening, model.presentation.value.state)

            reader.revision = 3
            library.value = ready(3)
            reader.releaseCatalog.complete(Unit)
            awaitCatalog(model, 3)

            assertTrue(2L !in installed)
            assertEquals(3L, (model.presentation.value.state as AlbumsScreenState.Content)
                .identity.presentationRevision)
        } finally {
            observations.cancelAndJoin()
            onMain { store.clear() }
        }
    }

    @Test
    fun detailRetainsSafeChangedGenerationUntilTheMatchingReplacementArrives() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = VISIBILITY))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumDetailViewModel
        onMain {
            model = AlbumDetailViewModel(library, reader, SavedStateHandle())
            store.put("album-detail", model)
            model.attach(ALBUM)
        }
        val installed = CopyOnWriteArrayList<Long>()
        val observations = launch {
            model.presentation.collect { presentation ->
                (presentation.state as? AlbumDetailScreenState.Content)
                    ?.identity?.presentationRevision?.let(installed::add)
            }
        }
        try {
            val before = awaitDetail(model, 1)
            reader.revision = 2
            reader.blockRevision = 2
            library.value = ready(2).copy(visibility = VISIBILITY)
            reader.detailStarted.await()
            val pending = model.presentation.value.state as AlbumDetailScreenState.Content
            assertEquals(1L, pending.identity.presentationRevision)
            assertTrue(pending.outdated)
            assertTrue(pending.refreshing)
            assertSame(before.pages, model.presentation.value.pages)

            reader.revision = 3
            library.value = ready(3).copy(visibility = VISIBILITY)
            reader.releaseDetail.complete(Unit)
            awaitDetail(model, 3)

            assertTrue(2L !in installed)
            assertEquals(3L, (model.presentation.value.state as AlbumDetailScreenState.Content)
                .identity.presentationRevision)
        } finally {
            observations.cancelAndJoin()
            onMain { store.clear() }
        }
    }

    @Test
    fun detailImmediatelyRetiresCachedContentWhenAnyAuthorityIdentityOrTimeZoneFenceChanges() = runBlocking {
        val changedScope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.FULL)
        val scenarios: List<(MutableStateFlow<LibraryState>, AlbumDetailViewModel, DelayedReader) -> Unit> = listOf(
            { library, _, reader ->
                reader.revision = 2
                reader.blockRevision = 2
                library.value = ready(2).copy(scope = changedScope, visibility = VISIBILITY)
            },
            { library, _, reader ->
                reader.revision = 2
                reader.blockRevision = 2
                library.value = ready(2).copy(visibility = VISIBILITY.copy(accessEpoch = 2))
            },
            { library, _, reader ->
                reader.revision = 2
                reader.blockRevision = 2
                library.value = ready(2).copy(visibility = VISIBILITY.copy(
                    volumeVersions = mapOf("external_primary" to "v2"),
                ))
            },
            { _, model, reader ->
                reader.blockRevision = 1
                model.attach(AlbumId("external_primary", "Pictures/Other/"))
            },
            { _, model, reader ->
                reader.blockRevision = 1
                model.updateTimeZone("Pacific/Auckland")
            },
        )
        scenarios.forEachIndexed { index, change ->
            val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = VISIBILITY))
            val reader = DelayedReader()
            val store = ViewModelStore()
            lateinit var model: AlbumDetailViewModel
            onMain {
                model = AlbumDetailViewModel(library, reader, SavedStateHandle())
                store.put("unsafe-detail-$index", model)
                model.updateTimeZone("UTC")
                model.attach(ALBUM)
            }
            try {
                awaitDetail(model, 1)
                onMain { change(library, model, reader) }
                withTimeout(5_000) { reader.detailStarted.await() }
                assertEquals(AlbumDetailScreenState.Bootstrapping, model.presentation.value.state)
            } finally {
                reader.releaseDetail.complete(Unit)
                onMain { store.clear() }
            }
        }
    }

    @Test
    fun recoverableDetailReplacementFailureKeepsAuthorizedContentMarkedOutdated() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = VISIBILITY))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumDetailViewModel
        onMain {
            model = AlbumDetailViewModel(library, reader, SavedStateHandle())
            store.put("failed-detail", model)
            model.attach(ALBUM)
        }
        try {
            val before = awaitDetail(model, 1)
            reader.revision = 2
            reader.blockRevision = 2
            library.value = ready(2).copy(visibility = VISIBILITY)
            withTimeout(5_000) { reader.detailStarted.await() }
            reader.albumFailure = AlbumReaderFailure.DATABASE_IO
            reader.releaseDetail.complete(Unit)
            val failed = withTimeout(5_000) {
                model.presentation.first {
                    (it.state as? AlbumDetailScreenState.Content)?.refreshFailed == true
                }
            }.state as AlbumDetailScreenState.Content
            assertEquals(1L, failed.identity.presentationRevision)
            assertTrue(failed.outdated)
            assertFalse(failed.refreshing)
            assertSame(before.pages, model.presentation.value.pages)
            reader.albumFailure = null
            onMain { model.retry() }
            val replaced = awaitDetail(model, 2).state as AlbumDetailScreenState.Content
            assertFalse(replaced.outdated)
            assertFalse(replaced.refreshFailed)
        } finally {
            reader.releaseDetail.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun staleDetailReadsKeepAuthorizedContentUntilTheMatchingRevisionArrives() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = VISIBILITY))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumDetailViewModel
        onMain {
            model = AlbumDetailViewModel(library, reader, SavedStateHandle())
            store.put("stale-detail", model)
            model.attach(ALBUM)
        }
        try {
            val before = awaitDetail(model, 1)
            reader.revision = 2
            reader.blockRevision = 2
            library.value = ready(2).copy(visibility = VISIBILITY)
            withTimeout(5_000) { reader.detailStarted.await() }
            reader.albumFailure = AlbumReaderFailure.STALE_GENERATION
            reader.releaseDetail.complete(Unit)
            withTimeout(5_000) { reader.albumReturns.first { it >= 2 } }
            var retained = model.presentation.value.state as AlbumDetailScreenState.Content
            assertEquals(1L, retained.identity.presentationRevision)
            assertTrue(retained.outdated)
            assertTrue(retained.refreshing)
            assertFalse(retained.refreshFailed)
            assertSame(before.pages, model.presentation.value.pages)

            reader.albumFailure = null
            reader.revision = 3
            onMain { model.retry() }
            withTimeout(5_000) { reader.albumReturns.first { it >= 3 } }
            retained = model.presentation.value.state as AlbumDetailScreenState.Content
            assertEquals(1L, retained.identity.presentationRevision)
            assertTrue(retained.outdated)
            assertSame(before.pages, model.presentation.value.pages)

            library.value = ready(3).copy(visibility = VISIBILITY)
            assertEquals(3L, (awaitDetail(model, 3).state as AlbumDetailScreenState.Content)
                .identity.presentationRevision)
        } finally {
            reader.releaseDetail.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun acknowledgedZeroOrdinalAndOffsetRemainAnExplicitRestoredMediaPlacement() = runBlocking {
        val library = MutableStateFlow<LibraryState>(ready(1))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumDetailViewModel
        onMain {
            model = AlbumDetailViewModel(library, reader, SavedStateHandle())
            store.put("zero-detail", model)
            model.attach(ALBUM)
        }
        try {
            val initial = awaitDetail(model, 1).state as AlbumDetailScreenState.Content
            assertEquals(AlbumDetailPlacement.START_GROUP_HEADER, initial.placement)
            onMain { model.updateAnchor(initial.resolvedAnchor.copy(pixelOffset = 0)) }
            assertEquals(
                AlbumDetailPlacement.RESTORED_MEDIA,
                (model.presentation.value.state as AlbumDetailScreenState.Content).placement,
            )

            reader.revision = 2
            library.value = ready(2)
            val restored = awaitDetail(model, 2).state as AlbumDetailScreenState.Content
            assertTrue(reader.albumTargets.last() is AlbumContentTarget.Media)
            assertEquals(0, restored.resolvedAnchor.globalOrdinal)
            assertEquals(0, restored.resolvedAnchor.pixelOffset)
            assertEquals(AlbumDetailPlacement.RESTORED_MEDIA, restored.placement)
        } finally {
            onMain { store.clear() }
        }
    }

    private suspend fun awaitCatalog(model: AlbumsViewModel, revision: Long) = withTimeout(5_000) {
        model.presentation.first {
            (it.state as? AlbumsScreenState.Content)?.identity?.presentationRevision == revision
        }
    }

    @Test
    fun ordinaryRefreshRetainsCatalogAndItsMeasuredAnchorUntilReplacementIsReady() = runBlocking {
        val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
        val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = visibility))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumsViewModel
        onMain {
            model = AlbumsViewModel(library, reader, SavedStateHandle())
            store.put("retained-catalog", model)
        }
        try {
            val before = awaitCatalog(model, 1)
            val content = before.state as AlbumsScreenState.Content
            onMain { model.updateAnchor(content.resolvedAnchor.copy(pixelOffset = -27)) }
            reader.revision = 2
            reader.blockRevision = 2
            library.value = ready(2).copy(visibility = visibility)
            withTimeout(5_000) { reader.catalogStarted.await() }
            val pending = model.presentation.value.state as AlbumsScreenState.Content
            assertEquals(content.identity, pending.identity)
            assertTrue(pending.catalogOutdated)
            assertTrue(pending.refreshing)
            assertSame(before.pages, model.presentation.value.pages)
            onMain { model.updateAnchor(pending.resolvedAnchor.copy(pixelOffset = -41)) }
            reader.releaseCatalog.complete(Unit)
            val after = awaitCatalog(model, 2).state as AlbumsScreenState.Content
            assertEquals(ALBUM, after.resolvedAnchor.album)
            assertEquals(-41, after.resolvedAnchor.pixelOffset)
            assertFalse(after.catalogOutdated)
        } finally {
            reader.releaseCatalog.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun changedVisibilityRetiresCachedCardsEvenWhenBootstrapEmissionWasMissed() = runBlocking {
        val initial = LibraryVisibility(1, mapOf("external_primary" to "v1", "card" to "v1"))
        for (changed in listOf(
            initial.copy(accessEpoch = 2),
            initial.copy(volumeVersions = mapOf("external_primary" to "v1")),
            initial.copy(volumeVersions = mapOf("external_primary" to "v2", "card" to "v1")),
        )) {
            val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = initial))
            val reader = DelayedReader()
            val store = ViewModelStore()
            lateinit var model: AlbumsViewModel
            onMain {
                model = AlbumsViewModel(library, reader, SavedStateHandle())
                store.put("unsafe-catalog", model)
            }
            try {
                awaitCatalog(model, 1)
                reader.revision = 2
                reader.blockRevision = 2
                library.value = ready(2).copy(visibility = changed)
                withTimeout(5_000) { reader.catalogStarted.await() }
                assertEquals(AlbumsScreenState.Opening, model.presentation.value.state)
                reader.releaseCatalog.complete(Unit)
                assertEquals(changed, (awaitCatalog(model, 2).state as AlbumsScreenState.Content).visibility)
            } finally {
                reader.releaseCatalog.complete(Unit)
                onMain { store.clear() }
            }
        }
    }

    @Test
    fun failedReplacementKeepsAuthorizedCardsAndExplicitRetryReopensTheCatalog() = runBlocking {
        val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
        val library = MutableStateFlow<LibraryState>(ready(1).copy(visibility = visibility))
        val reader = DelayedReader()
        val store = ViewModelStore()
        lateinit var model: AlbumsViewModel
        onMain {
            model = AlbumsViewModel(library, reader, SavedStateHandle())
            store.put("retry-catalog", model)
        }
        try {
            val before = awaitCatalog(model, 1)
            reader.revision = 2
            reader.catalogFailure = AlbumReaderFailure.DATABASE_BUSY
            library.value = ready(2).copy(visibility = visibility)
            withTimeout(5_000) {
                model.presentation.first { (it.state as? AlbumsScreenState.Content)?.refreshFailed == true }
            }
            val failed = model.presentation.value.state as AlbumsScreenState.Content
            assertEquals(1L, failed.identity.presentationRevision)
            assertFalse(failed.refreshing)
            assertSame(before.pages, model.presentation.value.pages)
            reader.catalogFailure = null
            onMain { model.retry() }
            assertFalse((awaitCatalog(model, 2).state as AlbumsScreenState.Content).refreshFailed)
        } finally {
            onMain { store.clear() }
        }
    }

    private suspend fun awaitDetail(model: AlbumDetailViewModel, revision: Long) = withTimeout(5_000) {
        model.presentation.first {
            (it.state as? AlbumDetailScreenState.Content)?.identity?.presentationRevision == revision
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private class DelayedReader : AlbumReader {
        @Volatile var revision = 1L
        @Volatile var blockRevision: Long? = null
        val catalogStarted = CompletableDeferred<Unit>()
        val releaseCatalog = CompletableDeferred<Unit>()
        val detailStarted = CompletableDeferred<Unit>()
        val releaseDetail = CompletableDeferred<Unit>()
        val albumTargets = CopyOnWriteArrayList<AlbumContentTarget>()
        val albumReturns = MutableStateFlow(0)
        val catalogCalls = AtomicInteger()
        @Volatile var catalogFailure: AlbumReaderFailure? = null
        @Volatile var albumFailure: AlbumReaderFailure? = null

        override suspend fun openCatalog(target: AlbumCatalogTarget?) = run {
            catalogCalls.incrementAndGet()
            catalogFailure?.let { return@run it.left() }
            val captured = revision
            if (captured == blockRevision) awaitIgnoringCancellation(catalogStarted, releaseCatalog)
            AlbumCatalogGeneration(
                captured,
                1,
                AlbumCatalogItem(AlbumSummary(ALBUM, 1, 1_000, false, TILE), 0, captured),
                flowOf(PagingData.empty()),
            ).right()
        }

        override suspend fun openAlbum(
            album: AlbumId,
            timeZoneId: String,
            target: AlbumContentTarget,
        ) = run {
            albumTargets += target
            val captured = revision
            if (captured == blockRevision) awaitIgnoringCancellation(detailStarted, releaseDetail)
            val failure = albumFailure
            albumReturns.value++
            failure?.let { return@run it.left() }
            AlbumContentGeneration(
                album,
                timeZoneId,
                captured,
                1,
                com.mudlej.mjgallery.library.AlbumResolvedMedia(POSITION, 0),
                flowOf(PagingData.empty()),
            ).right()
        }

        private suspend fun awaitIgnoringCancellation(
            started: CompletableDeferred<Unit>,
            release: CompletableDeferred<Unit>,
        ) {
            started.complete(Unit)
            try {
                release.await()
            } catch (_: CancellationException) {
                withContext(NonCancellable) { release.await() }
            }
        }
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val VISIBILITY = LibraryVisibility(1, mapOf("external_primary" to "v1"))
        val ALBUM = AlbumId("external_primary", "Pictures/Trips/")
        val KEY = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
        val POSITION = TimelinePosition(1_000, 1, KEY)
        val TILE = MediaTile(
            KEY,
            "one.jpg",
            "image/jpeg",
            10,
            10,
            0,
            1_000,
            1,
            1,
            1,
        )

        fun ready(revision: Long) = LibraryState.Ready(FULL, 1, revision)
    }
}
