package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationConsent
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.library.MutationFailure
import com.mudlej.mjgallery.library.MutationItemResult
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationPhase
import com.mudlej.mjgallery.library.MutationReason
import com.mudlej.mjgallery.library.MutationReview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrashUnpinTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    private val a = tile(1)
    private val b = tile(2)
    private val both = setOf(a.key, b.key)

    @Test fun `remove pin unpins the trashed items only after the trash completes`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            model.confirm()
            coordinator.finish(MutationPhase.WAITING_CONSENT, a to MutationItemStatus.NOT_ATTEMPTED, b to MutationItemStatus.NOT_ATTEMPTED)
            assertNull(model.unpinRequest.value)
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED, b to MutationItemStatus.CHANGED)
            assertEquals(MutationChangedItems(coordinator.id, listOf(a.key, b.key)), model.unpinRequest.value)
            model.unpinHandled(requireNotNull(model.unpinRequest.value))
            assertNull(model.unpinRequest.value)
            assertEquals(emptyList<String>(), unpinIds(saved))
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED, b to MutationItemStatus.CHANGED)
            assertNull(model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `only the items Android actually trashed lose their pins`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            model.confirm()
            coordinator.finish(MutationPhase.PARTIAL, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNCHANGED)
            assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `refused consent keeps every pin`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a))
            model.confirm()
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.UNCHANGED)
            assertNull(model.unpinRequest.value)
            assertEquals(emptyList<String>(), unpinIds(saved))
        } finally { model.dismiss() }
    }

    @Test fun `cancelling the trash review keeps every pin`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a))
            assertTrue(model.state.value is MediaMutationState.Review)
            model.dismiss()
            assertEquals(0, coordinator.accepts)
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            assertNull(model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `trashing unpinned items never asks to unpin`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder())
        try {
            model.review(MutationAction.TRASH, listOf(a))
            model.confirm()
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            assertNull(model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `a trash refused because another change is busy keeps the pins`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(setOf(b.key)))
        try {
            model.review(MutationAction.TRASH, listOf(a))
            model.confirm()
            model.review(MutationAction.TRASH, listOf(b))
            assertEquals(1, coordinator.prepares)
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            assertNull(model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `an operation restored after process death still unpins what it trashed`() {
        val coordinator = Coordinator()
        coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(mapOf(
            "mutation.operation" to coordinator.id.value,
            "mutation.unpin.operations" to arrayListOf(coordinator.id.value),
        )), ConfirmStore(), PinsRecorder(both))
        try {
            assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `trashing a pinned item always asks, even with confirmations off, and unpins once it is done`() {
        val pins = PinsRecorder(both)
        val guard = PinGuardViewModel(pins)
        val coordinator = Coordinator()
        val mutations = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(confirmTrash = false), pins)
        try {
            mutations.review(MutationAction.TRASH, listOf(a))
            assertEquals(1, (mutations.state.value as MediaMutationState.Review).pinned)
            assertTrue(pins.removed.isEmpty())
            mutations.confirm()
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            val changed = requireNotNull(mutations.unpinRequest.value)
            guard.removePins(PinRemoval.Items(changed.keys)) { mutations.unpinHandled(changed) }
            assertEquals(listOf(a.key), pins.removed)
            assertNull(mutations.unpinRequest.value)
        } finally { mutations.dismiss() }
    }

    @Test fun `trashing a pinned item never offers to stop asking`() {
        val mutations = MediaMutationViewModel(Coordinator(), SavedStateHandle(), ConfirmStore(confirmTrash = true), PinsRecorder(both))
        try {
            mutations.review(MutationAction.TRASH, listOf(a))
            assertFalse((mutations.state.value as MediaMutationState.Review).offersOptOut)
        } finally { mutations.dismiss() }
    }

    @Test fun `a retry only counts the pins of the items it retries`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(setOf(a.key)))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            assertEquals(1, (model.state.value as MediaMutationState.Review).pinned)
            model.confirm()
            coordinator.finish(MutationPhase.PARTIAL, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNCHANGED)
            model.retry()
            assertEquals(0, (model.state.value as MediaMutationState.Review).pinned)
        } finally { model.dismiss() }
    }

    @Test fun `a retry opened from history says the item is pinned`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(both))
        try {
            coordinator.finish(MutationPhase.PARTIAL, a to MutationItemStatus.UNCHANGED)
            model.showOperation(requireNotNull(coordinator.observe(coordinator.id).value))
            model.retry()
            val review = model.state.value as MediaMutationState.Review
            assertEquals(1, review.pinned)
            assertFalse(review.offersOptOut)
        } finally { model.dismiss() }
    }

    @Test fun `a failed pin lookup asks before trashing and still clears any pins`() {
        for (confirmTrash in listOf(true, false)) {
            val coordinator = Coordinator()
            val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(confirmTrash), PinsRecorder(both, failReads = true))
            try {
                model.review(MutationAction.TRASH, listOf(a))
                val review = model.state.value as MediaMutationState.Review
                assertEquals(0, review.pinned)
                assertFalse(review.offersOptOut)
                assertEquals(0, coordinator.accepts)
                model.confirm()
                coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
                assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
            } finally { model.dismiss() }
        }
    }

    @Test fun `a failed pin write still reports the request handled once the write ends`() {
        val pins = PinsRecorder(fail = true)
        val guard = PinGuardViewModel(pins)
        var finished = false
        guard.removePins(PinRemoval.Items(listOf(a.key))) { finished = true }
        assertTrue(finished)
        assertTrue(pins.removed.isEmpty())
    }

    @Test fun `items still unresolved keep the choice so check again can unpin them`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            model.confirm()
            coordinator.finish(MutationPhase.UNRESOLVED, a to MutationItemStatus.UNRESOLVED, b to MutationItemStatus.UNRESOLVED)
            assertNull(model.unpinRequest.value)
            assertEquals(listOf(coordinator.id.value), unpinIds(saved))
            coordinator.finish(MutationPhase.UNRESOLVED, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNRESOLVED)
            assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
            model.unpinHandled(requireNotNull(model.unpinRequest.value))
            assertEquals(listOf(coordinator.id.value), unpinIds(saved))
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED, b to MutationItemStatus.CHANGED)
            assertEquals(MutationChangedItems(coordinator.id, listOf(b.key)), model.unpinRequest.value)
            model.unpinHandled(requireNotNull(model.unpinRequest.value))
            assertNull(model.unpinRequest.value)
            assertEquals(emptyList<String>(), unpinIds(saved))
        } finally { model.dismiss() }
    }

    @Test fun `changes that end while a request is pending are offered after it is handled`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            model.confirm()
            coordinator.finish(MutationPhase.UNRESOLVED, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNRESOLVED)
            val first = requireNotNull(model.unpinRequest.value)
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED, b to MutationItemStatus.CHANGED)
            assertEquals(first, model.unpinRequest.value)
            model.unpinHandled(first)
            assertEquals(MutationChangedItems(coordinator.id, listOf(b.key)), model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `closing the progress dialog during the trash still unpins what Android changed`() {
        val coordinator = Coordinator()
        val model = MediaMutationViewModel(coordinator, SavedStateHandle(), ConfirmStore(), PinsRecorder(both))
        model.review(MutationAction.TRASH, listOf(a, b))
        model.confirm()
        coordinator.finish(MutationPhase.VERIFYING, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNRESOLVED)
        assertTrue(model.state.value is MediaMutationState.Operation)
        model.dismiss()
        assertEquals(1, coordinator.cancels)
        assertNull(model.unpinRequest.value)
        coordinator.finish(MutationPhase.PARTIAL, a to MutationItemStatus.CHANGED, b to MutationItemStatus.UNCHANGED)
        assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
    }

    @Test fun `a second trash keeps the first one's remove pin choice`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a))
            model.confirm()
            coordinator.finish(MutationPhase.UNRESOLVED, a to MutationItemStatus.UNRESOLVED)
            val first = coordinator.id
            model.dismiss()
            coordinator.next()
            model.review(MutationAction.TRASH, listOf(b))
            model.confirm()
            coordinator.finish(MutationPhase.UNRESOLVED, b to MutationItemStatus.UNRESOLVED)
            assertEquals(listOf(first.value, coordinator.id.value), unpinIds(saved))
            coordinator.finish(MutationPhase.COMPLETE, b to MutationItemStatus.CHANGED)
            model.unpinHandled(requireNotNull(model.unpinRequest.value))
            coordinator.finish(first, MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            model.showOperation(requireNotNull(coordinator.observe(first).value))
            assertEquals(MutationChangedItems(first, listOf(a.key)), model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    @Test fun `a retry opened from history keeps the remove pin choice`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaMutationViewModel(coordinator, saved, ConfirmStore(), PinsRecorder(both))
        try {
            model.review(MutationAction.TRASH, listOf(a, b))
            model.confirm()
            coordinator.finish(MutationPhase.UNRESOLVED, a to MutationItemStatus.UNCHANGED, b to MutationItemStatus.UNRESOLVED)
            val first = coordinator.id
            model.dismiss()
            model.showOperation(requireNotNull(coordinator.observe(first).value))
            coordinator.next()
            model.retry()
            model.confirm()
            assertTrue(coordinator.id.value in unpinIds(saved))
            coordinator.finish(MutationPhase.COMPLETE, a to MutationItemStatus.CHANGED)
            assertEquals(MutationChangedItems(coordinator.id, listOf(a.key)), model.unpinRequest.value)
        } finally { model.dismiss() }
    }

    private fun unpinIds(saved: SavedStateHandle): List<String> = saved.get<ArrayList<String>>("mutation.unpin.operations").orEmpty()

    private fun tile(id: Long): MediaTile {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
        return MediaTile(key, "$id.jpg", "image/jpeg", 20, 20, 0, 100, 100, 1, 100)
    }

    private class Coordinator : MutationCoordinator {
        var id = requireNotNull(OperationId.create("unpin-operation").getOrNull())
        private val operations = HashMap<OperationId, MutableStateFlow<MutationOperation?>>()
        var accepts = 0
        var prepares = 0
        var cancels = 0

        fun next() { id = requireNotNull(OperationId.create("unpin-operation-${operations.size}").getOrNull()) }

        fun finish(phase: MutationPhase, vararg items: Pair<MediaTile, MutationItemStatus>) = finish(id, phase, *items)

        fun finish(id: OperationId, phase: MutationPhase, vararg items: Pair<MediaTile, MutationItemStatus>) {
            observe(id).value = MutationOperation(id, MutationAction.TRASH, phase, items.map { (tile, status) ->
                MutationItemResult(tile.key, tile.displayName, status,
                    if (status == MutationItemStatus.CHANGED) MutationReason.NONE else MutationReason.CANCELLED)
            })
        }

        override val observationFailure = MutableStateFlow<MutationFailure?>(null)
        override fun retryObservation() = Unit
        override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> {
            prepares++
            val constructor = MutationReview::class.java.declaredConstructors.single { it.parameterCount == 5 }
            constructor.isAccessible = true
            val items = keys.map { MediaTile(it, "$it.jpg", "image/jpeg", 20, 20, 0, 100, 100, 1, 100) }
            return (constructor.newInstance(action, items, 1, emptyList<Any>(), emptyList<Any>()) as MutationReview).right()
        }
        override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> {
            accepts++
            return id.right()
        }
        override fun observe(id: OperationId) = operations.getOrPut(id) { MutableStateFlow(null) }
        override fun pending() = flowOf(emptyList<MutationOperation>())
        override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> = MutationFailure.UNAVAILABLE.left()
        override fun start(scope: CoroutineScope) = Unit
        override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
        override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
        override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = Unit
        override suspend fun checkAgain(id: OperationId) = Unit
        override suspend fun cancel(id: OperationId) { cancels++ }
        override suspend fun acknowledge(id: OperationId) = Unit
        override suspend fun recover() = Unit
    }
}

internal class PinsRecorder(
    private val pinned: Set<MediaKey> = emptySet(),
    private val fail: Boolean = false,
    private val failReads: Boolean = false,
) : com.mudlej.mjgallery.library.Pins by NotUsedPins {
    val removed = mutableListOf<MediaKey>()
    override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> {
        if (failReads) throw android.database.sqlite.SQLiteException("busy")
        return keys.filterTo(HashSet()) { it in pinned }
    }
    override suspend fun removeAllPins(keys: Collection<MediaKey>): Int {
        if (fail) throw android.database.sqlite.SQLiteException("full")
        removed += keys
        return keys.size
    }
}

private object NotUsedPins : com.mudlej.mjgallery.library.Pins by
    java.lang.reflect.Proxy.newProxyInstance(
        com.mudlej.mjgallery.library.Pins::class.java.classLoader,
        arrayOf(com.mudlej.mjgallery.library.Pins::class.java),
        java.lang.reflect.InvocationHandler { _, method, _ -> error("unexpected ${method.name}") },
    ) as com.mudlej.mjgallery.library.Pins
