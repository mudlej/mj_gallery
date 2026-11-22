package com.mudlej.mjgallery.media.edit.gif

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.contentUri
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
import com.mudlej.mjgallery.media.edit.ListedFrames
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private class OpenedGif(val descriptor: ParcelFileDescriptor) : Closeable {
    private val stream = FileInputStream(descriptor.fileDescriptor)
    val bytes: GifBytes = GifBytes.of(stream.channel)

    override fun close() {
        runCatching { stream.close() }
        runCatching { descriptor.close() }
    }
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
internal class AndroidGifEditEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) : AnimatedEditEngine {
    private val resolver = context.contentResolver
    private val exports: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val staging: File by lazy {
        File(context.noBackupFilesDir, STAGING).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    override fun supports(mimeType: String): Boolean = mimeType.equals(GIF_MIME_TYPE, ignoreCase = true)

    override suspend fun probe(item: MediaTile): Either<AnimatedFailure, AnimatedSource> = withContext(Dispatchers.IO) {
        read(item) { _, facts, frames -> describe(facts, frames) }
    }

    override suspend fun open(item: MediaTile): Either<AnimatedFailure, AnimatedEditSession> = withContext(Dispatchers.IO) {
        if (!supports(item.mimeType) || item.key.kind != MediaKind.IMAGE) return@withContext AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(item) ?: return@withContext AnimatedFailure.UNREADABLE.left()
        val session = try {
            facts(opened.bytes).map { (facts, frames) ->
                GifPreviewSession(opened.bytes, facts, frames, describe(facts, frames), opened, snapshotBudget())
            }
        } catch (_: OutOfMemoryError) {
            AnimatedFailure.NO_MEMORY.left()
        }
        if (session.isLeft()) opened.close()
        session
    }

    override suspend fun warnings(item: MediaTile, kept: IntRange): Either<EditError, Set<EditWarning>> = withContext(exports) {
        check(item)?.let { return@withContext it.left() }
        guarded {
            open(item.key.contentUri()).use { opened ->
                val facts = GifTrim.read(opened.bytes).fold({ throw Refusal(it.toEditFailure()) }, { it })
                val plan = GifTrim.plan(opened.bytes, facts, kept).fold({ throw Refusal(it.toEditFailure()) }, { it })
                plan.warnings()
            }
        }
    }

    override suspend fun export(item: MediaTile, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> =
        withContext(exports) {
            check(item)?.let { return@withContext it.left() }
            var target: File? = null
            var done = false
            try {
                guarded {
                    open(item.key.contentUri()).use { opened ->
                        val facts = GifTrim.read(opened.bytes).fold({ throw Refusal(it.toEditFailure()) }, { it })
                        val plan = GifTrim.plan(opened.bytes, facts, kept).fold({ throw Refusal(it.toEditFailure()) }, { it })
                        currentCoroutineContext().ensureActive()
                        val usable = staging.usableSpace
                        if (plan.outputBytes + SPACE_MARGIN > usable) throw Refusal(EditError(EditFailure.NO_SPACE, plan.outputBytes + SPACE_MARGIN, usable))
                        val file = File(staging, "edit-${UUID.randomUUID()}.gif").also { target = it }
                        write(opened.bytes, facts, plan, file)
                        currentCoroutineContext().ensureActive()
                        verify(opened.bytes, facts, plan, file, metadata)
                        val staged = StagedEdit(file, GIF_MIME_TYPE, EXTENSION, facts.width, facts.height, file.length(), sha256(file), metadata)
                        check(item)?.let { throw Refusal(it) }
                        done = true
                        staged
                    }
                }
            } finally {
                if (!done) target?.delete()
            }
        }

    override suspend fun discard(staged: StagedEdit) = withContext(Dispatchers.IO) {
        if (staged.file.parentFile == staging) staged.file.delete()
        Unit
    }

    private fun write(source: GifBytes, facts: GifFacts, plan: GifTrimPlan, file: File) {
        FileOutputStream(file).use { stream ->
            val buffered = BufferedOutputStream(stream, 1 shl 16)
            GifTrim.write(source, facts, plan, buffered).onLeft {
                throw Refusal(if (staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else EditFailure.ENCODE_FAILED)
            }
            try {
                buffered.flush()
                stream.fd.sync()
            } catch (_: IOException) {
                throw Refusal(if (staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else EditFailure.ENCODE_FAILED)
            }
        }
    }

    private fun verify(source: GifBytes, facts: GifFacts, plan: GifTrimPlan, file: File, metadata: EditMetadataPolicy) {
        FileInputStream(file).use { stream ->
            GifTrim.verify(source, facts, GifBytes.of(stream.channel), plan).onLeft { throw Refusal(EditFailure.VERIFY_FAILED) }
        }
        var animated = false
        var width = 0
        var height = 0
        try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { _, info, _ ->
                animated = info.isAnimated
                width = info.size.width
                height = info.size.height
                throw HeaderRead()
            }
        } catch (_: HeaderRead) {
        } catch (_: IOException) {
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
        if (!animated || width != facts.width || height != facts.height) throw Refusal(EditFailure.VERIFY_FAILED)
        if (metadata == EditMetadataPolicy.REMOVE) {
            try {
                verifyCleanImage(file, ImageContainer.GIF)
            } catch (_: IOException) {
                throw Refusal(EditFailure.VERIFY_FAILED)
            }
        }
    }

    private class HeaderRead : RuntimeException(null, null, false, false)

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun <T> read(item: MediaTile, block: (GifBytes, GifFacts, ListedFrames) -> T): Either<AnimatedFailure, T> {
        if (!supports(item.mimeType) || item.key.kind != MediaKind.IMAGE) return AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(item) ?: return AnimatedFailure.UNREADABLE.left()
        return opened.use { file -> facts(file.bytes).map { (facts, frames) -> block(file.bytes, facts, frames) } }
    }

    private fun facts(bytes: GifBytes): Either<AnimatedFailure, Pair<GifFacts, ListedFrames>> =
        GifTrim.read(bytes).fold({ it.toAnimatedFailure().left() }, { facts ->
            val frames = facts.timeline
            if (frames == null || frames.steps < 2) AnimatedFailure.NOT_ANIMATED.left() else (facts to frames).right()
        })

    private fun describe(facts: GifFacts, frames: ListedFrames) =
        AnimatedSource(facts.width, facts.height, facts.frames.size, frames.durationMs, GIF_MIME_TYPE)

    private fun open(uri: Uri): OpenedGif =
        OpenedGif(resolver.openFileDescriptor(uri, "r") ?: throw IOException("No descriptor for $uri"))

    private fun opened(item: MediaTile): OpenedGif? = try {
        open(item.key.contentUri())
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun snapshotBudget(): Long = minOf(MAX_SNAPSHOT_BYTES, Runtime.getRuntime().maxMemory() / 8)

    private fun check(item: MediaTile): EditError? {
        val projection = arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE)
        val row = try {
            resolver.query(item.key.contentUri(), projection, null, null, null)?.use {
                if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else null
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return when {
            row == null -> EditError(EditFailure.UNREADABLE)
            row.first != item.generationModified || row.second != item.size -> EditError(EditFailure.SOURCE_CHANGED)
            else -> null
        }
    }

    private class Refusal(val error: EditError) : RuntimeException(null, null, false, false) {
        constructor(failure: EditFailure) : this(EditError(failure))
    }

    private inline fun <T> guarded(block: () -> T): Either<EditError, T> = try {
        block().right()
    } catch (refusal: Refusal) {
        refusal.error.left()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        EditError(EditFailure.NO_MEMORY).left()
    } catch (_: IOException) {
        EditError(EditFailure.UNREADABLE).left()
    } catch (_: SecurityException) {
        EditError(EditFailure.UNREADABLE).left()
    }

    private companion object {
        const val STAGING = "animated-edit-staging"
        const val EXTENSION = "gif"
        const val SPACE_MARGIN = 8L shl 20
        const val MAX_SNAPSHOT_BYTES = 48L shl 20
    }
}

internal fun GifTrimPlan.warnings(): Set<EditWarning> = losses.mapTo(LinkedHashSet()) { loss ->
    when (loss) {
        is GifTrimLoss.ColourReduction -> EditWarning.COLOURS_REDUCED
        is GifTrimLoss.DroppedBlocks -> EditWarning.EXTRA_BLOCKS_NOT_KEPT
    }
}

internal fun GifError.toAnimatedFailure(): AnimatedFailure = when (problem) {
    GifProblem.MALFORMED -> AnimatedFailure.MALFORMED
    GifProblem.UNSUPPORTED -> AnimatedFailure.UNSUPPORTED
    GifProblem.TOO_LARGE -> AnimatedFailure.TOO_LARGE
    GifProblem.NOT_ANIMATED -> AnimatedFailure.NOT_ANIMATED
    else -> AnimatedFailure.UNREADABLE
}

internal fun GifError.toEditFailure(): EditFailure = when (problem) {
    GifProblem.OUT_OF_RANGE -> EditFailure.SOURCE_CHANGED
    GifProblem.UNSUPPORTED, GifProblem.TOO_LARGE, GifProblem.NOT_ANIMATED -> EditFailure.UNSUPPORTED
    GifProblem.MISMATCH -> EditFailure.VERIFY_FAILED
    else -> EditFailure.UNREADABLE
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AnimatedEditModule {
    @Binds abstract fun bindAnimatedEditEngine(engine: AndroidGifEditEngine): AnimatedEditEngine
}
