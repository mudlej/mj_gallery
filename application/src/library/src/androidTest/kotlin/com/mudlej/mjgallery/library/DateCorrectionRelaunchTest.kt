package com.mudlej.mjgallery.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DateCorrectionRelaunchTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "date-correction-relaunch.db"
    private val volume = "external_primary"
    private val embedded = 1_500_000_000_000L
    private val ids = 1L..5L

    @After fun delete() {
        context.deleteDatabase(name)
    }

    @Test fun unansweredCorrectionsWithHiddenItemsAreAppliedOnTheNextStart(): Unit = runBlocking {
        context.deleteDatabase(name)
        val mediaStore = FakeMediaStore().apply { rows = ids.map { row(volume, MediaKind.IMAGE, it) } }

        val first = Process(mediaStore)
        try {
            withTimeout(15_000) { first.resolver.pending.first { it == 5 } }
            RoomHiddenMedia(first.database, dagger.Lazy { first.coordinator }).hide(listOf(1L, 2L).map { key(volume, MediaKind.IMAGE, it) })
            withTimeout(15_000) { first.resolver.pending.first { it == 3 } }
            delay(500)
            assertEquals(5, first.scalar("SELECT COUNT(*) FROM pending_date"))
        } finally { first.stop() }

        val second = Process(mediaStore)
        try {
            withTimeout(15_000) { second.coordinator.state.first { it is LibraryState.Ready && !it.refreshing } }
            withTimeout(15_000) { while (second.scalar("SELECT COUNT(*) FROM pending_date") > 0) delay(20) }
            delay(500)
            assertEquals(5, second.scalar("SELECT COUNT(*) FROM media_item WHERE timelineInstant = $embedded"))
            assertEquals(0, second.resolver.pending.value)
        } finally { second.stop() }
    }

    private inner class Process(mediaStore: FakeMediaStore) {
        val database: LibraryDatabase = buildLibraryDatabase(context, name)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = LibraryCoordinator(FakePermission(FULL), FakeVolumes(setOf(volume)), mediaStore, FakeInvalidations(),
            database.libraryDao(), VolumeGateRegistry())
        val resolver = CaptureDateResolver(
            state = coordinator.state,
            republish = coordinator::republish,
            permissions = FakePermission(FULL),
            mounts = FakeVolumes(setOf(volume)),
            source = object : CaptureDateSource {
                override fun rows(volumeName: String, kind: MediaKind, undatedOnly: Boolean, generationAfter: Long?) =
                    if (kind != MediaKind.IMAGE) emptyList() else ids.filter { generationAfter == null || 1 > generationAfter }
                        .map { DateRow(MediaKind.IMAGE, it, "$it", "image/jpeg", 1, 0, it, it, 1) }
                override fun probe(volumeName: String, mediaStoreId: Long, nowMillis: Long, zone: ZoneId) =
                    CaptureProbe.Read(EmbeddedCaptureDate(embedded, weak = false))
            },
            store = RoomCaptureDateStore(database),
            worker = Dispatchers.IO,
            nowMillis = { 1_750_000_000_000L },
            zone = { ZoneOffset.UTC },
            settleMillis = 0,
        )

        init {
            coordinator.start(scope)
            resolver.start(scope)
        }

        fun scalar(sql: String) = database.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getLong(0) }

        suspend fun stop() {
            scope.coroutineContext.job.cancelAndJoin()
            database.close()
        }
    }
}
