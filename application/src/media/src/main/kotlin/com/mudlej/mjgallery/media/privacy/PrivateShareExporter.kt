package com.mudlej.mjgallery.media.privacy

import android.content.Context
import android.net.Uri
import android.os.Process
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.contentUri
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

data class PrivateShareSource(val key: MediaKey, val size: Long)

enum class PrivateShareFailure { UNSUPPORTED_FORMAT, STRIP_FAILED, VERIFY_FAILED, NO_SPACE, UNREADABLE }

data class PrivateShareCopy(val source: MediaKey, val uri: String, val mimeType: String)

data class PrivateShareResult(val copies: List<PrivateShareCopy>, val failed: Map<MediaKey, PrivateShareFailure>)

interface PrivateShareExporter {
    suspend fun export(sources: List<PrivateShareSource>, onProgress: (done: Int, total: Int) -> Unit): PrivateShareResult

    fun available(copies: List<PrivateShareCopy>): Boolean

    suspend fun cleanup()

    suspend fun discard(copies: List<PrivateShareCopy>)
}

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
internal class AndroidPrivateShareExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: PrivateShareStore,
) : PrivateShareExporter {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val verifier = PrivacyVerifier(context)

    override suspend fun export(sources: List<PrivateShareSource>, onProgress: (Int, Int) -> Unit): PrivateShareResult =
        withContext(io) {
            val directory = try {
                store.cleanup(System.currentTimeMillis())
                store.open(System.currentTimeMillis())
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } ?: return@withContext PrivateShareResult(
                emptyList(),
                LinkedHashMap<MediaKey, PrivateShareFailure>().apply {
                    sources.forEach { put(it.key, PrivateShareFailure.NO_SPACE) }
                },
            )
            val copies = mutableListOf<PrivateShareCopy>()
            val failed = LinkedHashMap<MediaKey, PrivateShareFailure>()
            var completed = false
            try {
                onProgress(0, sources.size)
                sources.forEachIndexed { index, source ->
                    currentCoroutineContext().ensureActive()
                    background {
                        copy(source, directory).fold({ failed[source.key] = it }, { copies += it })
                    }
                    onProgress(index + 1, sources.size)
                }
                completed = true
                PrivateShareResult(copies, failed)
            } finally {
                if (!completed || copies.isEmpty()) store.discard(directory) else store.close(directory)
            }
        }

    override fun available(copies: List<PrivateShareCopy>): Boolean {
        val now = System.currentTimeMillis()
        return copies.all { store.live(Uri.parse(it.uri), now) }
    }

    override suspend fun cleanup() = withContext(io) { store.cleanup(System.currentTimeMillis()) }

    override suspend fun discard(copies: List<PrivateShareCopy>) = withContext(io) {
        store.discard(copies.mapNotNull { store.file(Uri.parse(it.uri)) })
    }

    private suspend fun copy(source: PrivateShareSource, directory: File): arrow.core.Either<PrivateShareFailure, PrivateShareCopy> {
        if (directory.usableSpace < source.size + 32L * 1024 * 1024) return arrow.core.Either.Left(PrivateShareFailure.NO_SPACE)
        val part = store.partFile(directory)
        val job = currentCoroutineContext().job
        return try {
            val uri = source.key.contentUri()
            val (extension, mimeType) = if (source.key.kind == MediaKind.VIDEO) video(uri, part) { job.ensureActive() } else image(uri, part)
            arrow.core.Either.Right(PrivateShareCopy(source.key, store.uri(store.publish(part, extension)).toString(), mimeType))
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Rejection) {
            arrow.core.Either.Left(failure.reason)
        } catch (_: PrivacyRejected) {
            arrow.core.Either.Left(PrivateShareFailure.VERIFY_FAILED)
        } catch (_: StripRejected) {
            arrow.core.Either.Left(PrivateShareFailure.STRIP_FAILED)
        } catch (_: FileNotFoundException) {
            arrow.core.Either.Left(PrivateShareFailure.UNREADABLE)
        } catch (_: SecurityException) {
            arrow.core.Either.Left(PrivateShareFailure.UNREADABLE)
        } catch (_: IOException) {
            arrow.core.Either.Left(PrivateShareFailure.STRIP_FAILED)
        } catch (_: RuntimeException) {
            arrow.core.Either.Left(PrivateShareFailure.VERIFY_FAILED)
        } catch (_: OutOfMemoryError) {
            arrow.core.Either.Left(PrivateShareFailure.VERIFY_FAILED)
        } finally {
            part.delete()
        }
    }

    private fun image(source: Uri, part: File): Pair<String, String> {
        val descriptor = context.contentResolver.openFileDescriptor(source, "r") ?: throw FileNotFoundException()
        val container = descriptor.use {
            FileInputStream(it.fileDescriptor).channel.use { input ->
                val container = ImageContainer.sniff(input) ?: throw Rejection(PrivateShareFailure.UNSUPPORTED_FORMAT)
                RandomAccessFile(part, "rw").use { output ->
                    output.setLength(0)
                    container.strip.strip(input, output.channel)
                    output.fd.sync()
                }
                container
            }
        }
        verifier.image(source, part, container)
        return container.extension to container.mimeType
    }

    private fun video(source: Uri, part: File, checkActive: () -> Unit): Pair<String, String> {
        val tracks = VideoStrip.plan(context, source)
        val written = VideoStrip.strip(context, source, part, tracks, checkActive)
        verifier.video(source, part, tracks, written, checkActive)
        return tracks.container.extension to tracks.container.mimeType
    }

    private inline fun <T> background(block: () -> T): T {
        val thread = Process.myTid()
        val previous = Process.getThreadPriority(thread)
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        return try { block() } finally { Process.setThreadPriority(previous) }
    }

    private class Rejection(val reason: PrivateShareFailure) : IOException(reason.name)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PrivateShareModule {
    @Binds abstract fun bindPrivateShareExporter(exporter: AndroidPrivateShareExporter): PrivateShareExporter
}
