package com.mudlej.mjgallery.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import coil3.Extras
import coil3.ImageLoader
import coil3.asImage
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID
import androidx.annotation.MainThread
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

enum class ViewerMediaFailure { UNAVAILABLE, UNSUPPORTED }

internal const val DOUBLE_TAP_ZOOM = 2f
internal const val MAXIMUM_ZOOM = 8f

internal fun doubleTapTarget(scale: Float): Float = scale.coerceIn(DOUBLE_TAP_ZOOM, MAXIMUM_ZOOM)

private object NoViewerZoomHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

private object NoStoryZoomDoubleTap : DoubleClickToZoomListener {
    override suspend fun onDoubleClick(state: ZoomableState, centroid: Offset) = Unit
}

interface ViewerFrame {
    val source: MediaTile
    fun fits(width: Int, height: Int): Boolean
    fun matches(source: MediaTile): Boolean = this.source.key == source.key &&
        this.source.generationModified == source.generationModified && this.source.size == source.size &&
        this.source.readContext == source.readContext
}

internal class CoilViewerFrame(
    override val source: MediaTile,
    val image: coil3.Image,
    val request: ImageRequest,
    private val authority: MediaReadAuthority,
    val permit: MediaReadPermit,
) : ViewerFrame {
    val identity = source.readIdentity()
    override fun matches(source: MediaTile): Boolean = super.matches(source) && authority.currentPermit(identity) == permit
    override fun fits(width: Int, height: Int): Boolean =
        fitReady(image.width, image.height, source.width, source.height, width, height)
}

