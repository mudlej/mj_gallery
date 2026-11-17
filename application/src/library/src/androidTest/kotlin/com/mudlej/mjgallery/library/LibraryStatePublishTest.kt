package com.mudlej.mjgallery.library

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.TimelineDayAdvance
import com.mudlej.mjgallery.library.db.advancePresentationRevisionTransaction
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryStatePublishTest {
    private val fixture = LibraryCoordinatorFixture()
    private val database get() = fixture.database
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun close() {
        scope.cancel()
        fixture.close()
    }

    @Test fun aRevisionRepublishedWhileTheCoordinatorPublishesIsNeverMovedBack(): Unit = runBlocking {
        val permission = AdvancingPermission(FULL)
        val coordinator = LibraryCoordinator(permission, fixture.volumes, fixture.mediaStore, FakeInvalidations(),
            database.libraryDao(), fixture.gates)
        fixture.mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1))
        coordinator.refreshForTest()
        assertTrue(coordinator.state.value is LibraryState.Ready)

        permission.onPublish = {
            runBlocking {
                database.withTransaction {
                    database.libraryDao().advancePresentationRevisionTransaction(TimelineDayAdvance.Unchanged)
                }
                coordinator.republish()
            }
        }
        coordinator.refreshForTest(RefreshTrigger.RESUME)
        permission.onPublish = null

        assertTrue(permission.advances > 0)
        val ready = coordinator.state.value as LibraryState.Ready
        assertEquals(databaseRevision(), ready.presentationRevision)
        assertEquals(false, ready.refreshing)
    }

    @Test fun hidingUnderSelectedAccessPublishesTheNewRevisionWithoutResettingTheLibrary(): Unit = runBlocking {
        fixture.permission.scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        fixture.mediaStore.rows = (1L..3L).map { row("external_primary", MediaKind.IMAGE, it) }
        val coordinator = fixture.coordinator
        coordinator.start(scope)
        withTimeout(10_000) { coordinator.state.first { it is LibraryState.Ready && !it.refreshing && it.itemCount == 3 } }
        val epoch = database.libraryDao().accessState()!!.accessEpoch
        val seen = Collections.synchronizedList(ArrayList<LibraryState>())
        scope.launch(Dispatchers.Unconfined) { coordinator.state.collect { seen += it } }
        val snapshots = fixture.mediaStore.snapshotCalls

        assertEquals(1, RoomHiddenMedia(database, dagger.Lazy { coordinator }).hide(listOf(key("external_primary", MediaKind.IMAGE, 2))))
        withTimeout(5_000) { coordinator.state.first { (it as? LibraryState.Ready)?.itemCount == 2 } }
        delay(300)

        assertEquals(databaseRevision(), (coordinator.state.value as LibraryState.Ready).presentationRevision)
        assertEquals(epoch, database.libraryDao().accessState()!!.accessEpoch)
        assertEquals(snapshots, fixture.mediaStore.snapshotCalls)
        assertTrue(seen.toString(), seen.none { it !is LibraryState.Ready })

        assertEquals(1, RoomHiddenMedia(database, dagger.Lazy { coordinator }).unhide(listOf(key("external_primary", MediaKind.IMAGE, 2))))
        withTimeout(5_000) { coordinator.state.first { (it as? LibraryState.Ready)?.itemCount == 3 } }
        assertEquals(databaseRevision(), (coordinator.state.value as LibraryState.Ready).presentationRevision)
        assertTrue(seen.toString(), seen.none { it !is LibraryState.Ready })
    }

    private suspend fun databaseRevision() = database.timelineDao().presentationSnapshot()!!.presentationRevision

    private class AdvancingPermission(private val scope: MediaAccessScope) : MediaPermissionGateway {
        @Volatile var onPublish: (() -> Unit)? = null
        @Volatile var advances = 0

        override fun currentScope(): MediaAccessScope {
            val hook = onPublish
            if (hook != null && Thread.currentThread().stackTrace.any { it.methodName == "publishLiveProjection" }) {
                advances++
                hook()
            }
            return scope
        }
    }
}
