package com.mudlej.mjgallery.library

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MutationCoordinatorTest {
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var coordinator: RoomMutationCoordinator
    private var requests = 0
    private val firstKey = key("external_primary", MediaKind.IMAGE, 1)
    private val secondKey = key("external_primary", MediaKind.IMAGE, 2)
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        coordinator = newCoordinator()
    }
    @After fun close() = fixture.close()

    private fun newCoordinator() = RoomMutationCoordinator(fixture.database,
        MutationAuthority(fixture.database, fixture.permission, fixture.volumes, fixture.mediaStore, fixture.gates),
        object : MutationConsentGateway {
            override suspend fun create(action: MutationAction, uris: List<String>) = Either.Right(
                PendingIntent.getBroadcast(context, ++requests, Intent("test.mutation").setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender,
            )
        }, object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }, Dispatchers.IO)

    private suspend fun initialize() {
        fixture.mediaStore.rows = listOf(row("external_primary", MediaKind.IMAGE, 1), row("external_primary", MediaKind.IMAGE, 2))
        fixture.coordinator.refreshForTest()
    }

    @Test fun acceptedIntentIsDurableAndDuplicateJoinsWithoutSecondLaunch() = runTest {
        initialize()
        val review = checkNotNull(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull())
        val id = checkNotNull(coordinator.accept(review).getOrNull())
        assertEquals(id, coordinator.accept(review).getOrNull())
        val claim = checkNotNull(coordinator.claimConsent(id).getOrNull())
        assertNull(coordinator.claimConsent(id).getOrNull())
        assertEquals(1, requests)
        coordinator.consentResult(id, claim.batchId, "stale-token", true)
        assertEquals(MutationPhase.WAITING_CONSENT, coordinator.observe(id).first()!!.phase)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(1, result.changed)
        assertEquals(1, fixture.database.libraryDao().timelineCount())
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        assertEquals(1, requests)
    }

    @Test fun unrelatedProviderUpdateDuringPreflightRechecksTheExactItem() = runTest {
        initialize()
        fixture.mediaStore.afterExact = {
            fixture.mediaStore.afterExact = {}
            fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 2)
        }
        val review = coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!
        assertEquals(listOf(firstKey), review.items.map { it.key })
        assertTrue(review.rejected.isEmpty())
        assertEquals(0, requests)
    }

    @Test fun unrelatedProviderUpdateAfterTrashRechecksWithoutRepeatingTheMutation() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        fixture.mediaStore.afterExact = {
            fixture.mediaStore.afterExact = {}
            fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 2)
        }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(1, result.changed)
        assertEquals(0, result.unresolved)
        assertEquals(1, requests)
    }

    @Test fun continuallyChangingProviderStillConfirmsFromOneAtomicRead() = runTest {
        initialize()
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(isTrashed = true) }
        val id = coordinator.accept(coordinator.prepare(MutationAction.PERMANENT_DELETE, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.filter { it.mediaStoreId != 1L }
        var reads = 0
        fixture.mediaStore.afterExact = {
            reads++
            fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 1L + reads)
        }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(1, result.changed)
        assertEquals(0, result.unresolved)
        assertEquals(1, reads)
        assertEquals(1, requests)
        assertNull(fixture.database.mutationDao().claimant("external_primary", "IMAGE", 1))
    }

    @Test fun replacementBeforeVerificationIsNotReportedAsSuccess() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map {
            if (it.mediaStoreId == 1L) it.copy(isTrashed = true, dateAdded = it.dateAdded + 1) else it
        }
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 2)
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(0, result.changed)
        assertEquals(MutationReason.SOURCE_CHANGED, result.items.single().reason)
        assertEquals(0, result.unresolved)
        assertEquals(1, result.unchanged)
        assertNull(fixture.database.mutationDao().claimant("external_primary", "IMAGE", 1))
        assertEquals(1, requests)
    }

    @Test fun sourceChangeInvalidatesReviewAndConsentWithoutDroppingAnItem() = runTest {
        initialize()
        val review = checkNotNull(coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull())
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 2L) it.copy(dateAdded = it.dateAdded + 1) else it }
        assertEquals(MutationFailure.SOURCE_CHANGED, coordinator.accept(review).leftOrNull())
        assertEquals(0, requests)
        val fresh = coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!
        val id = coordinator.accept(fresh).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 2L) it.copy(dateAdded = it.dateAdded + 2) else it }
        assertEquals(MutationFailure.SOURCE_CHANGED, coordinator.claimConsent(id).leftOrNull())
        assertEquals(2, coordinator.observe(id).first()!!.unchanged)
        assertEquals(0, requests)
    }

    @Test fun modifiedGenerationAloneDoesNotInvalidateReviewedBatch() = runTest {
        initialize()
        val review = coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(generationModified = 2) }
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", 2)
        val id = coordinator.accept(review).getOrNull()!!
        assertEquals(listOf(firstKey, secondKey), coordinator.observe(id).first()!!.items.map { it.key })
        assertNotNull(coordinator.claimConsent(id).getOrNull())
        assertEquals(1, requests)
    }

    @Test fun pathChangeStillInvalidatesReviewedBatch() = runTest {
        initialize()
        val review = coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map {
            if (it.mediaStoreId == 2L) it.copy(relativePath = "Pictures/Moved/") else it
        }
        assertEquals(MutationFailure.SOURCE_CHANGED, coordinator.accept(review).leftOrNull())
        assertTrue(coordinator.pending().first().isEmpty())
        assertEquals(0, requests)
    }

    @Test fun pathChangeDuringFirstBatchRejectsLaterBatchConsent() = runTest {
        initialize()
        val cardKey = key("card", MediaKind.IMAGE, 3)
        fixture.mediaStore.rows += row("card", MediaKind.IMAGE, 3)
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(relativePath = "DCIM/Camera/") }
        fixture.coordinator.refreshForTest()
        val review = coordinator.prepare(MutationAction.TRASH, listOf(cardKey, firstKey)).getOrNull()!!
        val id = coordinator.accept(review).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        assertEquals(listOf("DCIM/Camera/", "DCIM/Camera/"),
            fixture.database.mutationDao().items(id.value).map { it.relativePath })
        fixture.mediaStore.rows = fixture.mediaStore.rows.map {
            if (it.volumeName == "card") it.copy(isTrashed = true, generationModified = 2)
            else it.copy(relativePath = "Pictures/Moved/", generationModified = 2)
        }
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("card", "v1", 2)
            .withFence("external_primary", "v1", 2)
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        assertEquals(MutationFailure.SOURCE_CHANGED, coordinator.claimConsent(id).leftOrNull())
        val result = coordinator.observe(id).first()!!
        assertEquals(1, result.changed)
        assertEquals(1, result.unchanged)
        assertEquals(MutationReason.SOURCE_CHANGED, result.items.single { it.key == firstKey }.reason)
        assertNull(fixture.database.mutationDao().claimant("external_primary", "IMAGE", 1))
        assertEquals(1, requests)
    }

    @Test fun providerDisagreementIsPartialEvenWithApprovedCallback() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(MutationPhase.PARTIAL, result.phase)
        assertEquals(1, result.changed)
        assertEquals(1, result.unchanged)
        assertEquals(MutationReason.PROVIDER_DISAGREED, result.items[1].reason)
    }

    @Test fun claimReleaseRetainsOnlyUnresolvedKeysOfTheRequestedOperation() = runTest {
        initialize()
        val journal = fixture.database.mutationDao()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!).getOrNull()!!
        val cardKey = key("card", MediaKind.IMAGE, 1)
        fixture.mediaStore.rows += row("card", MediaKind.IMAGE, 1)
        fixture.coordinator.refreshForTest()
        val other = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(cardKey)).getOrNull()!!).getOrNull()!!
        val unresolved = journal.items(id.value).first()
        journal.updateItem(unresolved.copy(status = MutationItemStatus.UNRESOLVED.name))
        journal.releaseResolvedClaims(id.value)
        assertEquals(id.value, journal.claimant("external_primary", "IMAGE", 1))
        assertNull(journal.claimant("external_primary", "IMAGE", 2))
        assertEquals(other.value, journal.claimant("card", "IMAGE", 1))
        journal.updateItem(unresolved.copy(status = MutationItemStatus.UNCHANGED.name))
        journal.releaseResolvedClaims(id.value)
        assertNull(journal.claimant("external_primary", "IMAGE", 1))
        assertEquals(other.value, journal.claimant("card", "IMAGE", 1))
    }

    @Test fun cancellationKeepsProjectionAndStopsFutureVolumeConsent() = runTest {
        initialize()
        val cardKey = key("card", MediaKind.IMAGE, 3)
        fixture.mediaStore.rows += row("card", MediaKind.IMAGE, 3)
        fixture.coordinator.refreshForTest()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey, cardKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        coordinator.consentResult(id, claim.batchId, claim.launchToken, false)
        assertEquals(0, coordinator.observe(id).first()!!.changed)
        assertEquals(3, fixture.database.libraryDao().timelineCount())
        assertNull(coordinator.claimConsent(id).getOrNull())
        assertEquals(1, requests)
    }

    @Test fun processRecoveryVerifiesEffectAndNeverReplaysConsent() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        assertNotNull(coordinator.claimConsent(id).getOrNull())
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        coordinator = newCoordinator()
        coordinator.recover()
        coordinator.recover()
        assertEquals(1, coordinator.observe(id).first()!!.changed)
        assertNull(coordinator.claimConsent(id).getOrNull())
        assertEquals(1, requests)
    }

    @Test fun processRecoveryKeepsTheAcceptedTrashTime() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val acceptedAt = fixture.database.mutationDao().operation(id.value)!!.createdAtMillis
        assertNotNull(coordinator.claimConsent(id).getOrNull())
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        coordinator = newCoordinator()
        coordinator.recover()
        assertEquals(1, coordinator.observe(id).first()!!.changed)
        val trashedAt = requireNotNull(RoomTrashReader(fixture.database).exact(firstKey).getOrNull()?.trashedAtMillis)
        assertEquals(acceptedAt, trashedAt)
    }

    @Test fun missingVolumeKeepsUnresolvedClaimsUntilExplicitVerification() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.volumes.names = emptySet()
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        assertEquals(1, coordinator.observe(id).first()!!.unresolved)
        fixture.volumes.names = setOf("external_primary", "card")
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        coordinator.checkAgain(id)
        assertEquals(1, coordinator.observe(id).first()!!.changed)
        assertEquals(1, requests)
        assertTrue(fixture.database.mutationDao().claimant("external_primary", "IMAGE", 1) == null)
    }
    @Test fun restoreAndDeleteRequireVerifiedProviderPostconditions() = runTest {
        initialize()
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(isTrashed = true) }
        val restore = coordinator.accept(coordinator.prepare(MutationAction.RESTORE, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        var claim = coordinator.claimConsent(restore).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = false) else it }
        coordinator.consentResult(restore, claim.batchId, claim.launchToken, true)
        assertEquals(1, coordinator.observe(restore).first()!!.changed)
        val delete = coordinator.accept(coordinator.prepare(MutationAction.PERMANENT_DELETE, listOf(secondKey)).getOrNull()!!).getOrNull()!!
        claim = coordinator.claimConsent(delete).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.filter { it.mediaStoreId != 2L }
        coordinator.consentResult(delete, claim.batchId, claim.launchToken, true)
        assertEquals(1, coordinator.observe(delete).first()!!.changed)
        assertEquals(1, fixture.database.libraryDao().timelineCount())
    }

    @Test fun overlappingActionsAreBlockedAndTwoOperationsNeverOwnConsentTogether() = runTest {
        initialize()
        val first = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val overlapping = coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!
        assertEquals(MutationFailure.BUSY, coordinator.accept(overlapping).leftOrNull())
        val second = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(secondKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(first).getOrNull()!!
        assertEquals(MutationFailure.BUSY, coordinator.claimConsent(second).leftOrNull())
        coordinator.consentResult(first, claim.batchId, claim.launchToken, false)
        assertNull(coordinator.claimConsent(second).getOrNull())
        assertEquals(1, coordinator.observe(second).first()!!.unchanged)
        val retried = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(secondKey)).getOrNull()!!).getOrNull()!!
        assertNotNull(coordinator.claimConsent(retried).getOrNull())
        assertEquals(2, requests)
    }

    @Test fun permissionLossCannotProveDeletionAndUnresolvedCannotBeAcknowledgedAway() = runTest {
        initialize()
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(isTrashed = true) }
        val id = coordinator.accept(coordinator.prepare(MutationAction.PERMANENT_DELETE, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.permission.scope = DENIED
        fixture.mediaStore.rows = emptyList()
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        assertEquals(1, coordinator.observe(id).first()!!.unresolved)
        coordinator.acknowledge(id)
        assertTrue(coordinator.pending().first().any { it.id == id })
        fixture.permission.scope = FULL
        coordinator.checkAgain(id)
        assertEquals(1, coordinator.observe(id).first()!!.changed)
        assertEquals(1, requests)
    }

    @Test fun recoveryBeforeLaunchStopsTheUnattemptedOperation() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        coordinator = newCoordinator()
        coordinator.recover()
        assertEquals(1, coordinator.observe(id).first()!!.unchanged)
        assertNull(coordinator.claimConsent(id).getOrNull())
        assertEquals(0, requests)
    }

    @Test fun cancellationBeforeAcceptancePropagatesAndLeavesNoJournal() = runTest {
        initialize()
        fixture.mediaStore.beforeExact = { throw kotlinx.coroutines.CancellationException("controlled") }
        var cancelled = false
        try {
            coordinator.prepare(MutationAction.TRASH, listOf(firstKey))
        } catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertTrue(coordinator.pending().first().isEmpty())
    }

    @Test fun cancellationAfterProviderEffectRetainsUnresolvedAndCheckAgainOnlyVerifies() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
        fixture.mediaStore.beforeExact = { throw kotlinx.coroutines.CancellationException("controlled verification") }
        var cancelled = false
        try { coordinator.consentResult(id, claim.batchId, claim.launchToken, true) }
        catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertEquals(1, coordinator.observe(id).first()!!.unresolved)
        fixture.mediaStore.beforeExact = {}
        coordinator.checkAgain(id)
        assertEquals(1, coordinator.observe(id).first()!!.changed)
        assertEquals(1, requests)
    }

    @Test fun synchronousCallbackHandoffSurvivesCallingScopeCancellation() = runTest {
        initialize()
        val process = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val caller = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            coordinator.start(process)
            val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
            val claim = coordinator.claimConsent(id).getOrNull()!!
            fixture.mediaStore.rows = fixture.mediaStore.rows.map { if (it.mediaStoreId == 1L) it.copy(isTrashed = true) else it }
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            fixture.mediaStore.beforeExact = { entered.complete(Unit); release.await() }
            caller.launch { coordinator.deliverConsentResult(id, claim.batchId, claim.launchToken, true) }.join()
            entered.await()
            caller.cancel()
            release.complete(Unit)
            awaitCondition { coordinator.observe(id).first()?.changed == 1 }
            assertEquals(1, requests)
        } finally { caller.cancel(); process.cancel() }
    }

    @Test fun missingItemProducesExplicitSubsetReviewAndZeroValidCannotBeAccepted() = runTest {
        initialize()
        fixture.mediaStore.rows = fixture.mediaStore.rows.filter { it.mediaStoreId != 2L }
        val review = coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey)).getOrNull()!!
        assertEquals(listOf(firstKey), review.items.map { it.key })
        assertEquals(listOf(MutationRejectedItem(secondKey, MutationReason.ITEM_MISSING)), review.rejected)
        assertEquals(1, review.batchCount)
        assertEquals(0, requests)
        val id = coordinator.accept(review).getOrNull()!!
        assertEquals(listOf(firstKey), coordinator.observe(id).first()!!.items.map { it.key })
        val empty = coordinator.prepare(MutationAction.TRASH, listOf(secondKey)).getOrNull()!!
        assertTrue(empty.items.isEmpty())
        assertEquals(1, empty.rejected.size)
        assertEquals(MutationFailure.EMPTY, coordinator.accept(empty).leftOrNull())
    }

    @Test fun thousandItemTrashAdvancesRevisionAtMostOncePerChunk() = runTest {
        val count = 1_000
        val keys = (1L..count.toLong()).map { key("external_primary", MediaKind.IMAGE, it) }
        fixture.mediaStore.rows = keys.map { row("external_primary", MediaKind.IMAGE, it.mediaStoreId) }
        fixture.coordinator.refreshForTest()
        val revisionBefore = fixture.database.libraryDao().projectionSnapshot()!!.presentationRevision
        val trashRevisionBefore = fixture.database.trashDao().revision() ?: 0L
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, keys).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(isTrashed = true) }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(MutationPhase.COMPLETE, result.phase)
        assertEquals(count, result.changed)
        assertEquals(0, result.unresolved)
        assertTrue(fixture.database.mutationDao().items(id.value).all { it.status == MutationItemStatus.CHANGED.name })
        val allowedAdvances = ((count + MUTATION_VERIFY_CHUNK - 1) / MUTATION_VERIFY_CHUNK).toLong()
        assertTrue(fixture.database.libraryDao().projectionSnapshot()!!.presentationRevision - revisionBefore <= allowedAdvances)
        assertTrue((fixture.database.trashDao().revision() ?: 0L) - trashRevisionBefore <= allowedAdvances)
        assertEquals(0, fixture.database.libraryDao().timelineCount())
    }

    @Test fun oneFailedItemInChunkDoesNotChangeOtherResults() = runTest {
        initialize()
        val thirdKey = key("external_primary", MediaKind.IMAGE, 3)
        fixture.mediaStore.rows += row("external_primary", MediaKind.IMAGE, 3)
        fixture.coordinator.refreshForTest()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey, secondKey, thirdKey))
            .getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map {
            if (it.mediaStoreId == 2L) it else it.copy(isTrashed = true)
        }
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        val result = coordinator.observe(id).first()!!
        assertEquals(MutationPhase.PARTIAL, result.phase)
        assertEquals(2, result.changed)
        assertEquals(1, result.unchanged)
        assertEquals(MutationItemStatus.CHANGED, result.items.single { it.key == firstKey }.status)
        assertEquals(MutationItemStatus.CHANGED, result.items.single { it.key == thirdKey }.status)
        val failed = result.items.single { it.key == secondKey }
        assertEquals(MutationItemStatus.UNCHANGED, failed.status)
        assertEquals(MutationReason.PROVIDER_DISAGREED, failed.reason)
        val journalItems = fixture.database.mutationDao().items(id.value).associateBy { it.key() }
        assertEquals(MutationItemStatus.CHANGED.name, journalItems.getValue(firstKey).status)
        assertEquals(MutationItemStatus.CHANGED.name, journalItems.getValue(thirdKey).status)
        assertEquals(MutationItemStatus.UNCHANGED.name, journalItems.getValue(secondKey).status)
        assertEquals(1, fixture.database.libraryDao().timelineCount())
    }

    @Test fun recoveryAfterStopBetweenChunksFinishesRemainingItems() = runTest {
        val count = MUTATION_VERIFY_CHUNK + 100
        val keys = (1L..count.toLong()).map { key("external_primary", MediaKind.IMAGE, it) }
        fixture.mediaStore.rows = keys.map { row("external_primary", MediaKind.IMAGE, it.mediaStoreId) }
        fixture.coordinator.refreshForTest()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, keys).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.rows = fixture.mediaStore.rows.map { it.copy(isTrashed = true) }
        var exactCalls = 0
        fixture.mediaStore.beforeExact = {
            exactCalls++
            if (exactCalls > MUTATION_VERIFY_CHUNK) throw kotlinx.coroutines.CancellationException("stop between chunks")
        }
        var cancelled = false
        try { coordinator.consentResult(id, claim.batchId, claim.launchToken, true) }
        catch (_: kotlinx.coroutines.CancellationException) { cancelled = true }
        assertTrue(cancelled)
        val interrupted = coordinator.observe(id).first()!!
        assertEquals(MUTATION_VERIFY_CHUNK, interrupted.changed)
        assertEquals(count - MUTATION_VERIFY_CHUNK, interrupted.unresolved)
        fixture.mediaStore.beforeExact = {}
        coordinator = newCoordinator()
        coordinator.recover()
        val result = coordinator.observe(id).first()!!
        assertEquals(MutationPhase.COMPLETE, result.phase)
        assertEquals(count, result.changed)
        assertEquals(0, result.unresolved)
        assertTrue(fixture.database.mutationDao().items(id.value).all { it.status == MutationItemStatus.CHANGED.name })
        assertEquals(0, fixture.database.libraryDao().timelineCount())
    }

    @Test fun lockedDatabaseBecomesStorageUnavailableInsteadOfThrowing() = runTest {
        initialize()
        val id = coordinator.accept(coordinator.prepare(MutationAction.TRASH, listOf(firstKey)).getOrNull()!!).getOrNull()!!
        val claim = coordinator.claimConsent(id).getOrNull()!!
        fixture.mediaStore.beforeExact = { throw SQLiteDatabaseLockedException("locked") }
        assertEquals(Either.Left(MutationFailure.STORAGE_UNAVAILABLE), coordinator.prepare(MutationAction.TRASH, listOf(secondKey)))
        coordinator.consentResult(id, claim.batchId, claim.launchToken, true)
        fixture.mediaStore.beforeExact = {}
        assertEquals(MutationPhase.UNRESOLVED, coordinator.observe(id).first()!!.phase)
        fixture.mediaStore.beforeExact = { throw SQLiteException("bad sql") }
        var defect: Throwable? = null
        try { coordinator.prepare(MutationAction.TRASH, listOf(secondKey)) } catch (failure: SQLiteException) { defect = failure }
        assertEquals("bad sql", defect?.message)
        fixture.mediaStore.beforeExact = {}
    }
}
