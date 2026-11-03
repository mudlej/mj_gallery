package com.mudlej.mjgallery.library

import android.content.IntentSender
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class MutationAction { TRASH, RESTORE, PERMANENT_DELETE }
enum class MutationPhase { DRAFT, REVALIDATED, WAITING_CONSENT, EXECUTING, VERIFYING, COMPLETE, PARTIAL, UNRESOLVED }
enum class MutationItemStatus { NOT_ATTEMPTED, CHANGED, UNCHANGED, UNRESOLVED }
enum class MutationReason {
    NONE, CANCELLED, SOURCE_CHANGED, ITEM_MISSING, PERMISSION_LOST, VOLUME_UNAVAILABLE,
    PROVIDER_UNAVAILABLE, PROVIDER_DISAGREED, NOT_ATTEMPTED, LAUNCH_FAILED,
}
enum class MutationFailure { EMPTY, SOURCE_CHANGED, UNAVAILABLE, BUSY, STORAGE_UNAVAILABLE }

class MutationReview internal constructor(
    val action: MutationAction,
    val items: List<MediaTile>,
    val batchCount: Int,
    val rejected: List<MutationRejectedItem>,
    internal val sources: List<MutationSource>,
)

data class MutationRejectedItem(val key: MediaKey, val reason: MutationReason)

data class MutationItemResult(
    val key: MediaKey,
    val displayName: String,
    val status: MutationItemStatus,
    val reason: MutationReason,
)

data class MutationOperation(
    val id: OperationId,
    val action: MutationAction,
    val phase: MutationPhase,
    val items: List<MutationItemResult>,
) {
    val changed: Int get() = items.count { it.status == MutationItemStatus.CHANGED }
    val unchanged: Int get() = items.count {
        it.status == MutationItemStatus.UNCHANGED || it.status == MutationItemStatus.NOT_ATTEMPTED
    }
    val unresolved: Int get() = items.count { it.status == MutationItemStatus.UNRESOLVED }
    val terminal: Boolean get() = phase == MutationPhase.COMPLETE || phase == MutationPhase.PARTIAL || phase == MutationPhase.UNRESOLVED
}

data class MutationConsent(
    val operationId: OperationId,
    val batchId: Int,
    val launchToken: String,
    val intentSender: IntentSender,
)

interface MutationCoordinator {
    val observationFailure: StateFlow<MutationFailure?>
    fun retryObservation()
    fun start(scope: CoroutineScope)
    fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean)
    fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String)
    suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview>
    suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId>
    fun observe(id: OperationId): Flow<MutationOperation?>
    fun pending(): Flow<List<MutationOperation>>
    suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?>
    suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean)
    suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String)
    suspend fun checkAgain(id: OperationId)
    suspend fun cancel(id: OperationId)
    suspend fun acknowledge(id: OperationId)
    suspend fun recover()
}

internal data class MutationSourceFailure(val failure: MutationFailure, val reason: MutationReason)

internal data class MutationSource(
    val key: MediaKey,
    val row: StagedMedia,
    val version: String,
    val accessEpoch: Long,
    val imageGrant: String,
    val videoGrant: String,
)

internal fun mutationBatches(keys: List<MediaKey>): List<List<MediaKey>> =
    keys.groupBy { it.volumeName }.toSortedMap().values.flatMap { it.chunked(2_000) }

internal fun mutationPhase(items: List<MutationItemResult>): MutationPhase = when {
    items.any { it.status == MutationItemStatus.UNRESOLVED } -> MutationPhase.UNRESOLVED
    items.all { it.status == MutationItemStatus.CHANGED } -> MutationPhase.COMPLETE
    items.any { it.status == MutationItemStatus.CHANGED } -> MutationPhase.PARTIAL
    else -> MutationPhase.COMPLETE
}
