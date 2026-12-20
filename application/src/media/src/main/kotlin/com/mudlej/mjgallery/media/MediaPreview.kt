package com.mudlej.mjgallery.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import coil3.Image
import coil3.compose.asPainter
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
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
internal const val PREVIEW_ESSENTIAL_PREFETCH_PARALLELISM = PREVIEW_FETCH_DECODE_PARALLELISM - 1
internal const val PREVIEW_VIDEO_PARALLELISM = 2
const val PREVIEW_VIEWPORT_MAX_CANDIDATES = 1_000
internal const val PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES = 420
internal const val PREVIEW_DISK_CACHE_MAX_BYTES = 250L * 1024L * 1024L

data class PreviewRequestIdentity(
    val key: MediaKey,
    val generationModified: Long,
    val sourceSize: Long,
    val transformClass: String,
    val decodeSizeBucketPx: Int,
    val readContext: com.mudlej.mjgallery.domain.media.MediaReadContext = com.mudlej.mjgallery.domain.media.MediaReadContext.ACTIVE,
) {
    init {
        require(generationModified >= 0L)
        require(sourceSize >= 0L)
        require(transformClass.isNotBlank())
        require(decodeSizeBucketPx > 0)
    }

    val canonicalKey: String = buildString {
        append(PREVIEW_KEY_PREFIX)
        append(key.volumeName.length).append(':').append(key.volumeName)
        append('|').append(key.kind.canonicalDiscriminator.toInt())
        append('|').append(key.mediaStoreId)
        append('|').append(generationModified)
        append('|').append(sourceSize)
        append('|').append(transformClass.length).append(':').append(transformClass)
        append('|').append(decodeSizeBucketPx)
        if (readContext != com.mudlej.mjgallery.domain.media.MediaReadContext.ACTIVE) append('|').append(readContext.name)
    }
}

data class PreviewSource(
    val key: MediaKey,
    val generationModified: Long,
    val sourceSize: Long,
    val actualEdgePx: Int,
    val cover: Boolean = false,
    val readContext: com.mudlej.mjgallery.domain.media.MediaReadContext = com.mudlej.mjgallery.domain.media.MediaReadContext.ACTIVE,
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
        transformClass = if (key.kind == MediaKind.VIDEO) PREVIEW_TRANSFORM_VIDEO_POSTER else PREVIEW_TRANSFORM_CENTER_CROP,
        decodeSizeBucketPx = previewDecodeSizeBucket(actualEdgePx),
        readContext = readContext,
    )
}

data class PreviewRequest(
    val source: PreviewSource,
    val contentDescription: String,
    val failureDescription: String,
    val retryToken: Long = 0,
    val retryAllowance: Int = 2,
    val followUp: Boolean = false,
    val onEvent: ((PreviewEvent) -> Unit)? = null,
    val allowRetry: Boolean = true,
    val showFailure: Boolean = true,
    val onFailureChange: ((Boolean) -> Unit)? = null,
)

enum class PreviewStatus { SUCCESS, UNREADABLE, TEMPORARY, UNAVAILABLE }
data class PreviewEvent(val identity: PreviewRequestIdentity, val status: PreviewStatus, val retriesUsed: Int)

fun interface PreviewRenderer {
    @Composable
    operator fun invoke(request: PreviewRequest, modifier: Modifier)
}

val LocalPreviewDemandActive = androidx.compose.runtime.staticCompositionLocalOf { true }

enum class PreviewViewportDirection { FORWARD, BACKWARD }

