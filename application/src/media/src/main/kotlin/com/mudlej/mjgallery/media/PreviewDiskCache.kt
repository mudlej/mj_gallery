package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import coil3.toCoilUri
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext
import okio.buffer

internal data class AuthorizedPreview(val source: PreviewSource, val permit: MediaReadPermit,
    val sourceDecoded: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean())
internal class PreviewAuthorityLost : IOException("Preview authority unavailable or changed")
internal class PreviewUnreadable(cause: Throwable? = null) : IOException("Preview could not be decoded", cause)

internal val DurablePreviewWrite = coil3.Extras.Key(default = false)

@Singleton
internal class PreviewDiskCache @Inject constructor(
    private val authority: MediaReadAuthority,
    private val counters: PreviewPerformanceCounters,
    private val posters: VideoPosterFrames,
) : Interceptor, Fetcher.Factory<AuthorizedPreview> {
    internal val coverKeys = PreviewCoverKeys()
    private val reads = Semaphore(PREVIEW_FETCH_DECODE_PARALLELISM)
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val writing = mutableSetOf<String>()
    private val pending = linkedMapOf<String, PendingWrite>()
    private var writerRunning = false

    private data class PendingWrite(val cache: DiskCache, val source: AuthorizedPreview,
        val bitmap: java.lang.ref.WeakReference<Bitmap>, val sampled: Boolean)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val source = chain.request.data as? PreviewSource ?: return chain.proceed()
        return withContext(Dispatchers.IO) {
            reads.withPermit {
                val authorized = authority.currentPermit(source.readIdentity)?.let { arrow.core.Either.Right(it) }
                    ?: authority.authorize(source.readIdentity)
                val permit = authorized.getOrNull()
                    ?: return@withPermit ErrorResult(null, chain.request, if (authorized.leftOrNull() ==
                        com.mudlej.mjgallery.domain.media.MediaReadFailure.TEMPORARY) IOException("Preview authority temporarily unavailable") else PreviewAuthorityLost())
                coroutineContext.ensureActive()
                val key = diskKey(source, permit.volumeVersion)
                if (source.cover) coverKeys.add(key)
                val authorizedPreview = AuthorizedPreview(source, permit)
                val request = chain.request.newBuilder()
                    .data(authorizedPreview)
                    .memoryCacheKey(key)
                    .diskCacheKey(key)
                    .allowHardware(false)
                    .build()
                val result = chain.withRequest(request).proceed()
                coroutineContext.ensureActive()
                val cached = result is SuccessResult && !authorizedPreview.sourceDecoded.get()
                val rechecked = if (cached && authority.currentPermit(source.readIdentity) == permit) arrow.core.Either.Right(permit)
                    else authority.authorize(source.readIdentity)
                if (rechecked.getOrNull() != permit) {
                    return@withPermit ErrorResult(null, chain.request, if (rechecked.leftOrNull() ==
                        com.mudlej.mjgallery.domain.media.MediaReadFailure.TEMPORARY) IOException("Preview authority temporarily unavailable") else PreviewAuthorityLost())
                }
                if (result is SuccessResult && result.dataSource == DataSource.MEMORY_CACHE) counters.memoryHit()
                if (result is SuccessResult) result.copy(request = request) else result
            }
        }
    }

    override fun create(data: AuthorizedPreview, options: Options, imageLoader: ImageLoader): Fetcher = object : Fetcher {
        override suspend fun fetch(): FetchResult {
            coroutineContext.ensureActive()
            val key = diskKey(data.source, data.permit.volumeVersion)
            val cache = imageLoader.diskCache
            read(cache, key)?.let { result ->
                counters.diskHit()
                return result
            }
            coroutineContext.ensureActive()
            data.sourceDecoded.set(true)
            counters.sourceDecode(data.source.identity.decodeSizeBucketPx)
            val job = coroutineContext.job
            val decoded = if (data.source.key.kind == MediaKind.VIDEO) video(data.source, cache) { !job.isActive } else image(options, imageLoader)
            coroutineContext.ensureActive()
            if (cache != null) {
                val bitmap = decoded.image.toBitmap()
                if (!options.getExtra(DurablePreviewWrite)) scheduleWrite(cache, key, data, bitmap, decoded.isSampled)
                else if (writable(bitmap)) persist(key, PendingWrite(cache, data, java.lang.ref.WeakReference(bitmap), decoded.isSampled))
            }
            return decoded
        }

        private fun video(source: PreviewSource, cache: DiskCache?, cancelled: () -> Boolean): ImageFetchResult {
            val edge = source.identity.decodeSizeBucketPx
            val poster = posters.frame(source.key, source.generationModified, source.sourceSize, source.key.contentUri(), cache,
                edge, edge, fill = true, cancelled = cancelled)
            return ImageFetchResult(poster.bitmap.asImage(), poster.sampled, DataSource.DISK)
        }

        private suspend fun image(options: Options, imageLoader: ImageLoader): ImageFetchResult {
            val uri = data.source.key.contentUri().toCoilUri()
            val fetcher = checkNotNull(imageLoader.components.newFetcher(uri, options, imageLoader)).first
            val fetched = checkNotNull(fetcher.fetch())
            return try {
                when (fetched) {
                    is ImageFetchResult -> fetched
                    is SourceFetchResult -> {
                        var index = 0
                        var result: coil3.decode.DecodeResult? = null
                        while (result == null) {
                            val decoder = imageLoader.components.newDecoder(fetched, options, imageLoader, index) ?: throw PreviewUnreadable()
                            index = decoder.second + 1
                            result = try { decoder.first.decode() } catch (failure: android.graphics.ImageDecoder.DecodeException) {
                                if (failure.error == android.graphics.ImageDecoder.DecodeException.SOURCE_EXCEPTION) throw failure
                                throw PreviewUnreadable(failure)
                            } catch (failure: IllegalStateException) {
                                if (decoder.first !is coil3.decode.BitmapFactoryDecoder ||
                                    failure.message?.startsWith("BitmapFactory returned a null bitmap.") != true) throw failure
                                throw PreviewUnreadable(failure)
                            }
                        }
                        ImageFetchResult(result.image, result.isSampled, fetched.dataSource)
                    }
                }
            } finally {
                (fetched as? SourceFetchResult)?.source?.close()
            }
        }
    }

    private fun read(cache: DiskCache?, key: String): ImageFetchResult? {
        if (cache == null) return null
        try {
            cache.openSnapshot(key)?.use { entry ->
                val sampled = cache.fileSystem.source(entry.metadata).buffer().use {
                    when (it.readByte().toInt()) {
                        0 -> false
                        1 -> true
                        else -> throw IOException("Invalid preview sampling metadata")
                    }
                }
                cache.fileSystem.source(entry.data).use { source ->
                    return ImageFetchResult(PreviewPixels.read(source.buffer().inputStream()).asImage(), sampled, DataSource.DISK)
                }
            }
        } catch (_: IOException) {
            counters.diskFailure()
            try { cache.remove(key) } catch (_: IOException) { }
        }
        return null
    }

    private fun writable(bitmap: Bitmap): Boolean {
        val bytes = PreviewPixels.allocation(bitmap)
        if (bitmap.config != Bitmap.Config.HARDWARE && bytes <= previewPixelBudget()) return true
        counters.diskWriteSkipped()
        return false
    }

    private fun scheduleWrite(cache: DiskCache, key: String, source: AuthorizedPreview, bitmap: Bitmap, sampled: Boolean) {
        if (!writable(bitmap)) return
        synchronized(writing) {
            if (key in writing) return
            if (pending.size == 256) {
                val oldest = pending.keys.first()
                pending.remove(oldest)
                writing.remove(oldest)
                counters.diskWriteSkipped()
            }
            if (writerRunning) counters.diskWriteDeferred()
            writing += key
            pending[key] = PendingWrite(cache, source, java.lang.ref.WeakReference(bitmap), sampled)
            if (writerRunning) return
            writerRunning = true
        }
        writes.launch {
            var drained = false
            try {
                while (true) {
                    val next = synchronized(writing) {
                        pending.entries.firstOrNull()?.let { it.key to it.value }?.also { pending.remove(it.first) }
                            ?: run { writerRunning = false; drained = true; null }
                    } ?: break
                    try { persist(next.first, next.second) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: RuntimeException) { counters.diskFailure() }
                    catch (_: OutOfMemoryError) { counters.diskFailure() }
                    finally { synchronized(writing) { writing.remove(next.first) } }
                }
            } finally {
                if (!drained) synchronized(writing) {
                    writerRunning = false
                    pending.clear()
                    writing.clear()
                }
            }
        }
    }

    private suspend fun persist(key: String, pending: PendingWrite) {
        val bitmap = pending.bitmap.get()
        if (bitmap == null) { counters.diskWriteSkipped(); return }
        val (cache, source, _, sampled) = pending
        try {
            if (!stillAuthorized(source)) {
                counters.diskWriteSkipped(); return
            }
            if (cache.openSnapshot(key)?.use { true } == true) return
            val editor = cache.openEditor(key)
            if (editor == null) { counters.diskWriteSkipped(); return }
            var committed = false
            try {
                cache.fileSystem.sink(editor.metadata).buffer().use { it.writeByte(if (sampled) 1 else 0) }
                cache.fileSystem.sink(editor.data).use { sink ->
                    sink.buffer().outputStream().use { PreviewPixels.write(bitmap, it) }
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!stillAuthorized(source)) {
                    counters.diskWriteSkipped(); return
                }
                val encodedBytes = cache.fileSystem.metadata(editor.data).size ?: 0
                editor.commit()
                committed = true
                counters.diskWrite(encodedBytes)
            } finally { if (!committed) editor.abort() }
        } catch (_: IOException) { counters.diskFailure() }
    }

    private suspend fun stillAuthorized(source: AuthorizedPreview) =
        authority.currentPermit(source.source.readIdentity) == source.permit ||
            authority.authorize(source.source.readIdentity).getOrNull() == source.permit

    internal suspend fun close() { writes.coroutineContext.job.cancelAndJoin() }

    internal fun diskKey(source: PreviewSource, version: String): String =
        source.identity.canonicalKey + previewVersionSuffix(version)
}

internal val PreviewSource.readIdentity get() = MediaReadIdentity(key, generationModified, sourceSize, readContext)

internal fun previewVersionSuffix(version: String) = "$PREVIEW_VERSION_MARKER${Build.VERSION.SDK_INT}|${version.length}:$version"