@Singleton
internal class ViewerImages @Inject constructor(
    @ApplicationContext private val context: Context,
    private val loader: ImageLoader,
    private val authority: MediaReadAuthority,
    private val posters: VideoPosterFrames,
) : PreviewLoader, StillZoomRenderer, StoryZoomRenderer {
    private var opening: Pair<String, ViewerFrame>? = null
    private val posterDecodes = Semaphore(1)

    @MainThread
    override fun offerOpening(frame: ViewerFrame): String = UUID.randomUUID().toString().also {
        opening = it to frame
    }

    @MainThread
    override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? {
        val pending = opening?.takeIf { it.first == id } ?: return null
        opening = null
        return pending.second.takeIf { it.matches(source) }
    }

    @MainThread
    override fun discardOpening(id: String?) {
        if (opening?.first == id) opening = null
    }

    override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? {
        val permit = authority.currentPermit(source.readIdentity()) ?: return null
        val poster = if (source.key.kind == MediaKind.VIDEO) posters.known(source.key, source.generationModified, source.size) else null
        val request = request(source, width, height, permit.volumeVersion, poster)
        val cache = loader.memoryCache ?: return null
        val image = cache[MemoryCache.Key(fitKey(source, width, height, permit.volumeVersion, poster))]?.image ?: return null
        return CoilViewerFrame(source, image, request, authority, permit)
            .takeIf { it.matches(source) && it.fits(width, height) }
    }

    override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
        val identity = source.readIdentity()
        val permit = authority.authorize(identity).getOrNull() ?: return ViewerMediaFailure.UNAVAILABLE.left()
        val frame = if (source.key.kind == MediaKind.VIDEO) try {
            val poster = posterDecodes.withPermit {
                val job = currentCoroutineContext().job
                withContext(Dispatchers.IO) {
                    posters.frame(source.key, source.generationModified, source.size, source.viewerUri(), loader.diskCache,
                        width, height, fill = false) { !job.isActive }
                }
            }
            val request = request(source, width, height, permit.volumeVersion, poster.micros)
            val image = poster.bitmap.asImage()
            loader.memoryCache?.set(MemoryCache.Key(fitKey(source, width, height, permit.volumeVersion, poster.micros)), MemoryCache.Value(image))
            CoilViewerFrame(source, image, request, authority, permit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            return ViewerMediaFailure.UNAVAILABLE.left()
        } catch (_: RuntimeException) {
            return ViewerMediaFailure.UNAVAILABLE.left()
        } else {
            val request = request(source, width, height, permit.volumeVersion, null)
            val result = loader.execute(request)
            if (result !is SuccessResult) return ViewerMediaFailure.UNAVAILABLE.left()
            CoilViewerFrame(source, result.image, request, authority, permit)
        }
        if (authority.authorize(identity).getOrNull() != permit || !frame.matches(source)) {
            return ViewerMediaFailure.UNAVAILABLE.left()
        }
        return frame.right()
    }

    private fun request(source: MediaTile, width: Int, height: Int, volumeVersion: String, poster: Long?): ImageRequest {
        require(width > 0 && height > 0)
        return ImageRequest.Builder(context)
            .apply { if (poster != null) extras.setAll(Extras.EMPTY.withVideoPoster(poster)) }
            .data(source.viewerUri())
            .size(width, height)
            .scale(Scale.FIT)
            .precision(Precision.EXACT)
            .memoryCacheKey(fitKey(source, width, height, volumeVersion, poster))
            .diskCacheKey("mj-viewer-source-v2|${source.key}|${source.generationModified}|${source.size}|${volumeVersion.length}:$volumeVersion")
            .diskCachePolicy(if (source.key.kind == MediaKind.VIDEO) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .crossfade(false)
            .build()
    }

    @Composable
    override fun Still(frame: ViewerFrame, modifier: Modifier, onClickLabel: String,
        description: String, doubleTapZoom: Float, doubleTapSteps: Boolean, onFitted: (Boolean) -> Unit, onClick: () -> Unit) {
        if (!authorized(frame as CoilViewerFrame)) return
        val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = MAXIMUM_ZOOM))
        val currentOnFitted by rememberUpdatedState(onFitted)
        LaunchedEffect(zoom) {
            snapshotFlow { (zoom.zoomFraction ?: 0f) <= 0.001f }.collect { currentOnFitted(it) }
        }
        DisposableEffect(zoom) { onDispose { currentOnFitted(false) } }
        val imageState = rememberZoomableImageState(zoom)
        val scope = rememberCoroutineScope()
        rememberViewerZoomControl(zoom, scope)
        val labels = zoomActionLabels()
        var viewport by remember { mutableStateOf(IntSize.Zero) }
        val transformation = zoom.contentTransformation
        val level = stringResource(R.string.media_zoom_level, transformation.scaleMetadata.userZoom)
        val actions = zoomAccessibilityActions(zoom, scope, viewport, labels)
        val imageSemantics = Modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Image
            stateDescription = level
            onClick(onClickLabel) { onClick(); true }
            customActions = actions
        }
        val currentOnClick by rememberUpdatedState(onClick)
        val earlyTap = Modifier.pointerInput(Unit) {
            var secondTapUntil = 0L
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val secondTap = down.uptimeMillis < secondTapUntil
                if (!secondTap && imageState.isImageDisplayed && !imageState.isPlaceholderDisplayed) return@awaitEachGesture
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var change = down
                    while (change.pressed) {
                        change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                            ?.takeIf { it.id == down.id && (it.position - down.position).getDistance() <= viewConfiguration.touchSlop }
                            ?: return@withTimeoutOrNull null
                    }
                    change
                } ?: return@awaitEachGesture
                up.consume()
                secondTapUntil = if (secondTap) 0L else up.uptimeMillis + viewConfiguration.doubleTapTimeoutMillis
                if (!secondTap) currentOnClick()
            }
        }
        Box(modifier.then(imageSemantics).then(earlyTap).onSizeChanged { viewport = it }) {
            CompositionLocalProvider(LocalHapticFeedback provides NoViewerZoomHaptics) {
                ZoomableAsyncImage(
                    model = frame.request,
                    imageLoader = loader,
                    contentDescription = null,
                    state = imageState,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onClick = { onClick() },
                    onDoubleClick = steppedDoubleTapZoom({ doubleTapZoom }, { doubleTapSteps }) { viewport },
                )
            }
            if ((zoom.zoomFraction ?: 0f) <= 0.001f || !imageState.isImageDisplayed) {
                DrawFit(frame, Modifier.fillMaxSize())
            }
        }
    }

    @Composable
    override fun StoryStill(frame: ViewerFrame, modifier: Modifier, onZoomed: (Boolean) -> Unit) {
        if (!authorized(frame as CoilViewerFrame)) return
        val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = MAXIMUM_ZOOM))
        val imageState = rememberZoomableImageState(zoom)
        val zoomed by remember(zoom) { derivedStateOf { (zoom.zoomFraction ?: 0f) > 0.001f } }
        val currentOnZoomed by rememberUpdatedState(onZoomed)
        LaunchedEffect(zoom) {
            snapshotFlow { zoomed }.collect { currentOnZoomed(it) }
        }
        DisposableEffect(zoom) { onDispose { currentOnZoomed(false) } }
        Box(modifier.clearAndSetSemantics { }) {
            CompositionLocalProvider(LocalHapticFeedback provides NoViewerZoomHaptics) {
                ZoomableAsyncImage(
                    model = frame.request,
                    imageLoader = loader,
                    contentDescription = null,
                    state = imageState,
                    contentScale = ContentScale.Fit,
                    onClick = null,
                    onLongClick = null,
                    onDoubleClick = NoStoryZoomDoubleTap,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (!zoomed || !imageState.isImageDisplayed) DrawFit(frame, Modifier.fillMaxSize())
        }
    }

    @Composable
    override fun Fit(frame: ViewerFrame, modifier: Modifier) {
        if (authorized(frame as CoilViewerFrame)) DrawFit(frame, modifier)
    }

    @Composable
    private fun authorized(frame: CoilViewerFrame): Boolean {
        val observed by remember(frame) { authority.observe(frame.identity) }
            .collectAsStateWithLifecycle(initialValue = authority.currentPermit(frame.identity))
        return observed == frame.permit && frame.matches(frame.source)
    }

    @Composable
    private fun DrawFit(frame: CoilViewerFrame, modifier: Modifier) {
        val context = LocalContext.current
        val painter = remember(frame, context) { frame.image.asPainter(context) }
        Image(painter, null, modifier, contentScale = ContentScale.Fit)
    }
}

internal fun MediaTile.viewerUri(): Uri = when (key.kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(key.volumeName, key.mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(key.volumeName, key.mediaStoreId)
}

internal fun fitKey(source: MediaTile, width: Int, height: Int, volumeVersion: String, poster: Long? = null): String =
    "mj-viewer-fit-v2|${source.key}|${source.generationModified}|${source.size}|${volumeVersion.length}:$volumeVersion|${width}x$height" +
        if (poster == null) "" else "|$PREVIEW_TRANSFORM_VIDEO_POSTER:$poster"

private fun MediaTile.readIdentity() = MediaReadIdentity(key, generationModified, size, readContext)

internal fun fitReady(imageWidth: Int, imageHeight: Int, sourceWidth: Int, sourceHeight: Int,
    viewportWidth: Int, viewportHeight: Int): Boolean {
    if (imageWidth <= 0 || imageHeight <= 0) return false
    val fitScale = minOf(viewportWidth.toDouble() / imageWidth, viewportHeight.toDouble() / imageHeight)
    if (fitScale <= 1.0) return true
    return sourceWidth > 0 && sourceHeight > 0 &&
        maxOf(imageWidth, imageHeight) >= maxOf(sourceWidth, sourceHeight) &&
        minOf(imageWidth, imageHeight) >= minOf(sourceWidth, sourceHeight)
}
