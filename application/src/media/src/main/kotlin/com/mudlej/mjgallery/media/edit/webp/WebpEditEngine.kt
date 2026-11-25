package com.mudlej.mjgallery.media.edit.webp

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.ParcelFileDescriptor
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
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
import com.mudlej.mjgallery.media.edit.ListedFrames
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StillFormat
import com.mudlej.mjgallery.media.edit.WEBP_MIME_TYPE
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import com.mudlej.mjgallery.media.webp.WebpAnimation
import com.mudlej.mjgallery.media.webp.WebpCompositor
import com.mudlej.mjgallery.media.webp.WebpError
import com.mudlej.mjgallery.media.webp.WebpLimits
import com.mudlej.mjgallery.media.webp.WebpNative
import com.mudlej.mjgallery.media.webp.WebpProblem
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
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

private class WebpStill : RuntimeException(null, null, false, false)

private class OpenedWebp(private val descriptor: ParcelFileDescriptor, private val stream: FileInputStream, val source: WebpSource) : Closeable {
    override fun close() {
        runCatching { (source.frames as WebpAnimation).close() }
        runCatching { stream.close() }
        runCatching { descriptor.close() }
    }

    companion object {
        fun of(descriptor: ParcelFileDescriptor, limits: WebpLimits = WebpLimits()): Either<WebpError, OpenedWebp> {
            val stream = FileInputStream(descriptor.fileDescriptor)
            var opened: OpenedWebp? = null
            try {
                val channel = stream.channel
                val animation = WebpAnimation.open(descriptor, limits).fold({ return it.left() }, { it })
                val layout = try {
                    if (!animation.facts.animated || animation.facts.frames.size < 2) throw WebpStill()
                    WebpLayout.read(channel).takeIf { it.agrees(channel, animation.facts) } ?: throw WebpMalformed("Container and demuxer disagree")
                } catch (_: WebpStill) {
                    animation.close()
                    return WebpError(WebpProblem.NOT_ANIMATED, "Still").left()
                } catch (failure: IOException) {
                    animation.close()
                    return WebpError(WebpProblem.MALFORMED, failure.message.orEmpty()).left()
                }
                return OpenedWebp(descriptor, stream, WebpSource(channel, layout, animation)).also { opened = it }.right()
            } finally {
                if (opened == null) {
                    runCatching { stream.close() }
                    runCatching { descriptor.close() }
                }
            }
        }
    }
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
internal class AndroidWebpEditEngine @Inject constructor(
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

    override fun supports(mimeType: String): Boolean = mimeType.equals(WEBP_MIME_TYPE, ignoreCase = true)

    override suspend fun opens(subject: EditSubject): Boolean = subject.kind == MediaKind.IMAGE && supports(subject.mimeType) &&
        withContext(Dispatchers.IO) {
            try {
                subjects.uri(subject)?.let { StillFormat.probe(resolver, it)?.animated } == true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }

    override suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource> = withContext(Dispatchers.IO) {
        read(subject) { _, source, frames -> describe(source, frames) }
    }

    override suspend fun open(subject: EditSubject): Either<AnimatedFailure, AnimatedEditSession> = withContext(Dispatchers.IO) {
        if (!supports(subject.mimeType) || subject.kind != MediaKind.IMAGE) return@withContext AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(subject).fold({ return@withContext it.toAnimatedFailure().left() }, { it })
        val session = try {
            timeline(opened.source).map { frames ->
                val facts = opened.source.facts
                val live = WebpCompositor(opened.source.frames, snapshotBudget())
                AnimatedPreviewSession(facts.width, facts.height, { live.picture(it) },
                    { WebpCompositor(opened.source.frames).let { strip -> AnimatedPictures { strip.picture(it) } } },
                    frames, describe(opened.source, frames), opened)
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
            use(subject) { source ->
                if (kept.isEmpty() || kept.first < 0 || kept.last >= source.facts.frames.size) throw Refusal(EditFailure.SOURCE_CHANGED)
                emptySet()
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
                    use(subject) { source ->
                        val facts = source.facts
                        if (kept.isEmpty() || kept.first < 0 || kept.last >= facts.frames.size) throw Refusal(EditFailure.SOURCE_CHANGED)
                        val required = source.channel.size() + SPACE_MARGIN
                        val usable = staging.usableSpace
                        if (required > usable) throw Refusal(EditError(EditFailure.NO_SPACE, required, usable))
                        val file = File(staging, "edit-${UUID.randomUUID()}.$EXTENSION").also { target = it }
                        write(source, kept, metadata, file)
                        currentCoroutineContext().ensureActive()
                        verify(source, kept, metadata, file)
                        val staged = StagedEdit(file, WEBP_MIME_TYPE, EXTENSION, facts.width, facts.height, file.length(), sha256(file), metadata)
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

    private fun write(source: WebpSource, kept: IntRange, metadata: EditMetadataPolicy, file: File) {
        RandomAccessFile(file, "rw").use { output ->
            val failed = try {
                WebpTrim.write(source, kept, metadata, output.channel, WebpNative::encodeLossless).leftOrNull()
            } catch (_: IOException) {
                throw Refusal(if (staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else EditFailure.ENCODE_FAILED)
            }
            when (failed?.problem) {
                null -> Unit
                WebpProblem.NO_MEMORY -> throw Refusal(EditFailure.NO_MEMORY)
                WebpProblem.MALFORMED -> throw Refusal(EditFailure.UNREADABLE)
                else -> throw Refusal(EditFailure.ENCODE_FAILED)
            }
            try {
                output.fd.sync()
            } catch (_: IOException) {
                throw Refusal(if (staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else EditFailure.ENCODE_FAILED)
            }
        }
    }

    private fun verify(source: WebpSource, kept: IntRange, metadata: EditMetadataPolicy, file: File) {
        val written = OpenedWebp.of(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), OUTPUT_LIMITS)
            .fold({ throw Refusal(EditFailure.VERIFY_FAILED) }, { it })
        written.use { WebpTrim.verify(source, kept, metadata, it.source).onLeft { throw Refusal(EditFailure.VERIFY_FAILED) } }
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
        if (!animated || width != source.facts.width || height != source.facts.height) throw Refusal(EditFailure.VERIFY_FAILED)
        if (metadata == EditMetadataPolicy.REMOVE) {
            try {
                verifyCleanImage(file, ImageContainer.WEBP)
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

    private fun <T> read(subject: EditSubject, block: (OpenedWebp, WebpSource, ListedFrames) -> T): Either<AnimatedFailure, T> {
        if (!supports(subject.mimeType) || subject.kind != MediaKind.IMAGE) return AnimatedFailure.UNSUPPORTED.left()
        val opened = opened(subject).fold({ return it.toAnimatedFailure().left() }, { it })
        return opened.use { file -> timeline(file.source).map { block(file, file.source, it) } }
    }

    private inline fun <T> use(subject: EditSubject, block: (WebpSource) -> T): T {
        val opened = opened(subject).fold({ throw Refusal(it.toEditFailure()) }, { it })
        return opened.use { block(it.source) }
    }

    private fun timeline(source: WebpSource): Either<AnimatedFailure, ListedFrames> {
        val frames = source.facts.timeline
        return if (frames == null || frames.steps < 2) AnimatedFailure.NOT_ANIMATED.left() else frames.right()
    }

    private fun describe(source: WebpSource, frames: ListedFrames) =
        AnimatedSource(source.facts.width, source.facts.height, source.facts.frames.size, frames.durationMs, WEBP_MIME_TYPE)

    private fun opened(subject: EditSubject): Either<WebpError, OpenedWebp> = try {
        val uri: Uri = subjects.uri(subject) ?: throw IOException("Not in the inbox")
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw IOException("No descriptor for $uri")
        OpenedWebp.of(descriptor)
    } catch (_: IOException) {
        WebpError(WebpProblem.UNREADABLE, "open").left()
    } catch (_: SecurityException) {
        WebpError(WebpProblem.UNREADABLE, "open").left()
    } catch (_: IllegalArgumentException) {
        WebpError(WebpProblem.UNREADABLE, "open").left()
    } catch (_: OutOfMemoryError) {
        WebpError(WebpProblem.NO_MEMORY, "open").left()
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

    private companion object {
        const val STAGING = "webp-edit-staging"
        const val EXTENSION = "webp"
        const val SPACE_MARGIN = 8L shl 20
        const val MAX_SNAPSHOT_BYTES = 48L shl 20
        val OUTPUT_LIMITS = WebpLimits(maxBytes = 64L shl 20)
    }
}

internal fun WebpError.toAnimatedFailure(): AnimatedFailure = when (problem) {
    WebpProblem.MALFORMED -> AnimatedFailure.MALFORMED
    WebpProblem.UNSUPPORTED -> AnimatedFailure.UNSUPPORTED
    WebpProblem.TOO_LARGE -> AnimatedFailure.TOO_LARGE
    WebpProblem.NOT_ANIMATED -> AnimatedFailure.NOT_ANIMATED
    WebpProblem.NO_MEMORY -> AnimatedFailure.NO_MEMORY
    else -> AnimatedFailure.UNREADABLE
}

internal fun WebpError.toEditFailure(): EditFailure = when (problem) {
    WebpProblem.UNSUPPORTED, WebpProblem.TOO_LARGE, WebpProblem.NOT_ANIMATED -> EditFailure.UNSUPPORTED
    WebpProblem.NO_MEMORY -> EditFailure.NO_MEMORY
    WebpProblem.MISMATCH -> EditFailure.VERIFY_FAILED
    else -> EditFailure.UNREADABLE
}
