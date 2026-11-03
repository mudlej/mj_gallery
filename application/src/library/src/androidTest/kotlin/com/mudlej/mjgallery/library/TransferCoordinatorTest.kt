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
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransferCoordinatorTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var storage: Storage
    private lateinit var coordinator: RoomMediaTransferCoordinator
    private lateinit var scope: CoroutineScope
    private val admission = MediaOperationAdmission()
    private val diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }
    private val sourceKey = key("external_primary", MediaKind.IMAGE, 1)
    private val target = FolderId("card", "Pictures/Target/")
    @Before fun setup() = runBlocking {
        fixture = LibraryCoordinatorFixture()
        fixture.mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1).copy(relativePath = "Pictures/Source/"))
        fixture.coordinator.refreshForTest()
        storage = Storage()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        coordinator = owner()
    }
    @After fun close() = runBlocking { scope.cancel(); scope.coroutineContext[Job]?.join(); fixture.close() }
    private fun owner() = RoomMediaTransferCoordinator(fixture.database, storage, admission, Dispatchers.IO, diagnostics).also { it.start(scope) }
    private suspend fun begin(kind: TransferKind) = coordinator.begin(kind, listOf(storage.source(sourceKey).getOrNull()!!.tile())).getOrNull()!!
    private suspend fun await(vararg phases: TransferPhase): MediaTransfer = withTimeout(5000) {
        coordinator.observe().first { it?.phase in phases }!!
    }
    private suspend fun grant() {
        val op = await(TransferPhase.CONSENT)
        val consent = coordinator.claimConsent(op.id).getOrNull()!!
        coordinator.consentResult(op.id, consent.token, true)
    }

    @Test fun draftHasNoProviderEffectsAndCancelReleasesSourceClaims() = runBlocking {
        val id = begin(TransferKind.COPY)
        assertEquals(TransferPhase.PICKING, await(TransferPhase.PICKING).phase)
        assertEquals(0, storage.creates)
        coordinator.browse(id, target)
        assertEquals(target, coordinator.observe().first()!!.browsing)
        coordinator.cancel(id)
        assertNull(coordinator.observe().first())
        assertNull(fixture.database.mutationDao().claimant(sourceKey.volumeName, sourceKey.kind.name, sourceKey.mediaStoreId))
        assertEquals(1, fixture.mediaStore.rows.size)
    }

    @Test fun draftPreservesKnownCaptureTimeWithoutInventingOneFromDateAdded() = runBlocking {
        val unknown = begin(TransferKind.COPY)
        assertNull(fixture.database.transferDao().items(unknown).single().captureTime)
        coordinator.cancel(unknown)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(dateTakenMillis = 1234000, timelineInstant = 1234000) }
        val known = begin(TransferKind.COPY)
        assertEquals(1234000L, fixture.database.transferDao().items(known).single().captureTime)
    }

    @Test fun copyPublishesVerifiedBytesAndKeepsSource() = runBlocking {
        val id = begin(TransferKind.COPY)
        assertTrue(coordinator.submit(id, target) is Either.Right)
        val done = await(TransferPhase.COMPLETE)
        assertEquals(1, done.finished)
        assertEquals(1, storage.copies)
        assertEquals(0, storage.removals)
        assertTrue(fixture.mediaStore.rows.any { it.matches(sourceKey) })
        assertEquals("card", done.items.single().result!!.volumeName)
        assertFalse(fixture.mediaStore.rows.single { it.volumeName == "card" }.isPending)
    }

    @Test fun crossVolumeMoveDoesNotRemoveBeforeCopyIsVerifiedAndPublished() = runBlocking {
        val id = begin(TransferKind.MOVE)
        coordinator.submit(id, target)
        grant()
        await(TransferPhase.COMPLETE)
        assertEquals(listOf("copy", "publish", "verify-removal", "remove"), storage.effects)
        assertEquals(1, storage.removals)
        assertFalse(fixture.mediaStore.rows.any { it.matches(sourceKey) })
    }

    @Test fun destinationVerificationFailureRetainsOriginalAndPublishedCopy() = runBlocking {
        storage.refuseRemovalVerification = true
        val id = begin(TransferKind.MOVE)
        coordinator.submit(id, target)
        grant()
        val failed = await(TransferPhase.ATTENTION)
        assertEquals(TransferFailure.VERIFY, failed.items.single().failure)
        assertEquals(0, storage.removals)
        assertEquals(2, fixture.mediaStore.rows.size)
    }

    @Test fun retrySourceRemovalNeverCreatesAnotherCopy() = runBlocking {
        storage.refuseRemoval = true
        val id = begin(TransferKind.MOVE)
        coordinator.submit(id, target)
        grant()
        assertEquals(TransferFailure.COPIED_ONLY, await(TransferPhase.ATTENTION).items.single().failure)
        storage.refuseRemoval = false
        coordinator.retry(id)
        grant()
        await(TransferPhase.COMPLETE)
        assertEquals(1, storage.creates)
        assertEquals(1, storage.copies)
        assertEquals(1, fixture.mediaStore.rows.size)
    }

    @Test fun interruptedPublicationIsInspectedWithoutRepeatingCopy() = runBlocking {
        storage.failAfterPublish = true
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        await(TransferPhase.ATTENTION)
        coordinator = owner()
        await(TransferPhase.ATTENTION)
        assertEquals(1, storage.copies)
        storage.failAfterPublish = false
        coordinator.retry(id)
        await(TransferPhase.COMPLETE)
        assertEquals(1, storage.copies)
        assertEquals(1, storage.creates)
    }

    @Test fun cancellationCleansOnlyPendingOutputAndKeepsSource() = runBlocking {
        storage.copyEntered = CompletableDeferred()
        storage.releaseCopy = CompletableDeferred()
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        storage.copyEntered!!.await()
        coordinator.cancel(id)
        storage.releaseCopy!!.complete(Unit)
        await(TransferPhase.CANCELLED)
        assertEquals(listOf(sourceKey), fixture.mediaStore.rows.map { key(it.volumeName, it.kind, it.mediaStoreId) })
        assertEquals(0, storage.removals)
        coordinator.dismiss(id)
        assertNull(coordinator.observe().first())
    }

    @Test fun sameVolumeMovePreservesIdentityAndDoesNotCopyBytes() = runBlocking {
        val id = begin(TransferKind.MOVE)
        val destination = target.copy(volumeName = sourceKey.volumeName)
        coordinator.submit(id, destination)
        grant()
        val result = await(TransferPhase.COMPLETE)
        assertEquals(sourceKey, result.items.single().result)
        assertEquals(destination.relativePath, fixture.mediaStore.rows.single().relativePath)
        assertEquals(0, storage.copies)
        assertEquals(0, storage.removals)
    }

    @Test fun replacedSourceBeforeSubmissionIsNotCopied() = runBlocking {
        val id = begin(TransferKind.COPY)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(generationAdded = 9, dateAdded = it.dateAdded + 1) }
        coordinator.submit(id, target)
        val result = await(TransferPhase.ATTENTION)
        assertTrue(result.needsReview)
        assertEquals(TransferFailure.CHANGED, result.items.single().failure)
        assertEquals(0, storage.creates)
    }

    @Test fun metadataOnlyUpdateBeforeSubmissionStillMoves() = runBlocking {
        val id = begin(TransferKind.MOVE)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(generationModified = it.generationModified + 5) }
        val destination = target.copy(volumeName = sourceKey.volumeName)
        coordinator.submit(id, destination)
        grant()
        val result = await(TransferPhase.COMPLETE)
        assertEquals(sourceKey, result.items.single().result)
    }

    @Test fun stagedDestinationAndSourceStayClaimedUntilTheOperationIsAcknowledged() = runBlocking {
        storage.copyEntered = CompletableDeferred()
        storage.releaseCopy = CompletableDeferred()
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        storage.copyEntered!!.await()
        val output = fixture.database.transferDao().items(id).single()
        assertEquals(id, fixture.database.mutationDao().claimant(target.volumeName, "IMAGE", output.outputId!!))
        assertEquals(id, fixture.database.mutationDao().claimant(sourceKey.volumeName, "IMAGE", sourceKey.mediaStoreId))
        withTimeout(500) {
            fixture.gates.withVolume(sourceKey.volumeName) { }
            fixture.gates.withVolume(target.volumeName) { }
        }
        storage.releaseCopy!!.complete(Unit)
        await(TransferPhase.COMPLETE)
        coordinator.dismiss(id)
        assertNull(fixture.database.mutationDao().claimant(target.volumeName, "IMAGE", output.outputId!!))
    }

    @Test fun movingToTheSameFolderIsANoOpWithoutWriteConsent() = runBlocking {
        val id = begin(TransferKind.MOVE)
        coordinator.submit(id, FolderId(sourceKey.volumeName, "Pictures/Source/"))
        val result = await(TransferPhase.COMPLETE)
        assertTrue(result.items.single().alreadyHere)
        assertEquals(0, storage.copies)
        assertEquals(0, storage.removals)
    }

    @Test fun aBatchSharesWriteAuthorizationAndStillVerifiesEachMove() = runBlocking {
        fixture.mediaStore.rows += row("external_primary", MediaKind.IMAGE, 2).copy(relativePath = "Pictures/Source/")
        fixture.coordinator.refreshForTest()
        val items = fixture.mediaStore.rows.map { storage.source(key(it.volumeName, it.kind, it.mediaStoreId)).getOrNull()!!.tile() }
        val id = coordinator.begin(TransferKind.MOVE, items).getOrNull()!!
        coordinator.submit(id, target)
        grant()
        assertEquals(2, await(TransferPhase.COMPLETE).finished)
        assertEquals(listOf(2), storage.consentSizes)
        assertEquals(2, storage.removals)
    }

    @Test fun interruptedInsertIsFoundByItsJournaledStagingName() = runBlocking {
        storage.interruptAfterCreate = true
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        await(TransferPhase.PAUSED)
        assertNull(fixture.database.transferDao().items(id).single().outputUri)
        assertEquals(2, fixture.mediaStore.rows.size)
        storage.interruptAfterCreate = false
        coordinator = owner()
        await(TransferPhase.PAUSED)
        coordinator.retry(id)
        await(TransferPhase.COMPLETE)
        assertEquals(1, storage.creates)
        assertEquals(2, fixture.mediaStore.rows.size)
    }

    @Test fun draftRestorationAndBackgroundPauseRequireExplicitSubmission() = runBlocking {
        val id = begin(TransferKind.COPY)
        coordinator.browse(id, target)
        coordinator = owner()
        assertEquals(target, await(TransferPhase.PICKING).browsing)
        coordinator.setForeground(false)
        coordinator.submit(id, target)
        await(TransferPhase.PAUSED)
        assertEquals(0, storage.creates)
        coordinator.setForeground(true)
        assertEquals(TransferPhase.PAUSED, coordinator.observe().first()!!.phase)
        coordinator.retry(id)
        assertEquals(1, await(TransferPhase.COMPLETE).finished)
    }

    @Test fun cancelledMoveWhoseSourceWasReplacedStillEndsAndReleasesItsClaims() = runBlocking {
        val id = begin(TransferKind.MOVE)
        storage.failMove = true
        coordinator.submit(id, target.copy(volumeName = sourceKey.volumeName))
        grant()
        await(TransferPhase.ATTENTION)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(dateAdded = it.dateAdded + 1) }
        coordinator.cancel(id)
        val ended = await(TransferPhase.CANCELLED)
        assertTrue(ended.needsReview)
        coordinator.dismiss(id)
        withTimeout(5000) { coordinator.observe().first { it == null } }
        assertNull(fixture.database.mutationDao().claimant(sourceKey.volumeName, sourceKey.kind.name, sourceKey.mediaStoreId))
        assertTrue(coordinator.begin(TransferKind.COPY, listOf(storage.source(sourceKey).getOrNull()!!.tile())) is Either.Right)
    }

    @Test fun cancelledCopiedMoveRequiresReviewUntilDismissed() = runBlocking {
        storage.refuseRemovalVerification = true
        val id = begin(TransferKind.MOVE)
        coordinator.submit(id, target)
        grant()
        await(TransferPhase.ATTENTION)
        coordinator.cancel(id)
        val cancelled = await(TransferPhase.CANCELLED)
        assertTrue(cancelled.needsReview)
        assertEquals(TransferFailure.COPIED_ONLY, cancelled.items.single().failure)
        assertEquals(2, fixture.mediaStore.rows.size)
        assertEquals(id, fixture.database.mutationDao().claimant(sourceKey.volumeName, sourceKey.kind.name, sourceKey.mediaStoreId))
        assertEquals(Either.Left(TransferFailure.BUSY), coordinator.retry(id))
        coordinator.dismiss(id)
        assertNull(coordinator.observe().first())
    }

    @Test fun stoppingTheRunnerDoesNotExposeCancellationBeforeCleanupCanRequireReview() = runBlocking {
        val id = begin(TransferKind.MOVE)
        val journal = fixture.database.transferDao()
        journal.put(journal.operation()!!.copy(phase = TransferPhase.RUNNING.name,
            destinationVolume = target.volumeName, destinationPath = target.relativePath))
        journal.put(journal.items(id).single().copy(phase = "COPIED"))
        TransferRunner(journal, storage, admission, fixture.database.mutationDao()) { true }.run(id) { true }
        assertEquals(TransferPhase.PAUSED.name, journal.operation()!!.phase)
        coordinator.cancel(id)
        val cancelled = await(TransferPhase.CANCELLED)
        assertTrue(cancelled.needsReview)
        assertEquals(TransferFailure.COPIED_ONLY, cancelled.items.single().failure)
    }

    @Test fun cancellationDuringPublicationDiscardsPendingBytesWithoutHashingAgain() = runBlocking {
        storage.publishEntered = CompletableDeferred()
        storage.releasePublish = CompletableDeferred()
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        storage.publishEntered!!.await()
        val hashes = storage.hashCalls
        coordinator.cancel(id)
        val cancelled = await(TransferPhase.CANCELLED)
        assertFalse(cancelled.needsReview)
        assertEquals(hashes, storage.hashCalls)
        assertEquals(1, storage.discards)
        assertEquals(listOf(sourceKey), fixture.mediaStore.rows.map { key(it.volumeName, it.kind, it.mediaStoreId) })
    }

    @Test fun cancellationNeverDiscardsAnUnverifiablePublishedOutput() = runBlocking {
        storage.failAfterPublish = true
        val id = begin(TransferKind.COPY)
        coordinator.submit(id, target)
        await(TransferPhase.ATTENTION)
        storage.refuseOutputVerification = true
        coordinator.cancel(id)
        assertTrue(await(TransferPhase.CANCELLED).needsReview)
        assertEquals(0, storage.discards)
        assertEquals(2, fixture.mediaStore.rows.size)
    }

    @Test fun persistedRunningMoveRequiresExplicitContinuationAndFreshConsent() = runBlocking {
        assertRecoveredMoveNeedsConsent(TransferPhase.RUNNING, "COPIED")
    }

    @Test fun persistedConsentMoveVoidsTheOldTokenAndRequiresAFreshGrant() = runBlocking {
        assertRecoveredMoveNeedsConsent(TransferPhase.CONSENT, "COPIED")
    }

    @Test fun persistedRemovalIsInspectedAndRequiresAFreshGrantBeforeAnotherDelete() = runBlocking {
        assertRecoveredMoveNeedsConsent(TransferPhase.RUNNING, "REMOVING")
    }

    @Test fun cancellationOfPendingRemovalDoesNotHashItsOutput() = runBlocking {
        val id = seedPersistedMove(TransferPhase.RUNNING, "REMOVING")
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.volumeName == target.volumeName) it.copy(isPending = true) else it }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        coordinator = owner()
        await(TransferPhase.PAUSED)
        val hashes = storage.hashCalls
        coordinator.cancel(id)
        assertTrue(await(TransferPhase.CANCELLED).needsReview)
        assertEquals(hashes, storage.hashCalls)
        assertEquals(1, storage.discards)
        assertEquals(0, storage.removals)
    }

    private suspend fun assertRecoveredMoveNeedsConsent(phase: TransferPhase, itemPhase: String) {
        val id = seedPersistedMove(phase, itemPhase)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        coordinator = owner()
        coordinator.setForeground(true)
        await(TransferPhase.PAUSED)
        val journal = fixture.database.transferDao()
        awaitCondition { !journal.items(id).single().writeGranted }
        assertNull(journal.operation()!!.consentToken)
        assertEquals(0, storage.removals)
        assertTrue(coordinator.retry(id) is Either.Right)
        await(TransferPhase.CONSENT)
        assertEquals(0, storage.removals)
        grant()
        await(TransferPhase.COMPLETE)
        assertEquals(1, storage.removals)
        assertEquals(1, storage.copies)
    }

    private suspend fun seedPersistedMove(phase: TransferPhase, itemPhase: String): String {
        val id = begin(TransferKind.MOVE)
        scope.cancel(); scope.coroutineContext[Job]!!.join()
        val journal = fixture.database.transferDao()
        val source = journal.items(id).single()
        val output = storage.create(source, target).getOrNull()!!
        val digest = storage.copy(source, output) { false }.getOrNull()!!
        val copied = source.copy(outputUri = output.uri, outputId = output.key.mediaStoreId, outputVersion = output.version,
            digest = digest.hash, bytes = digest.bytes)
        val published = storage.publish(copied, target).getOrNull()!!
        journal.put(copied.copy(phase = itemPhase, writeGranted = true, outputName = published.displayName))
        journal.put(journal.operation()!!.copy(phase = phase.name, destinationVolume = target.volumeName,
            destinationPath = target.relativePath, consentToken = "stale-token".takeIf { phase == TransferPhase.CONSENT },
            consentOrdinal = 0, consentOrdinals = "0", consentKind = "WRITE"))
        return id
    }

    private inner class Storage : TransferStorage {
        private val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, fixture.mediaStore, fixture.gates)
        var creates = 0; var copies = 0; var removals = 0
        var hashCalls = 0; var discards = 0
        var refuseOutputVerification = false
        var publishEntered: CompletableDeferred<Unit>? = null; var releasePublish: CompletableDeferred<Unit>? = null
        var refuseRemoval = false; var refuseRemovalVerification = false; var failAfterPublish = false
        var interruptAfterCreate = false
        var failMove = false
        var copyEntered: CompletableDeferred<Unit>? = null; var releaseCopy: CompletableDeferred<Unit>? = null
        val effects = mutableListOf<String>()
        val consentSizes = mutableListOf<Int>()
        private val hash = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(42)).joinToString("") { "%02x".format(it) }
        override suspend fun source(key: MediaKey) = authority.source(MutationAction.TRASH, key).mapLeft { TransferFailure.UNAVAILABLE }
        override suspend fun volumes() = fixture.volumes.names
        override suspend fun writable(folder: FolderId, kinds: Set<MediaKind>) = folder.volumeName in volumes() && validTransferDestination(folder, kinds)
        override suspend fun findStaging(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, TransferOutput?> = Either.Right(
            fixture.mediaStore.rows.firstOrNull { it.volumeName == folder.volumeName && it.displayName == item.stagingName() }?.let {
                val key = key(it.volumeName, it.kind, it.mediaStoreId)
                TransferOutput(key, key.shareUri().toString(), "v1")
            })
        override suspend fun create(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, TransferOutput> {
            findStaging(item, folder).getOrNull()?.let { return Either.Right(it) }
            creates++
            val key = key(folder.volumeName, MediaKind.valueOf(item.kind), 100L + creates)
            fixture.mediaStore.rows += row(key.volumeName, key.kind, key.mediaStoreId).copy(
                displayName = item.stagingName(), relativePath = folder.relativePath, isPending = true)
            if (interruptAfterCreate) throw CancellationException("Process stopped after provider insert")
            return Either.Right(TransferOutput(key, key.shareUri().toString(), "v1"))
        }
        override suspend fun copy(item: TransferItemEntity, output: TransferOutput, stop: suspend () -> Boolean): Either<TransferFailure, TransferDigest> {
            copyEntered?.complete(Unit); releaseCopy?.await()
            if (stop()) return Either.Left(TransferFailure.CANCELLED)
            effects += "copy"; copies++
            return Either.Right(TransferDigest(item.sourceSize, hash))
        }
        override suspend fun readOutput(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia?> =
            Either.Right(fixture.mediaStore.rows.firstOrNull { it.volumeName == folder.volumeName && it.mediaStoreId == item.outputId })
        override suspend fun checkOutput(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia> {
            hashCalls++
            val row = readOutput(item, folder).getOrNull()
            return if (!refuseOutputVerification && row != null && item.digest == hash) Either.Right(row) else Either.Left(TransferFailure.VERIFY)
        }
        override suspend fun publish(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia> {
            publishEntered?.complete(Unit); releasePublish?.await()
            effects += "publish"
            val row = checkOutput(item, folder).getOrNull()!!.copy(isPending = false, displayName = item.sourceName)
            fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.volumeName == row.volumeName && it.mediaStoreId == row.mediaStoreId) row else it }
            fixture.coordinator.refreshForTest()
            return if (failAfterPublish) Either.Left(TransferFailure.UNAVAILABLE) else Either.Right(row)
        }
        override suspend fun move(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia> {
            if (failMove) return Either.Left(TransferFailure.CHANGED)
            val row = fixture.mediaStore.rows.first { it.matches(item.key()) }.copy(relativePath = folder.relativePath)
            fixture.mediaStore.rows = listOf(row)
            fixture.coordinator.refreshForTest()
            return Either.Right(row)
        }
        override suspend fun checkMoved(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia> =
            fixture.mediaStore.rows.firstOrNull { it.matches(item.key()) && it.relativePath == folder.relativePath }?.let { Either.Right(it) }
                ?: Either.Left(TransferFailure.VERIFY)
        override suspend fun verifyRemoval(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, Long> {
            effects += "verify-removal"
            return if (refuseRemovalVerification || checkOutput(item, folder) is Either.Left) Either.Left(TransferFailure.VERIFY)
                else Either.Right(item.sourceGeneration)
        }
        override suspend fun removeSource(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, Unit> {
            if (refuseRemoval) return Either.Left(TransferFailure.COPIED_ONLY)
            effects += "remove"; removals++
            fixture.mediaStore.rows = fixture.mediaStore.rows.filterNot { it.matches(item.key()) }
            fixture.coordinator.refreshForTest()
            return Either.Right(Unit)
        }
        override suspend fun checkRemoved(item: TransferItemEntity): Either<TransferFailure, Unit> =
            if (fixture.mediaStore.rows.none { it.matches(item.key()) }) Either.Right(Unit) else Either.Left(TransferFailure.COPIED_ONLY)
        override suspend fun discardPending(item: TransferItemEntity): Either<TransferFailure, Unit> {
            discards++
            if (fixture.mediaStore.rows.any { it.mediaStoreId == item.outputId && !it.isPending }) return Either.Left(TransferFailure.VERIFY)
            fixture.mediaStore.rows = fixture.mediaStore.rows.filterNot { it.mediaStoreId == item.outputId && it.isPending }
            return Either.Right(Unit)
        }
        override suspend fun consent(items: List<TransferItemEntity>): Either<TransferFailure, android.content.IntentSender> {
            consentSizes += items.size
            val context = ApplicationProvider.getApplicationContext<Context>()
            return Either.Right(PendingIntent.getBroadcast(context, items.first().ordinal, Intent("test.transfer").setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
    }
}
