package com.mudlej.mjgallery.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.Image
import coil3.compose.asPainter
import com.mudlej.mjgallery.domain.media.MediaKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

internal const val PREVIEW_TRANSFORM_CENTER_CROP = "center-crop"
internal const val PREVIEW_FETCH_DECODE_PARALLELISM = 4
const val PREVIEW_VIEWPORT_MAX_CANDIDATES = 20
internal const val PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES = 420
internal const val PREVIEW_DISK_CACHE_MAX_BYTES = 250L * 1024L * 1024L

data class PreviewRequestIdentity(
    val key: MediaKey,
    val generationModified: Long,
    val sourceSize: Long,
    val transformClass: String,
    val decodeSizeBucketPx: Int,
) {
    init {
        require(generationModified >= 0L)
        require(sourceSize >= 0L)
        require(transformClass.isNotBlank())
        require(decodeSizeBucketPx > 0)
    }

    val canonicalKey: String = buildString {
        append("mj-preview-v1|")
        append(key.volumeName.length).append(':').append(key.volumeName)
        append('|').append(key.kind.canonicalDiscriminator.toInt())
        append('|').append(key.mediaStoreId)
        append('|').append(generationModified)
        append('|').append(sourceSize)
        append('|').append(transformClass.length).append(':').append(transformClass)
        append('|').append(decodeSizeBucketPx)
    }
}

data class PreviewSource(
    val key: MediaKey,
    val generationModified: Long,
    val sourceSize: Long,
    val actualEdgePx: Int,
) {
    init {
        require(generationModified >= 0L)
        require(sourceSize >= 0L)
        require(actualEdgePx > 0)
    }

    val identity = PreviewRequestIdentity(
        key = key,
        generationModified = generationModified,
        sourceSize = sourceSize,
        transformClass = PREVIEW_TRANSFORM_CENTER_CROP,
        decodeSizeBucketPx = previewDecodeSizeBucket(actualEdgePx),
    )
}

data class PreviewRequest(
    val source: PreviewSource,
    val contentDescription: String,
    val failureDescription: String,
)

fun interface PreviewRenderer {
    @Composable
    operator fun invoke(request: PreviewRequest, modifier: Modifier)
}

enum class PreviewViewportDirection { FORWARD, BACKWARD }

data class PreviewViewportDemand(
    val generationId: Long,
    val queryToken: String,
    val direction: PreviewViewportDirection,
    val visible: List<PreviewSource>,
    val candidates: List<PreviewSource>,
) {
    val sizeBucketPx: Int? = (visible.firstOrNull() ?: candidates.firstOrNull())
        ?.identity
        ?.decodeSizeBucketPx

    init {
        require(generationId > 0L)
        require(queryToken.isNotBlank())
        require(visible.size <= PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES)
        require(candidates.size <= PREVIEW_VIEWPORT_MAX_CANDIDATES)
        val buckets = (visible.asSequence() + candidates.asSequence())
            .map { it.identity.decodeSizeBucketPx }
            .distinct()
            .take(2)
            .toList()
        require(buckets.size <= 1) { "One viewport demand must use one decode-size bucket" }
    }
}

fun interface PreviewPrefetchLifecycle {
    @Composable
    operator fun invoke(
        demand: PreviewViewportDemand?,
        inputEligible: Boolean,
    )
}

data class PreviewPerformanceSnapshot(
    val renderRequests: Long,
    val prefetchRequests: Long,
    val deduplicatedRequests: Long,
    val cancellations: Long,
    val successfulCurrentIdentity: Long,
    val failedCurrentIdentity: Long,
    val requestedSizeBuckets: Map<Int, Long>,
    val memoryHits: Long = 0,
    val thumbnailDiskHits: Long = 0,
    val originalSourceDecodes: Long = 0,
    val thumbnailDiskWrites: Long = 0,
    val thumbnailDiskFailures: Long = 0,
)

