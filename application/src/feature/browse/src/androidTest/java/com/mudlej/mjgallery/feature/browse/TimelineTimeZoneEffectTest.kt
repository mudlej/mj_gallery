package com.mudlej.mjgallery.feature.browse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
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
class TimelineTimeZoneEffectTest {
    @Test
    fun dateAddedBroadcastAndForegroundResamplePreserveDirectionRejectOldIndexAndDisposeReceiver() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = RecordingContext(instrumentation.targetContext)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val reader = Reader()
        val store = ViewModelStore()
        val shown = mutableStateOf(true)
        var zone = "UTC"
        lateinit var model: TimelineViewModel
        instrumentation.runOnMainSync {
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            model = TimelineViewModel(MutableStateFlow(LibraryState.Ready(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 100, 7)), reader, SavedStateHandle())
            store.put("timeline", model)
            model.updateQuery(TimelineQuery(TimelineDirection.OLDEST_FIRST, zone, MediaSortField.DATE_ADDED))
        }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { if (shown.value) TimelineTimeZoneEffect(context, owner.lifecycle, model::updateTimeZone) { zone } }
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                }
                awaitContent(model, "UTC", false)
                withTimeout(5_000) { while (context.receiver == null) delay(10) }
                instrumentation.runOnMainSync {
                    reader.returnOldIndex = true
                    zone = "America/New_York"
                    context.receiver!!.onReceive(context, Intent(Intent.ACTION_TIMEZONE_CHANGED))
                }
                val stale = awaitContent(model, zone, true)
                assertEquals(TimelineDirection.OLDEST_FIRST, stale.generationIdentity.query.direction)
                assertNull(stale.navigationIndex)
                instrumentation.runOnMainSync {
                    owner.lifecycle.currentState = Lifecycle.State.CREATED
                    assertNull(context.receiver)
                    reader.returnOldIndex = false
                    zone = "Asia/Riyadh"
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                }
                val foreground = awaitContent(model, zone, false)
                assertEquals(TimelineDirection.OLDEST_FIRST, foreground.generationIdentity.query.direction)
                assertEquals(zone, foreground.navigationIndex!!.timeZoneId)
                instrumentation.runOnMainSync { shown.value = false }
                withTimeout(5_000) { while (context.receiver != null) delay(10) }
                assertEquals(context.registrations, context.unregistrations)
                val generation = foreground.generationIdentity
                instrumentation.runOnMainSync {
                    zone = "UTC"
                    owner.lifecycle.currentState = Lifecycle.State.CREATED
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                }
                assertEquals(generation, (model.presentation.value.state as TimelineScreenState.Content).generationIdentity)
            }
        } finally { instrumentation.runOnMainSync { store.clear() } }
    }

    @Test
    fun aZoneChangeLeavesDateTakenDaysAndTheOpenGenerationAlone() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = RecordingContext(instrumentation.targetContext)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val reader = Reader()
        val store = ViewModelStore()
        var zone = "America/Los_Angeles"
        lateinit var model: TimelineViewModel
        instrumentation.runOnMainSync {
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            model = TimelineViewModel(MutableStateFlow(LibraryState.Ready(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 100, 7)), reader, SavedStateHandle())
            store.put("timeline", model)
            model.updateQuery(TimelineQuery(TimelineDirection.NEWEST_FIRST, zone))
        }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent { TimelineTimeZoneEffect(context, owner.lifecycle, model::updateTimeZone) { zone } }
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                }
                val before = awaitContent(model, zone, false)
                assertEquals("UTC", before.navigationIndex!!.timeZoneId)
                withTimeout(5_000) { while (context.receiver == null) delay(10) }
                instrumentation.runOnMainSync {
                    zone = "America/New_York"
                    context.receiver!!.onReceive(context, Intent(Intent.ACTION_TIMEZONE_CHANGED))
                    owner.lifecycle.currentState = Lifecycle.State.CREATED
                    owner.lifecycle.currentState = Lifecycle.State.STARTED
                }
                delay(500)
                val after = model.presentation.value.state as TimelineScreenState.Content
                assertEquals(before.generationIdentity, after.generationIdentity)
                assertSame(before.navigationIndex, after.navigationIndex)
            }
        } finally { instrumentation.runOnMainSync { store.clear() } }
    }

    private suspend fun awaitContent(model: TimelineViewModel, zone: String, unavailable: Boolean) = withTimeout(5_000) {
        model.presentation.first {
            val content = it.state as? TimelineScreenState.Content
            content?.generationIdentity?.query?.timeZoneId == zone && content.navigationUnavailable == unavailable &&
                (unavailable || content.navigationIndex != null)
        }.state as TimelineScreenState.Content
    }

    private class RecordingContext(context: Context) : ContextWrapper(context) {
        @Volatile var receiver: BroadcastReceiver? = null
        var registrations = 0
        var unregistrations = 0
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, broadcastPermission: String?, scheduler: android.os.Handler?, flags: Int): Intent? {
            val result = super.registerReceiver(receiver, filter, broadcastPermission, scheduler, flags)
            this.receiver = receiver
            registrations++
            return result
        }
        override fun unregisterReceiver(receiver: BroadcastReceiver) {
            super.unregisterReceiver(receiver)
            this.receiver = null
            unregistrations++
        }
    }

    private class Reader : SingleDayTimelineReader() {
        var returnOldIndex = false
        override suspend fun prepareNavigation(query: TimelineQuery) =
            TimelineDayIndex.Builder(7, if (returnOldIndex) "UTC" else query.dayZoneId).apply { append(0, 100) }.build().right()
        override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
            val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
            val position = TimelinePosition(1_000, 1, key)
            val snapshot = TimelineReaderSnapshot(query, 7, 100)
            TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(position, 0, snapshot),
                flowOf(PagingData.empty()),
            ).right()
        }
        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