data class PreviewViewportDemand(
    val generationId: Long,
    val queryToken: String,
    val direction: PreviewViewportDirection,
    val visible: List<PreviewSource>,
    val candidates: List<PreviewSource>,
    val essential: Boolean = false,
) {
    val sizeBucketPx: Int? = (visible.firstOrNull() ?: candidates.firstOrNull())
        ?.identity
        ?.decodeSizeBucketPx

    init {
        require(generationId > 0L)
        require(queryToken.isNotBlank())
        require(visible.size <= PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES)
        require(candidates.size <= PREVIEW_VIEWPORT_MAX_CANDIDATES)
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
    val cachedRenditionFallbacks: Long = 0,
    val thumbnailDiskWriteDeferrals: Long = 0,
    val thumbnailDiskWriteSkips: Long = 0,
    val thumbnailDiskEncodedBytes: Long = 0,
    val sourceDecodedSizeBuckets: Map<Int, Long> = emptyMap(),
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
    private val sourceDecodedSizeBuckets = ConcurrentHashMap<Int, AtomicLong>()
    private val diskWrites = AtomicLong()
    private val diskFailures = AtomicLong()
    private val renditionFallbacks = AtomicLong()
    private val diskDeferrals = AtomicLong()
    private val diskSkips = AtomicLong()
    private val diskBytes = AtomicLong()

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
        sourceDecodedSizeBuckets.clear()
        diskWrites.set(0)
        diskFailures.set(0)
        renditionFallbacks.set(0)
        diskDeferrals.set(0)
        diskSkips.set(0)
        diskBytes.set(0)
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
        cachedRenditionFallbacks = renditionFallbacks.get(),
        thumbnailDiskWriteDeferrals = diskDeferrals.get(),
        thumbnailDiskWriteSkips = diskSkips.get(),
        thumbnailDiskEncodedBytes = diskBytes.get(),
        sourceDecodedSizeBuckets = sourceDecodedSizeBuckets.entries
            .associateTo(sortedMapOf()) { (bucket, count) -> bucket to count.get() },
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
    internal fun sourceDecode(sizeBucketPx: Int) {
        if (!enabled) return
        sourceDecodes.incrementAndGet()
        sourceDecodedSizeBuckets.computeIfAbsent(sizeBucketPx) { AtomicLong() }.incrementAndGet()
    }
    internal fun diskWrite(bytes: Long = 0) { if (enabled) { diskWrites.incrementAndGet(); diskBytes.addAndGet(bytes) } }
    internal fun diskWriteDeferred() { if (enabled) diskDeferrals.incrementAndGet() }
    internal fun diskWriteSkipped() { if (enabled) diskSkips.incrementAndGet() }
    internal fun diskFailure() { if (enabled) diskFailures.incrementAndGet() }
    internal fun renditionFallback() { if (enabled) renditionFallbacks.incrementAndGet() }

    private fun record(counter: AtomicLong, bucketPx: Int) {
        if (!enabled) return
        counter.incrementAndGet()
        requestedSizeBuckets.computeIfAbsent(bucketPx) { AtomicLong() }.incrementAndGet()
    }
}

@Singleton
internal class CoilMediaPreview @Inject constructor(
    private val requests: PreviewWorkCoordinator,
    private val authority: MediaReadAuthority,
) : PreviewRenderer {
    @Composable
    override fun invoke(request: PreviewRequest, modifier: Modifier) {
        val identity = request.source.identity
        val demandActive = LocalPreviewDemandActive.current
        val latestDemandActive by rememberUpdatedState(demandActive)
        val latestSource by rememberUpdatedState(request.source)
        val initialPermit = authority.currentPermit(request.source.readIdentity)
        var presentation by remember(request.source.readIdentity) {
            val cached = initialPermit?.let { requests.cached(request.source, it) }
            if (cached != null) requests.recordMemoryPresentation(request.source, cached.identity == identity)
            mutableStateOf(PreviewPresentationState(identity, cached?.outcome, cached?.identity))
        }
        presentation = presentation.requested(identity)
        var permit by remember(request.source.readIdentity) { mutableStateOf(initialPermit) }
        var retry by remember(request.source.readIdentity) { mutableLongStateOf(0) }
        var appliedRetry by remember(request.source.readIdentity) { mutableStateOf(0L to 0L) }
        var checked by remember(request.source.readIdentity) { mutableStateOf(initialPermit != null) }
        var hadPermit by remember(request.source.readIdentity) { mutableStateOf(initialPermit != null) }
        var validation by remember(request.source.readIdentity) { mutableLongStateOf(0) }
        val event by rememberUpdatedState(request.onEvent)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(authority, request.source.readIdentity, lifecycle, retry, request.retryToken) {
            if (appliedRetry != (retry to request.retryToken)) {
                appliedRetry = retry to request.retryToken
                requests.retry(request.source)
                hadPermit = false
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                authority.currentPermit(request.source.readIdentity)?.let { recorded ->
                    permit = recorded
                    checked = true
                    hadPermit = true
                }
                try {
                    authority.observe(request.source.readIdentity).collect { current ->
                        permit = current
                        checked = true
                        if (current != null) hadPermit = true else validation++
                        val displayed = presentation.outcome as? PreviewLoadOutcome.Success
                        if (current == null || displayed != null && displayed.permit != current) {
                            presentation = PreviewPresentationState(presentation.identity,
                                if (current == null) PreviewLoadOutcome.AuthorityLost else null)
                        }
                        if (latestDemandActive && current != null && presentation.loadedIdentity != latestSource.identity) {
                            requests.cached(latestSource, current)?.let { cached ->
                                presentation = PreviewPresentationState(latestSource.identity, cached.outcome, cached.identity)
                                requests.recordMemoryPresentation(latestSource, cached.identity == latestSource.identity)
                            }
                        }
                    }
                } finally {
                    permit = null
                    checked = false
                    validation++
                    presentation = presentation.ownershipStopped()
                }
            }
        }
        val canRequest = demandActive && checked && (permit != null || !hadPermit)
        val volumeVersion = authority.volumeVersion(request.source.key.volumeName)
        DisposableEffect(requests, identity, volumeVersion, lifecycle, canRequest, validation, retry, request.retryToken) {
            var active = true
            val authorized = permit
            val receipt = validation
            if (demandActive && authorized != null && presentation.loadedIdentity != identity) {
                requests.cached(request.source, authorized)?.takeIf { it.identity != presentation.loadedIdentity }?.let { cached ->
                    presentation = PreviewPresentationState(identity, cached.outcome, cached.identity)
                    requests.recordMemoryPresentation(request.source, cached.identity == identity)
                }
            }
            val displayed = presentation.outcome as? PreviewLoadOutcome.Success
            val handle = if (canRequest && !(displayed != null && displayed.permit == authorized && presentation.loadedIdentity == identity)) {
                requests.acquireVisible(request.source, request.retryAllowance, request.followUp) { completed ->
                    if (active && validation == receipt && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        val outcome = if (completed is PreviewLoadOutcome.Success && authorized != null && completed.permit != authorized)
                            PreviewLoadOutcome.AuthorityLost else completed
                        if (outcome is PreviewLoadOutcome.Success) { permit = outcome.permit; hadPermit = true }
                        presentation = presentation.completed(identity, outcome)
                        if (outcome != PreviewLoadOutcome.Cancelled) event?.invoke(PreviewEvent(identity, when (outcome) {
                            is PreviewLoadOutcome.Success -> PreviewStatus.SUCCESS
                            PreviewLoadOutcome.Unreadable -> PreviewStatus.UNREADABLE
                            PreviewLoadOutcome.Transient -> PreviewStatus.TEMPORARY
                            else -> PreviewStatus.UNAVAILABLE
                        }, requests.retriesUsed(request.source)))
                    }
                }
            } else {
                if (checked && authorized != null && displayed?.permit == authorized && presentation.loadedIdentity == identity) {
                    event?.invoke(PreviewEvent(identity, PreviewStatus.SUCCESS, 0))
                }
                null
            }
            onDispose {
                active = false
                handle?.dispose()
            }
        }

        val image = (presentation.outcome as? PreviewLoadOutcome.Success)?.takeIf { permit != null && it.permit == permit }?.image
        val failed = request.showFailure && image == null && presentation.outcome != null &&
            presentation.outcome != PreviewLoadOutcome.Cancelled
        val failureChange by rememberUpdatedState(request.onFailureChange)
        if (failed) DisposableEffect(Unit) {
            failureChange?.invoke(true)
            onDispose { failureChange?.invoke(false) }
        }
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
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
            if (failed) {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = request.failureDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (request.allowRetry) Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clickable(onClickLabel = androidx.compose.ui.res.stringResource(R.string.media_retry_preview)) { retry++ }
                        else Modifier,
                )
            }
        }
    }
}

