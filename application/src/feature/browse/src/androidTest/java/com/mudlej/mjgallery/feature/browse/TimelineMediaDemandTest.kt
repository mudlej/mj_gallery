package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineMediaDemandTest {
    @Test fun obsoletePageCannotMoveTheViewportOrReplaceTheLatestWindow() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = ViewModelStore()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val targets = mutableListOf<Int>()
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(FULL, 1_200, REVISION))
        val reader = object : TimelineReader {
            override suspend fun open(query: TimelineQuery, target: TimelineTarget): arrow.core.Either<com.mudlej.mjgallery.library.TimelineReaderFailure, TimelineGeneration> {
                val ordinal = (target as? TimelineTarget.Ordinal)?.value ?: 0
                targets += ordinal
                if (ordinal == 300) withContext(NonCancellable) {
                    started.complete(Unit)
                    release.await()
                }
                val snapshot = TimelineReaderSnapshot(query, REVISION, 1_200)
                val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull())
                val position = TimelinePosition(1_000, 1, key)
                return TimelineGeneration(snapshot, TimelineResolvedTarget(position, ordinal, snapshot), flowOf(PagingData.empty())).right()
            }
            override suspend fun prepareNavigation(query: TimelineQuery) =
                TimelineDayIndex.Builder(REVISION, query.timeZoneId).apply { append(0, 1_200) }.build().right()
            override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
        }
        lateinit var model: TimelineViewModel
        var attachment = 0L
        instrumentation.runOnMainSync {
            model = TimelineViewModel(library, reader, SavedStateHandle())
            store.put("timeline", model)
            attachment = model.routeAttached().attachmentId
        }
        try {
            val initial = withTimeout(5_000) { model.presentation.first { it.state is TimelineScreenState.Content } }
            val identity = (initial.state as TimelineScreenState.Content).generationIdentity
            instrumentation.runOnMainSync {
                model.beginDirectScroll(attachment)
                model.demandMedia(attachment, 300, identity, REVISION)
            }
            withTimeout(5_000) { started.await() }
            instrumentation.runOnMainSync {
                model.demandMedia(attachment, 303, identity, REVISION)
                assertEquals(listOf(0, 300), targets)
                assertNull((model.presentation.value.state as TimelineScreenState.Content).settledPlacement)
                model.demandMedia(attachment, 900, identity, REVISION)
            }
            val newest = withTimeout(5_000) { model.presentation.first { it.generationId > initial.generationId } }
            assertNull((newest.state as TimelineScreenState.Content).settledPlacement)
            assertNull(newest.state.navigationRequest)
            release.complete(Unit)
            instrumentation.waitForIdleSync()
            assertEquals(newest, model.presentation.value)
            instrumentation.runOnMainSync {
                model.routeDetached(attachment)
                model.demandMedia(attachment, 600, identity, REVISION)
                assertEquals(listOf(0, 300, 900), targets)
            }
        } finally {
            release.complete(Unit)
            instrumentation.runOnMainSync { store.clear() }
        }
    }
}