@Singleton
class PreviewPerformanceCounters @Inject constructor() {
    @Volatile private var enabled = false
    private val renderRequests = AtomicLong()
    private val prefetchRequests = AtomicLong()
    private val deduplicatedRequests = AtomicLong()
    private val cancellations = AtomicLong()
    private val successfulCurrentIdentity = AtomicLong()
    private val failedCurrentIdentity = AtomicLong()
    private val requestedSizeBuckets = ConcurrentHashMap<Int, AtomicLong>()
    private val memoryHits = AtomicLong()
    private val diskHits = AtomicLong()
    private val sourceDecodes = AtomicLong()
    private val diskWrites = AtomicLong()
    private val diskFailures = AtomicLong()

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
    }

    fun reset() {
        renderRequests.set(0L)
        prefetchRequests.set(0L)
        deduplicatedRequests.set(0L)
        cancellations.set(0L)
        successfulCurrentIdentity.set(0L)
        failedCurrentIdentity.set(0L)
        requestedSizeBuckets.clear()
        memoryHits.set(0)
        diskHits.set(0)
        sourceDecodes.set(0)
        diskWrites.set(0)
        diskFailures.set(0)
    }

    fun snapshot() = PreviewPerformanceSnapshot(
        renderRequests = renderRequests.get(),
        prefetchRequests = prefetchRequests.get(),
        deduplicatedRequests = deduplicatedRequests.get(),
        cancellations = cancellations.get(),
        successfulCurrentIdentity = successfulCurrentIdentity.get(),
        failedCurrentIdentity = failedCurrentIdentity.get(),
        requestedSizeBuckets = requestedSizeBuckets.entries
            .associateTo(sortedMapOf()) { (bucket, count) -> bucket to count.get() },
        memoryHits = memoryHits.get(),
        thumbnailDiskHits = diskHits.get(),
        originalSourceDecodes = sourceDecodes.get(),
        thumbnailDiskWrites = diskWrites.get(),
        thumbnailDiskFailures = diskFailures.get(),
    )

    internal fun renderRequested(bucketPx: Int) = record(renderRequests, bucketPx)
    internal fun prefetchRequested(bucketPx: Int) = record(prefetchRequests, bucketPx)
    internal fun deduplicated(count: Int = 1) {
        if (enabled && count > 0) deduplicatedRequests.addAndGet(count.toLong())
    }

    internal fun cancelled() {
        if (enabled) cancellations.incrementAndGet()
    }

    internal fun currentSucceeded() {
        if (enabled) successfulCurrentIdentity.incrementAndGet()
    }

    internal fun currentFailed() {
        if (enabled) failedCurrentIdentity.incrementAndGet()
    }

    internal fun memoryHit() { if (enabled) memoryHits.incrementAndGet() }
    internal fun diskHit() { if (enabled) diskHits.incrementAndGet() }
    internal fun sourceDecode() { if (enabled) sourceDecodes.incrementAndGet() }
    internal fun diskWrite() { if (enabled) diskWrites.incrementAndGet() }
    internal fun diskFailure() { if (enabled) diskFailures.incrementAndGet() }

    private fun record(counter: AtomicLong, bucketPx: Int) {
        if (!enabled) return
        counter.incrementAndGet()
        requestedSizeBuckets.computeIfAbsent(bucketPx) { AtomicLong() }.incrementAndGet()
    }
}

@Singleton
internal class CoilMediaPreview @Inject constructor(
    private val requests: PreviewWorkCoordinator,
) : PreviewRenderer {
    @Composable
    override fun invoke(request: PreviewRequest, modifier: Modifier) {
        val identity = request.source.identity
        var presentation by remember(identity) {
            mutableStateOf(PreviewPresentationState(identity))
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle

        DisposableEffect(requests, identity, lifecycle) {
            var handle: PreviewWorkHandle? = null
            fun start() {
                if (handle != null) return
                handle = requests.acquireVisible(request.source) { completed ->
                    presentation = presentation.completed(identity, completed)
                }
            }
            fun stop() {
                handle?.dispose()
                handle = null
                presentation = presentation.ownershipStopped()
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> start()
                    Lifecycle.Event.ON_STOP -> stop()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
            onDispose {
                lifecycle.removeObserver(observer)
                stop()
            }
        }

        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            val image = (presentation.outcome as? PreviewLoadOutcome.Success)?.image
            if (image != null) {
                val context = LocalContext.current
                val painter = remember(image, context) { image.asPainter(context) }
                Image(
                    painter = painter,
                    contentDescription = request.contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (presentation.outcome == PreviewLoadOutcome.Error) {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = request.failureDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal sealed interface PreviewLoadOutcome {
    data class Success(val image: Image) : PreviewLoadOutcome
    data object Error : PreviewLoadOutcome
    data object Cancelled : PreviewLoadOutcome
}

internal data class PreviewPresentationState(
    val identity: PreviewRequestIdentity,
    val outcome: PreviewLoadOutcome? = null,
) {
    fun completed(
        completedIdentity: PreviewRequestIdentity,
        completedOutcome: PreviewLoadOutcome,
    ): PreviewPresentationState = if (completedIdentity == identity) {
        copy(outcome = completedOutcome)
    } else {
        this
    }

    fun ownershipStopped(): PreviewPresentationState = when (outcome) {
        is PreviewLoadOutcome.Success -> this
        else -> copy(outcome = null)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PreviewBindingModule {
    @Binds abstract fun bindPreviewRenderer(renderer: CoilMediaPreview): PreviewRenderer
    @Binds
    abstract fun bindPreviewPrefetchLifecycle(
        lifecycle: CoilPreviewPrefetchLifecycle,
    ): PreviewPrefetchLifecycle
    @Binds abstract fun bindPreviewCacheController(controller: CoilPreviewCacheController): PreviewCacheController
    @Binds abstract fun bindPreviewWorkEngine(engine: CoilPreviewWorkEngine): PreviewWorkEngine
}
