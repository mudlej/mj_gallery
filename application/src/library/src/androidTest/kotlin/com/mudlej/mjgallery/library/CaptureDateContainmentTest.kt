package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteFullException
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.PendingDateEntity
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureDateContainmentTest {
    private val volume = "external_primary"

    @Test fun aFullDiskIsRecordedAndTheNextWakeCarriesOn() = runTest {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publish(listOf(fixture.staged(volume, MediaKind.IMAGE, 1, 1_700_000_000_000L, 1_700_000_000L)))
            val store = FailingStore(RoomCaptureDateStore(fixture.database))
            val events = ArrayList<DiagnosticEvent>()
            val state = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
            val row = DateRow(MediaKind.IMAGE, 1, "photo.jpg", "image/jpeg", 1, 0, 1_700_000_000L, 1_700_000_000L, 1)
            val resolver = CaptureDateResolver(
                state = state,
                republish = {},
                permissions = FakePermission(FULL),
                mounts = FakeVolumes(setOf(volume)),
                source = object : CaptureDateSource {
                    override fun rows(volumeName: String, kind: MediaKind, generationAfter: Long?) =
                        if (kind == MediaKind.IMAGE) listOf(row) else emptyList()
                    override fun probe(volumeName: String, mediaStoreId: Long) =
                        CaptureProbe.Read(EmbeddedCaptureDate(1_500_000_000_000L, weak = false))
                },
                store = store,
                worker = StandardTestDispatcher(testScheduler),
                nowMillis = { 1_750_000_000_000L },
                zone = { ZoneOffset.UTC },
                settleMillis = 0,
                diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) { events += event } },
            )
            store.savePass(DateRuleStateEntity(volume, TIMELINE_DATE_RULE_VERSION))
            resolver.start(backgroundScope)

            state.value = LibraryState.Ready(FULL, 1, 1, visibility = LibraryVisibility(epoch, mapOf(volume to "v1")))
            settle { events.size == 1 }
            assertEquals(0, resolver.pending.value)

            state.value = LibraryState.Ready(FULL, 1, 2, visibility = LibraryVisibility(epoch, mapOf(volume to "v1")))
            settle { resolver.pending.value == 1 }
            assertEquals(1, events.size)
        } finally { fixture.close() }
    }

    private fun kotlinx.coroutines.test.TestScope.settle(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (true) {
            testScheduler.runCurrent()
            if (done()) return
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(10)
        }
    }

    private class FailingStore(private val store: CaptureDateStore) : CaptureDateStore by store {
        var failures = 1

        override suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>) {
            if (failures-- > 0) throw SQLiteFullException("full")
            store.save(cache, pending)
        }
    }
}
