package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.Color
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationConsent
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.library.MutationFailure
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationReview
import com.mudlej.mjgallery.library.editReplaceMode
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.StillSource
import com.mudlej.mjgallery.media.edit.ToneColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

internal fun deviceTile() = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!,
    "IMG_7.jpg", "image/jpeg", 400, 300, 0, 10, 10, 3, 2048)

internal class DeviceEngine(private val source: StillSource, private val exportResult: Either<EditError, StagedEdit>? = null) :
    StillEditEngine {
    private fun bitmap(color: Int) = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
    }

    override fun supports(mimeType: String) = true

    override suspend fun open(item: EditSubject, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession> =
        object : StillEditSession {
            override val source = this@DeviceEngine.source
            override val original = bitmap(Color.DKGRAY)
            private val rendered = bitmap(Color.GRAY)
            override suspend fun render(recipe: EditRecipe, finish: Boolean) = rendered
            override fun close() = Unit
        }.right()

    override suspend fun export(item: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy, output: StillOutputChoice,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        exportResult?.let { return it }
        onProgress(42)
        awaitCancellation()
    }

    override suspend fun discard(staged: StagedEdit) = Unit
}

internal class DeviceCoordinator(private val offer: Either<EditCommitFailure, EditCommitMode>? = null) : EditCommitCoordinator {
    override fun start(scope: CoroutineScope) = Unit
    override suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender> = EditCommitFailure.WRITE_DENIED.left()
    override suspend fun replaceMode(source: MediaTile, outputMimeType: String): Either<EditCommitFailure, EditCommitMode> =
        offer ?: editReplaceMode(source.mimeType, outputMimeType).right()
    override suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId> = EditCommitFailure.BUSY.left()
    override fun observe(id: OperationId): Flow<EditCommit?> = flowOf(null)
    override fun interrupted(): Flow<List<EditCommit>> = emptyFlow()
    override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> = EditCommitFailure.WRITE_DENIED.left()
    override suspend fun acknowledge(id: OperationId) = Unit
}

internal object DeviceMutations : MutationCoordinator {
    override val observationFailure = MutableStateFlow<MutationFailure?>(null)
    override fun retryObservation() = Unit
    override fun start(scope: CoroutineScope) = Unit
    override fun deliverConsentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
    override fun deliverLaunchFailure(id: OperationId, batchId: Int, launchToken: String) = Unit
    override suspend fun prepare(action: MutationAction, keys: List<MediaKey>): Either<MutationFailure, MutationReview> =
        MutationFailure.UNAVAILABLE.left()
    override suspend fun accept(review: MutationReview): Either<MutationFailure, OperationId> = MutationFailure.UNAVAILABLE.left()
    override fun observe(id: OperationId): Flow<MutationOperation?> = flowOf(null)
    override fun pending(): Flow<List<MutationOperation>> = flowOf(emptyList())
    override suspend fun claimConsent(id: OperationId): Either<MutationFailure, MutationConsent?> = MutationFailure.UNAVAILABLE.left()
    override suspend fun consentResult(id: OperationId, batchId: Int, launchToken: String, approved: Boolean) = Unit
    override suspend fun launchFailed(id: OperationId, batchId: Int, launchToken: String) = Unit
    override suspend fun checkAgain(id: OperationId) = Unit
    override suspend fun cancel(id: OperationId) = Unit
    override suspend fun acknowledge(id: OperationId) = Unit
    override suspend fun recover() = Unit
}

internal fun deviceSource(sameFormat: Boolean = true, warnings: Set<EditWarning> = emptySet()) =
    StillSource(400, 300, "image/jpeg", if (sameFormat) "image/jpeg" else "image/png", if (sameFormat) "jpg" else "png", warnings)