internal sealed interface PreviewLoadOutcome {
    data class Success(val image: Image, val permit: MediaReadPermit) : PreviewLoadOutcome
    data object Error : PreviewLoadOutcome
    data object AuthorityLost : PreviewLoadOutcome
    data object Unreadable : PreviewLoadOutcome
    data object Transient : PreviewLoadOutcome
    data object Cancelled : PreviewLoadOutcome
}

internal data class PreviewPresentationState(
    val identity: PreviewRequestIdentity,
    val outcome: PreviewLoadOutcome? = null,
    val loadedIdentity: PreviewRequestIdentity? = null,
) {
    fun requested(next: PreviewRequestIdentity): PreviewPresentationState = if (next == identity) this else {
        val sameSource = identity.copy(decodeSizeBucketPx = next.decodeSizeBucketPx) == next
        PreviewPresentationState(next, outcome.takeIf { sameSource && it is PreviewLoadOutcome.Success }, loadedIdentity.takeIf { sameSource })
    }

    fun completed(
        completedIdentity: PreviewRequestIdentity,
        completedOutcome: PreviewLoadOutcome,
    ): PreviewPresentationState = if (completedIdentity == identity) {
        if (outcome is PreviewLoadOutcome.Success &&
            (completedOutcome == PreviewLoadOutcome.Cancelled || completedOutcome == PreviewLoadOutcome.Error ||
                completedOutcome == PreviewLoadOutcome.Unreadable || completedOutcome == PreviewLoadOutcome.Transient)
        ) this else copy(outcome = completedOutcome, loadedIdentity = identity.takeIf { completedOutcome is PreviewLoadOutcome.Success })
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
