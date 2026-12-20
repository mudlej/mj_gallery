package com.mudlej.mjgallery.feature.editor

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

internal class FakeMutations : MutationCoordinator {
    val trashId = operation("trash-1")
    var current: MediaTile? = tile()
    var prepareFailure: MutationFailure? = null
    var acceptFailure: MutationFailure? = null
    var claim: Either<MutationFailure, Boolean> = true.right()
    var trashes = true
    var deliveredStatus: MutationItemStatus? = null
    var deliveredReason: MutationReason? = null
    val prepared = mutableListOf<List<MediaKey>>()
    val delivered = mutableListOf<Boolean>()
    val launchFailures = mutableListOf<OperationId>()
    val cancelled = mutableListOf<OperationId>()
    val acknowledged = mutableListOf<OperationId>()
    var recovered = 0
    val operation = MutableStateFlow<MutationOperation?>(null)
    override val observationFailure = MutableStateFlow<MutationFailure?>(null)

    override fun retryObservation() = Unit
    override fun start(scope: CoroutineScope) = Unit

    override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> {
        prepared += keys
        prepareFailure?.let { return it.left() }
        val constructor = MutationReview::class.java.declaredConstructors.single { it.parameterCount == 5 }
        constructor.isAccessible = true
        val items = listOfNotNull(current)
        return (constructor.newInstance(action, items, 1, emptyList<Any>(), emptyList<Any>()) as MutationReview).right()
    }

    override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> {
        acceptFailure?.let { return it.left() }
        operation.value = state(MutationPhase.WAITING_CONSENT, MutationItemStatus.NOT_ATTEMPTED, review.items.single().key)
        return trashId.right()
    }

    override fun observe(id: OperationId): Flow<MutationOperation?> = operation
    override fun pending(): Flow<List<MutationOperation>> = flowOf(emptyList())

    override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> =
        claim.map { launch -> if (launch) MutationConsent(id, 0, "token", SENDER) else null }

    override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) {
        delivered += approved
        val status = deliveredStatus ?: if (approved && trashes) MutationItemStatus.CHANGED else MutationItemStatus.UNCHANGED
        finish(status, deliveredReason ?: if (status == MutationItemStatus.CHANGED) MutationReason.NONE else MutationReason.CANCELLED)
    }

    override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) {
        launchFailures += id
        finish(MutationItemStatus.UNCHANGED)
    }

    override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
    override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = Unit
    override suspend fun checkAgain(id: OperationId) = Unit

    override suspend fun cancel(id: OperationId) {
        cancelled += id
        if (operation.value?.terminal == false) finish(MutationItemStatus.NOT_ATTEMPTED)
    }

    override suspend fun acknowledge(id: OperationId) { acknowledged += id }
    override suspend fun recover() { recovered++ }

    fun finish(status: MutationItemStatus, reason: MutationReason = if (status == MutationItemStatus.CHANGED) MutationReason.NONE else MutationReason.CANCELLED) {
        val key = operation.value?.items?.single()?.key ?: return
        operation.value = state(if (status == MutationItemStatus.UNRESOLVED) MutationPhase.UNRESOLVED else MutationPhase.COMPLETE, status, key, reason)
    }

    private fun state(phase: MutationPhase, status: MutationItemStatus, key: MediaKey, reason: MutationReason = MutationReason.CANCELLED) =
        MutationOperation(trashId, MutationAction.TRASH, phase, listOf(MutationItemResult(key, "IMG.jpg", status, reason)))
}
