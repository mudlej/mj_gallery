package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.library.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TrashAndMutationTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    @Test fun `irreversible delay uses elapsed time and correct batch boundaries`() {
        assertEquals(2_000L, permanentDeleteDelayMillis(1))
        assertEquals(2_000L, permanentDeleteDelayMillis(10))
        assertEquals(6_000L, permanentDeleteDelayMillis(11))
        assertEquals(2, permanentDeleteRemainingSeconds(1, 1_000L, 1_000L))
        assertEquals(1, permanentDeleteRemainingSeconds(10, 1_000L, 2_999L))
        assertEquals(0, permanentDeleteRemainingSeconds(10, 1_000L, 3_000L))
        assertEquals(1, permanentDeleteRemainingSeconds(11, 1_000L, 6_999L))
        assertEquals(0, permanentDeleteRemainingSeconds(11, 1_000L, 7_000L))
        assertEquals(6, permanentDeleteRemainingSeconds(11, 7_000L, 7_000L))
        assertThrows(IllegalArgumentException::class.java) { permanentDeleteDelayMillis(0) }
    }

    @Test fun `changed batch always needs explicit review including a single valid survivor`() {
        assertTrue(mutationNeedsReview(MutationAction.TRASH, 1, 1, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.RESTORE, 0, 2, confirmTrash = false))
        assertTrue(mutationNeedsReview(MutationAction.PERMANENT_DELETE, 1, 0, confirmTrash = false))
    }

    @Test fun `trash day grouping uses known deletion time and keeps unknown separate`() {
        val first = Instant.parse("2026-09-27T12:00:00Z").toEpochMilli()
        val earlier = Instant.parse("2026-09-26T23:30:00Z").toEpochMilli()
        val rows = listOf(item(1, first), item(2, earlier), item(3, null), item(4, null))
        val utc = trashGridEntries(rows, ZoneId.of("UTC"))
        assertEquals(listOf(LocalDate.of(2026, 9, 27), LocalDate.of(2026, 9, 26), null),
            utc.filterIsInstance<TrashGridEntry.Header>().map { it.day })
        val otherZone = trashGridEntries(rows, ZoneId.of("Asia/Riyadh"))
        assertEquals(listOf(LocalDate.of(2026, 9, 27), null),
            otherZone.filterIsInstance<TrashGridEntry.Header>().map { it.day })
        assertEquals(listOf(0, 1, 2, 3), utc.filterIsInstance<TrashGridEntry.Media>().map { it.sourceIndex })
        assertEquals(rows, utc.filterIsInstance<TrashGridEntry.Media>().map { it.item })
    }

    @Test fun `retention is truthful for absent deadline and expiration is no deletion proof`() {
        assertEquals(TrashRetention(TrashRetention.Unit.UNKNOWN), trashRetention(null, 100))
        assertEquals(TrashRetention(TrashRetention.Unit.EXPIRED), trashRetention(100, 100))
        assertEquals(TrashRetention(TrashRetention.Unit.EXPIRED), trashRetention(99, 100))
        assertEquals(TrashRetention(TrashRetention.Unit.HOURS, 1), trashRetention(101, 100))
        assertEquals(TrashRetention(TrashRetention.Unit.DAYS, 1), trashRetention(86_500, 100))
        assertEquals(TrashRetention(TrashRetention.Unit.DAYS, 2), trashRetention(86_501, 100))
    }

    @Test fun `recovered pending operation never automatically asks Android again`() = runBlocking {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(mapOf("mutation.operation" to coordinator.id.value)), ConfirmStore(), PinsRecorder())
        try {
            assertTrue(model.state.value is MediaMutationState.Operation)
            model.requestConsent()
            model.requestConsent()
            assertEquals(0, coordinator.claims)
            assertNull(model.consent.value)
        } finally { model.dismiss() }
    }

    @Test fun `verified complete success returns to content without a result dialog`() = runBlocking {
        val coordinator = Coordinator()
        coordinator.operation.value = MutationOperation(coordinator.id, MutationAction.TRASH,
            MutationPhase.COMPLETE, listOf(MutationItemResult(item(1, null).media.key, "1.jpg",
                MutationItemStatus.CHANGED, MutationReason.NONE)))
        val saved = SavedStateHandle(mapOf("mutation.operation" to coordinator.id.value))
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder())
        try {
            assertEquals(MediaMutationState.Idle, model.state.value)
            assertEquals(coordinator.operation.value, model.completion.value)
            assertEquals(coordinator.id.value, saved.get<String>("mutation.operation"))
            assertTrue(coordinator.acknowledged.isEmpty())
            model.completionHandled(coordinator.id)
            model.completionHandled(coordinator.id)
            assertNull(model.completion.value)
            assertNull(saved.get<String>("mutation.operation"))
            assertEquals(listOf(coordinator.id), coordinator.acknowledged)
        } finally { model.dismiss() }
    }

    @Test fun `unchanged partial and unresolved outcomes remain actionable`() = runBlocking {
        for (status in listOf(MutationItemStatus.UNCHANGED, MutationItemStatus.UNRESOLVED)) {
            for (includeSuccess in listOf(false, true)) {
                val coordinator = Coordinator()
                val items = listOf(MutationItemResult(item(1, null).media.key, "1.jpg", status,
                    MutationReason.PROVIDER_UNAVAILABLE)) + if (includeSuccess) listOf(
                    MutationItemResult(item(2, null).media.key, "2.jpg", MutationItemStatus.CHANGED,
                        MutationReason.NONE)) else emptyList()
                coordinator.operation.value = MutationOperation(coordinator.id, MutationAction.TRASH,
                    if (status == MutationItemStatus.UNRESOLVED) MutationPhase.UNRESOLVED
                    else if (includeSuccess) MutationPhase.PARTIAL else MutationPhase.COMPLETE, items)
                val model = MediaMutationViewModel(coordinator, SavedStateHandle(mapOf("mutation.operation" to coordinator.id.value)), ConfirmStore(), PinsRecorder())
                try {
                    assertEquals(MediaMutationState.Operation(coordinator.operation.value!!), model.state.value)
                    assertNull(model.completion.value)
                    assertTrue(coordinator.acknowledged.isEmpty())
                } finally { model.dismiss() }
            }
        }
    }

    @Test fun `saved callback correlation is consumed once even after owner recreation`() = runBlocking {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(mapOf(
            "mutation.operation" to coordinator.id.value,
            "mutation.launch.operation" to coordinator.id.value,
            "mutation.launch.batch" to 3,
            "mutation.launch.token" to "launch-1",
        )), ConfirmStore(), PinsRecorder())
        try {
            model.consentResult(false)
            model.consentResult(true)
            model.requestConsent()
            assertEquals(listOf(Triple(3, "launch-1", false)), coordinator.callbacks)
            assertEquals(0, coordinator.claims)
        } finally { model.dismiss() }
    }

    @Test fun `callback transfers to process owner even when the view model scope has closed`() = runBlocking {
        val coordinator = Coordinator()
        val handle = SavedStateHandle(mapOf(
            "mutation.launch.operation" to coordinator.id.value,
            "mutation.launch.batch" to 4,
            "mutation.launch.token" to "launch-after-close",
        ))
        val model = MediaMutationViewModel(coordinator, handle, ConfirmStore(), PinsRecorder())
        val owner = ViewModelStore()
        owner.put("mutation", model)
        owner.clear()
        model.consentResult(true)
        assertEquals(listOf(Triple(4, "launch-after-close", true)), coordinator.callbacks)
        assertNull(handle.get<String>("mutation.launch.token"))
        model.consentResult(true)
        assertEquals(1, coordinator.callbacks.size)
    }

    @Test fun `storage observation failure retains operation and retry is explicit`() = runBlocking {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(mapOf("mutation.operation" to coordinator.id.value)), ConfirmStore(), PinsRecorder())
        try {
            val previous = model.state.value
            coordinator.observationFailure.value = MutationFailure.STORAGE_UNAVAILABLE
            assertEquals(previous, model.state.value)
            assertEquals(MutationFailure.STORAGE_UNAVAILABLE, model.observationFailure.value)
            assertEquals(0, coordinator.observationRetries)
            model.retryObservation()
            assertEquals(1, coordinator.observationRetries)
            assertEquals(previous, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `preparation failure needs explicit retry and dismiss cancels outstanding review`() = runBlocking {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder())
        try {
            val tile = item(1, null).media
            model.review(MutationAction.PERMANENT_DELETE, listOf(tile, tile))
            assertEquals(listOf(listOf(tile.key)), coordinator.prepares)
            assertTrue(model.state.value is MediaMutationState.Failure)
            assertEquals(0, coordinator.claims)
            coordinator.preparing = CompletableDeferred()
            model.retry()
            assertEquals(2, coordinator.prepares.size)
            model.dismiss()
            coordinator.preparing!!.complete(MutationFailure.UNAVAILABLE.left())
            assertEquals(MediaMutationState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    private class Coordinator : MutationCoordinator {
        val id = requireNotNull(OperationId.create("test-operation").getOrNull())
        val operation = MutableStateFlow<MutationOperation?>(MutationOperation(id, MutationAction.TRASH,
            MutationPhase.WAITING_CONSENT, emptyList()))
        var claims = 0
        var preparing: CompletableDeferred<Either<MutationFailure, MutationReview>>? = null
        val prepares = mutableListOf<List<MediaKey>>()
        val callbacks = mutableListOf<Triple<Int, String, Boolean>>()
        val acknowledged = mutableListOf<OperationId>()
        override val observationFailure = MutableStateFlow<MutationFailure?>(null)
        var observationRetries = 0
        override fun retryObservation() { observationRetries++ }
        override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> {
            prepares += keys
            return preparing?.await() ?: MutationFailure.SOURCE_CHANGED.left()
        }
        override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> = error("No reviewed intent accepted")
        override fun observe(id: OperationId) = operation
        override fun pending() = flowOf(listOfNotNull(operation.value))
        override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> {
            claims++
            return MutationFailure.UNAVAILABLE.left()
        }
        override fun start(scope: CoroutineScope) = Unit
        override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) {
            assertEquals(this.id, id)
            callbacks += Triple(batchId, launchToken, approved)
        }
        override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) =
            deliverConsentResult(id, batchId, launchToken, approved)
        override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun checkAgain(id: OperationId) = Unit
        override suspend fun cancel(id: OperationId) = Unit
        override suspend fun acknowledge(id: OperationId) { acknowledged += id }
        override suspend fun recover() = Unit
    }

    private fun item(id: Long, date: Long?): TrashItem {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
        return TrashItem(MediaTile(key, "$id.jpg", "image/jpeg", 20, 20, 0, 100, 100, 1, 100,
            readContext = MediaReadContext.TRASH, trashPosition = TrashPosition(date, key)), date, null)
    }
}
