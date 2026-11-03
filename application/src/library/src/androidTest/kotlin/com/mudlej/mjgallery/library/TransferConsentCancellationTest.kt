package com.mudlej.mjgallery.library

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.db.TransferItemEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.CoroutineContext

@RunWith(AndroidJUnit4::class)
class TransferConsentCancellationTest {
    @Test fun cancellationAfterTokenCommitVoidsTheUndeliveredClaim() = runBlocking {
        val fixture = LibraryCoordinatorFixture()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            fixture.mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Source/"))
            fixture.coordinator.refreshForTest()
            val storage = ConsentStorage(fixture)
            val owner = RoomMediaTransferCoordinator(fixture.database, storage, MediaOperationAdmission(), Dispatchers.IO,
                object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }).also { it.start(scope) }
            val source = storage.source(key("external_primary", MediaKind.IMAGE, 1)).getOrNull()!!
            val id = owner.begin(TransferKind.MOVE, listOf(source.tile())).getOrNull()!!
            val journal = fixture.database.transferDao()
            journal.put(journal.operation()!!.copy(phase = TransferPhase.CONSENT.name,
                destinationVolume = "card", destinationPath = "Pictures/Target/", consentOrdinal = 0, consentKind = "WRITE"))
            val dispatcher = QueuedDispatcher()
            val caller = launch(dispatcher, start = CoroutineStart.UNDISPATCHED) { owner.claimConsent(id) }
            val delivery = withTimeout(5000) { dispatcher.continuations.receive() }
            assertNotNull(journal.operation()!!.consentToken)
            caller.cancel()
            delivery.run()
            withTimeout(5000) {
                while (!caller.isCompleted) dispatcher.continuations.receive().run()
            }
            assertTrue(caller.isCancelled)
            assertNull(journal.operation()!!.consentToken)
            assertNull(journal.operation()!!.consentOrdinals)
            assertEquals(TransferPhase.PAUSED.name, journal.operation()!!.phase)
            assertFalse(journal.items(id).single().writeGranted)
            owner.cancel(id)
            withTimeout(5000) { owner.observe().first { it?.phase == TransferPhase.CANCELLED } }
            owner.dismiss(id)
            assertNull(journal.operation())
        } finally {
            scope.cancel(); scope.coroutineContext[Job]!!.join()
            fixture.close()
        }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        val continuations = Channel<Runnable>(Channel.UNLIMITED)
        override fun dispatch(context: CoroutineContext, block: Runnable) { check(continuations.trySend(block).isSuccess) }
    }

    private class ConsentStorage(fixture: LibraryCoordinatorFixture) : TransferStorage {
        private val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, fixture.mediaStore, fixture.gates)
        override suspend fun source(key: MediaKey) = authority.source(MutationAction.TRASH, key).mapLeft { TransferFailure.UNAVAILABLE }
        override suspend fun consent(items: List<TransferItemEntity>): Either<TransferFailure, android.content.IntentSender> {
            val context = ApplicationProvider.getApplicationContext<Context>()
            return Either.Right(PendingIntent.getBroadcast(context, 0, Intent("test.transfer.cancel").setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
        override suspend fun volumes() = setOf("external_primary", "card")
        override suspend fun writable(folder: FolderId, kinds: Set<MediaKind>) = true
        override suspend fun create(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected creation")
        override suspend fun findStaging(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected staging")
        override suspend fun copy(item: TransferItemEntity, output: TransferOutput, stop: suspend () -> Boolean): Nothing = error("Unexpected copy")
        override suspend fun readOutput(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected output")
        override suspend fun checkOutput(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected hash")
        override suspend fun publish(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected publication")
        override suspend fun move(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected move")
        override suspend fun checkMoved(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected move check")
        override suspend fun removeSource(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected removal")
        override suspend fun verifyRemoval(item: TransferItemEntity, folder: FolderId): Nothing = error("Unexpected removal verification")
        override suspend fun checkRemoved(item: TransferItemEntity): Nothing = error("Unexpected removal check")
        override suspend fun discardPending(item: TransferItemEntity): Nothing = error("Unexpected discard")
    }
}
