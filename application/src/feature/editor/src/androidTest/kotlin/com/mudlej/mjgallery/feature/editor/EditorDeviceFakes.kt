package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.Color
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.StillSource
import com.mudlej.mjgallery.media.edit.ToneColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

internal fun deviceTile() = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!,
    "IMG_7.jpg", "image/jpeg", 400, 300, 0, 10, 10, 3, 2048)

internal class DeviceEngine(private val source: StillSource) : StillEditEngine {
    private fun bitmap(color: Int) = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
    }

    override fun supports(mimeType: String) = true

    override suspend fun open(item: MediaTile, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession> =
        object : StillEditSession {
            override val source = this@DeviceEngine.source
            override val original = bitmap(Color.DKGRAY)
            private val rendered = bitmap(Color.GRAY)
            override suspend fun render(tone: ToneColor) = rendered
            override fun close() = Unit
        }.right()

    override suspend fun export(item: MediaTile, recipe: EditRecipe): Either<EditError, StagedEdit> = awaitCancellation()

    override suspend fun discard(staged: StagedEdit) = Unit
}

internal object DeviceCoordinator : EditCommitCoordinator {
    override fun start(scope: CoroutineScope) = Unit
    override suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender> = EditCommitFailure.WRITE_DENIED.left()
    override suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId> = EditCommitFailure.BUSY.left()
    override fun observe(id: OperationId): Flow<EditCommit?> = flowOf(null)
    override fun interrupted(): Flow<List<EditCommit>> = emptyFlow()
    override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> = EditCommitFailure.WRITE_DENIED.left()
    override suspend fun acknowledge(id: OperationId) = Unit
}

internal fun deviceSource(sameFormat: Boolean = true, warnings: Set<EditWarning> = emptySet()) =
    StillSource(400, 300, "image/jpeg", if (sameFormat) "image/jpeg" else "image/png", if (sameFormat) "jpg" else "png", warnings)
