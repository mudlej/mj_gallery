package com.mudlej.mjgallery.media

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.memoryCacheMaxSizePercentWhileInBackground
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Precision
import coil3.size.Scale
import coil3.video.VideoFrameDecoder
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import okio.Path.Companion.toOkioPath

fun interface PreviewCacheController {
    fun onTrimMemory(level: Int)
}

@Singleton
internal class CoilPreviewCacheController @Inject constructor(
    private val requests: PreviewWorkCoordinator,
) : PreviewCacheController {
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) requests.cancelPrefetch()
    }
}

internal fun previewDecodeSizeBucket(actualEdgePx: Int): Int {
    require(actualEdgePx > 0)
    val candidate = ((actualEdgePx.toLong() + 7L) / 8L) * 8L
    return if (
        candidate <= Int.MAX_VALUE.toLong() &&
        candidate * 100L <= actualEdgePx.toLong() * 115L
    ) {
        candidate.toInt()
    } else {
        actualEdgePx
    }
}

internal fun previewMemoryCachePercent(isLowRamDevice: Boolean): Double =
    if (isLowRamDevice) 0.10 else 0.30

internal fun PreviewSource.imageRequest(
    context: Context,
    durable: Boolean = false,
    completed: (PreviewLoadOutcome) -> Unit,
): ImageRequest {
    val cacheKey = identity.canonicalKey
    return ImageRequest.Builder(context)
        .apply { extras[DurablePreviewWrite] = durable }
        .data(this)
        .size(identity.decodeSizeBucketPx, identity.decodeSizeBucketPx)
        .scale(Scale.FILL)
        .precision(Precision.EXACT)
        .memoryCacheKey(cacheKey)
        .diskCacheKey(cacheKey)
        .diskCachePolicy(CachePolicy.ENABLED)
        .listener(
            onError = { _, result -> completed(when (val failure = result.throwable) {
                is PreviewAuthorityLost, is SecurityException -> PreviewLoadOutcome.AuthorityLost
                is PreviewUnreadable -> PreviewLoadOutcome.Unreadable
                is java.io.IOException, is android.os.DeadObjectException -> PreviewLoadOutcome.Transient
                is Error -> throw failure
                else -> PreviewLoadOutcome.Error
            }) },
            onSuccess = { _, result ->
                val permit = (result.request.data as? AuthorizedPreview)?.permit
                completed(if (permit == null) PreviewLoadOutcome.AuthorityLost else PreviewLoadOutcome.Success(result.image, permit))
            },
            onCancel = { completed(PreviewLoadOutcome.Cancelled) },
        )
        .build()
}

internal fun MediaKey.contentUri(): Uri = when (kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volumeName, mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volumeName, mediaStoreId)
}

@Module
@InstallIn(SingletonComponent::class)
internal object CoilLoaderModule {
    @Provides
    @Singleton
    fun imageLoader(@ApplicationContext context: Context, previews: PreviewDiskCache): ImageLoader {
        val activityManager = checkNotNull(context.getSystemService(ActivityManager::class.java))
        return createPreviewImageLoader(context, activityManager.isLowRamDevice, previews)
    }
}

internal fun createPreviewImageLoader(
    context: Context,
    isLowRamDevice: Boolean,
    previews: PreviewDiskCache? = null,
): ImageLoader {
    val fetchDecodeContext = Dispatchers.IO.limitedParallelism(PREVIEW_FETCH_DECODE_PARALLELISM)
    return ImageLoader.Builder(context)
        .memoryCacheMaxSizePercentWhileInBackground(0.5)
        .memoryCache {
            val shared = MemoryCache.Builder()
                .maxSizePercent(context, previewMemoryCachePercent(isLowRamDevice))
                .build()
            PrioritizedPreviewMemoryCache(shared, previews?.coverKeys ?: PreviewCoverKeys())
        }
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve("coil-preview-cache").toOkioPath())
                .maxSizeBytes(PREVIEW_DISK_CACHE_MAX_BYTES)
                .build()
        }
        .fetcherCoroutineContext(fetchDecodeContext)
        .decoderCoroutineContext(fetchDecodeContext)
        .components {
            add(VideoFrameDecoder.Factory())
            if (previews != null) {
                add(previews as coil3.intercept.Interceptor)
                add(previews as coil3.fetch.Fetcher.Factory<AuthorizedPreview>)
            }
        }
        .build()
}
