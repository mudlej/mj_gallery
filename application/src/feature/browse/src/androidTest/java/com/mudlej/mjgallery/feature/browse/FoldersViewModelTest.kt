package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderReaderFailure
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FoldersViewModelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
    private val query = FolderQuery(null, "en", "UTC")

    @Test fun cancelledSameRevisionRefreshDoesNotLeavePagingFrozen() = runBlocking {
        val fixture = Fixture()
        try {
            val first = fixture.content()
            fixture.reader.blockAfterFirst = true
            instrumentation.runOnMainSync { fixture.library.value = ready(1).copy(refreshFailed = true) }
            withTimeout(5_000) { fixture.reader.blocked.await() }
            instrumentation.runOnMainSync { fixture.library.value = ready(1) }
            fixture.reader.release.complete(Unit)
            val current = withTimeout(5_000) {
                fixture.model.presentation.first {
                    (it.state as? FoldersState.Content)?.let { state -> state.identity != first.identity && !state.outdated } == true
                }
            }.state as FoldersState.Content
            assertFalse(current.refreshFailed)
        } finally { fixture.close() }
    }

    @Test fun foldersThatWereNotReadyOpenWhenTheRefreshEndsWithTheSameRevision() = runBlocking {
        val fixture = Fixture(initial = ready(1).copy(refreshing = true), failure = FolderReaderFailure.NOT_READY)
        try {
            withTimeout(5_000) {
                while (fixture.reader.opens < 1 || fixture.model.presentation.value.state != FoldersState.Loading) delay(10)
            }
            fixture.reader.failure = null
            instrumentation.runOnMainSync { fixture.library.value = ready(1) }
            fixture.content()
            assertEquals(2, fixture.reader.opens)
        } finally { fixture.close() }
    }

    @Test fun hiddenParentsDoNotQueryAndUnchangedReturnRetainsPagingAndOffset() = runBlocking {
        val fixture = Fixture()
        try {
            val first = fixture.content()
            val pages = fixture.model.presentation.value.pages
            instrumentation.runOnMainSync {
                fixture.model.updateAnchor(first.identity, first.anchor.copy(pixelOffset = -31))
                fixture.model.detach()
                fixture.model.attach(query)
            }
            fixture.content()
            assertEquals(1, fixture.reader.opens)
            assertSame(pages, fixture.model.presentation.value.pages)
            assertEquals(-31, fixture.content().anchor.pixelOffset)
            instrumentation.runOnMainSync { fixture.model.detach(); fixture.library.value = ready(2) }
            withTimeout(5_000) { fixture.model.presentation.first { (it.state as? FoldersState.Content)?.outdated == true } }
            assertEquals(1, fixture.reader.opens)
            instrumentation.runOnMainSync { fixture.model.attach(query) }
            withTimeout(5_000) { fixture.reader.blocked.await() }
            assertTrue(fixture.model.presentation.value.state is FoldersState.Content)
            fixture.reader.release.complete(Unit)
            assertEquals(-31, fixture.content(2).anchor.pixelOffset)
        } finally { fixture.close() }
    }

    @Test fun unsafeScopeAndVolumeIdentityClearEvenHiddenCachedContent() = runBlocking {
        for (unsafe in listOf(visibility.copy(accessEpoch = 2), visibility.copy(volumeVersions = emptyMap()),
            visibility.copy(volumeVersions = mapOf("external_primary" to "v2")))) {
            val fixture = Fixture()
            try {
                fixture.content()
                instrumentation.runOnMainSync {
                    fixture.model.detach()
                    fixture.library.value = ready(2).copy(visibility = unsafe)
                }
                withTimeout(5_000) { fixture.model.presentation.first { it.state !is FoldersState.Content } }
                assertEquals(1, fixture.reader.opens)
            } finally { fixture.close() }
        }
    }

    @Test fun refreshUsesTheLatestAnchorAndRecoverableErrorsKeepSafeContent() = runBlocking {
        val fixture = Fixture()
        try {
            val first = fixture.content()
            instrumentation.runOnMainSync { fixture.library.value = ready(2) }
            withTimeout(5_000) { fixture.reader.blocked.await() }
            instrumentation.runOnMainSync { fixture.model.updateAnchor(first.identity, first.anchor.copy(pixelOffset = -47)) }
            fixture.reader.failure = FolderReaderFailure.DATABASE_BUSY
            fixture.reader.release.complete(Unit)
            withTimeout(5_000) { fixture.model.presentation.first { (it.state as? FoldersState.Content)?.refreshFailed == true } }
            val failed = fixture.content()
            assertEquals(-47, failed.anchor.pixelOffset)
            assertTrue(failed.outdated)
            assertFalse(failed.refreshing)
            fixture.reader.failure = null
            instrumentation.runOnMainSync { fixture.model.retry() }
            assertEquals(-47, fixture.content(2).anchor.pixelOffset)
        } finally { fixture.close() }
    }

    @Test fun changingTheOrderKeepsTheShownItemsUntilTheNewOrderIsRead() = runBlocking<Unit> {
        val fixture = Fixture()
        try {
            val first = fixture.content()
            fixture.reader.blockAfterFirst = true
            val sorted = query.copy(field = MediaSortField.NAME)
            instrumentation.runOnMainSync { fixture.model.detach(); fixture.model.attach(sorted) }
            withTimeout(5_000) { fixture.reader.blocked.await() }
            val waiting = fixture.model.presentation.value.state as FoldersState.Content
            assertEquals(first.identity, waiting.identity)
            assertTrue(waiting.outdated)
            assertFalse(waiting.refreshing)
            fixture.reader.release.complete(Unit)
            withTimeout(5_000) {
                fixture.model.presentation.first { (it.state as? FoldersState.Content)?.identity?.query == sorted }
            }
            fixture.reader.failure = FolderReaderFailure.DATABASE_BUSY
            instrumentation.runOnMainSync { fixture.model.attach(query) }
            withTimeout(5_000) { fixture.model.presentation.first { it.state == FoldersState.Unavailable } }
        } finally { fixture.close() }
    }

    @Test fun recreationRestoresAnchorAndMissingDirectoryRequestsParentResolution() = runBlocking {
        val saved = SavedStateHandle()
        val first = Fixture(saved)
        try {
            val content = first.content()
            instrumentation.runOnMainSync { first.model.updateAnchor(content.identity, content.anchor.copy(pixelOffset = -19)) }
        } finally { first.close() }
        val next = Fixture(saved)
        try {
            assertEquals(-19, next.content().anchor.pixelOffset)
            assertEquals(FolderTarget.Volume("external_primary", 0), next.reader.target)
            next.reader.resolveRoot = true
            instrumentation.runOnMainSync { next.model.attach(query.copy(folder = FolderId("external_primary", "Pictures/Gone/"))) }
            val redirect = withTimeout(5_000) { next.model.presentation.first { it.state is FoldersState.Redirect } }.state as FoldersState.Redirect
            assertNull(redirect.folder)
            instrumentation.runOnMainSync { next.model.resolutionFailed() }
            assertEquals(FoldersState.Unavailable, next.model.presentation.value.state)
        } finally { next.close() }
    }

    private fun ready(revision: Long) = LibraryState.Ready(scope, 1, revision, visibility = visibility)

    private inner class Fixture(saved: SavedStateHandle = SavedStateHandle(), initial: LibraryState = ready(1),
        failure: FolderReaderFailure? = null) {
        val library = MutableStateFlow(initial)
        val reader = Reader(library).also { it.failure = failure }
        val store = ViewModelStore()
        lateinit var model: FoldersViewModel
        init { instrumentation.runOnMainSync { model = FoldersViewModel(library, reader, saved); store.put("folders", model); model.attach(query) } }
        suspend fun content(revision: Long = 1) = withTimeout(5_000) {
            model.presentation.first { (it.state as? FoldersState.Content)?.identity?.revision == revision }.state as FoldersState.Content
        }
        fun close() { reader.release.complete(Unit); instrumentation.runOnMainSync { store.clear() } }
    }

    private class Reader(val library: MutableStateFlow<LibraryState>) : FolderReader {
        var opens = 0
        var target: FolderTarget? = null
        var failure: FolderReaderFailure? = null
        var resolveRoot = false
        var blockAfterFirst = false
        val blocked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override suspend fun open(query: FolderQuery, target: FolderTarget?): Either<FolderReaderFailure, FolderGeneration> {
            opens++
            this.target = target
            val revision = (library.value as LibraryState.Ready).presentationRevision
            if (revision == 2L || blockAfterFirst && opens > 1) { blocked.complete(Unit); release.await() }
            failure?.let { return it.left() }
            val item = FolderPageItem(FolderEntry.Volume("external_primary"), 0, revision)
            return FolderGeneration(if (resolveRoot) query.copy(folder = null) else query, revision, 1, item,
                listOf(item), flowOf(PagingData.from(listOf(item)))).right()
        }
    }
}
