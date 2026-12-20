package com.mudlej.mjgallery.media.edit.gif

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.AnimatedPictures
import com.mudlej.mjgallery.media.edit.AnimatedPreviewSession
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditSubjectReads
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
import com.mudlej.mjgallery.media.edit.ListedFrames
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import dagger.hilt.android.qualifiers.ApplicationContext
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
    private val subjects = EditSubjectReads(context)
    private val exports: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val staging: File by lazy {
        File(context.noBackupFilesDir, STAGING).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    override fun supports(mimeType: String): Boolean = mimeType.equals(GIF_MIME_TYPE, ignoreCase = true)

    override suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource> = withContext(Dispatchers.IO) {
        read(subject) { _, facts, frames -> describe(facts, frames) }
    }

    override suspend fun open(subject: EditSubject): Either<AnimatedFailure, AnimatedEditSession> = withContext(Dispatchers.IO) {
        if (!supports(subject.mimeType) || subject.kind != MediaKind.IMAGE) return@withContext AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(subject) ?: return@withContext AnimatedFailure.UNREADABLE.left()
        val session = try {
            facts(opened.bytes).map { (facts, frames) ->
                val pictures = GifPictures(opened.bytes, facts, snapshotBudget())
                AnimatedPreviewSession(facts.width, facts.height, { pictures.picture(it).getOrNull() },
                    { GifPictures(opened.bytes, facts).let { strip -> AnimatedPictures { strip.picture(it).getOrNull() } } },
                    frames, describe(facts, frames), opened)
            }
        } catch (_: OutOfMemoryError) {
            AnimatedFailure.NO_MEMORY.left()
        }
        if (session.isLeft()) opened.close()
        session
    }

    override suspend fun warnings(subject: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>> = withContext(exports) {
        subjects.unchanged(subject)?.let { return@withContext it.left() }
        guarded {
            open(uri(subject)).use { opened ->
                val facts = GifTrim.read(opened.bytes).fold({ throw Refusal(it.toEditFailure()) }, { it })
                val plan = GifTrim.plan(opened.bytes, facts, kept).fold({ throw Refusal(it.toEditFailure()) }, { it })
                plan.warnings()
            }
        }
    }

    override suspend fun export(subject: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> =
        withContext(exports) {
            subjects.unchanged(subject)?.let { return@withContext it.left() }
            var target: File? = null
            var done = false
            try {
                guarded {
                    open(uri(subject)).use { opened ->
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
                        subjects.unchanged(subject)?.let { throw Refusal(it) }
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

    private fun <T> read(subject: EditSubject, block: (GifBytes, GifFacts, ListedFrames) -> T): Either<AnimatedFailure, T> {
        if (!supports(subject.mimeType) || subject.kind != MediaKind.IMAGE) return AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(subject) ?: return AnimatedFailure.UNREADABLE.left()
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

    private fun uri(subject: EditSubject): Uri = subjects.uri(subject) ?: throw IOException("Not in the inbox")

    private fun opened(subject: EditSubject): OpenedGif? = try {
        open(uri(subject))
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun snapshotBudget(): Long = minOf(MAX_SNAPSHOT_BYTES, Runtime.getRuntime().maxMemory() / 8)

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

    internal companion object {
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
