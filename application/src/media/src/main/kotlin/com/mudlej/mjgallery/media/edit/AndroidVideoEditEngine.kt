package com.mudlej.mjgallery.media.edit

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.contentUri
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@Singleton
internal class AndroidVideoEditEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : VideoEditEngine {
    private val core = VideoEditCore(context)

    override fun supports(mimeType: String): Boolean = mimeType.lowercase().startsWith("video/")

    override suspend fun check(item: MediaTile): EditError? {
        if (item.key.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED)
        val uri = item.key.contentUri()
        return core.probe(uri, null).fold({ it }, { if (it.facts.videoDecodable) null else EditError(EditFailure.UNDECODABLE) })
    }

    override suspend fun open(item: MediaTile): Either<EditError, VideoEditSession> {
        if (item.key.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = item.key.contentUri()
        return core.open(uri, original(uri))
    }

    override suspend fun planSave(item: MediaTile, recipe: EditRecipe): Either<EditError, VideoSavePlan> {
        if (item.key.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = item.key.contentUri()
        return core.planSave(uri, original(uri), recipe)
    }

    override suspend fun export(item: MediaTile, recipe: EditRecipe, metadata: EditMetadataPolicy,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        if (item.key.kind != MediaKind.VIDEO) return EditError(EditFailure.UNSUPPORTED).left()
        val uri = item.key.contentUri()
        check(row(uri), item)?.let { return it.left() }
        val progress = MutableStateFlow<Int?>(null)
        return coroutineScope {
            val work = async {
                core.export(uri, original(uri), recipe, { progress.value = it; onProgress(it) }, metadata) { check(row(uri), item) }
            }
            val running = EditExports.begin(context, work, progress.asStateFlow())
            try {
                work.await()
            } finally {
                EditExports.end(running)
            }
        }
    }

    override suspend fun discard(staged: StagedEdit) = withContext(Dispatchers.IO) { core.discard(staged.file) }

    private fun original(uri: Uri): Uri? =
        if (context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            MediaStore.setRequireOriginal(uri)
        } else null

    private class Row(val generation: Long, val size: Long)

    private suspend fun row(uri: Uri): Row? = withContext(Dispatchers.IO) {
        val projection = arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE)
        try {
            context.contentResolver.query(uri, projection, null, null, null)?.use {
                if (it.moveToFirst()) Row(it.getLong(0), it.getLong(1)) else null
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun check(row: Row?, item: MediaTile): EditError? = when {
        row == null -> EditError(EditFailure.UNREADABLE)
        row.generation != item.generationModified || row.size != item.size -> EditError(EditFailure.SOURCE_CHANGED)
        else -> null
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class VideoEditModule {
    @Binds abstract fun bindVideoEditEngine(engine: AndroidVideoEditEngine): VideoEditEngine
}
