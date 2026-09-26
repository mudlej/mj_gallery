package com.mudlej.mjgallery.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID
import androidx.annotation.MainThread
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

enum class ViewerMediaFailure { UNAVAILABLE, UNSUPPORTED }

private object NoViewerZoomHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

interface ViewerFrame {
    val source: MediaTile
    fun fits(width: Int, height: Int): Boolean
    fun matches(source: MediaTile): Boolean = this.source.key == source.key &&
        this.source.generationModified == source.generationModified && this.source.size == source.size
}

internal class CoilViewerFrame(
    override val source: MediaTile,
    val image: coil3.Image,
    val request: ImageRequest,
) : ViewerFrame {
    override fun fits(width: Int, height: Int): Boolean =
        fitReady(image.width, image.height, source.width, source.height, width, height)
}

@Singleton
internal class ViewerImages @Inject constructor(
    @ApplicationContext private val context: Context,
    private val loader: ImageLoader,
    private val authority: com.mudlej.mjgallery.domain.media.MediaReadAuthority,
    private val posters: VideoPosterFrames,
) : PreviewLoader, StillZoomRenderer {
    private var opening: Pair<String, ViewerFrame>? = null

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
        val poster = if (source.key.kind == MediaKind.VIDEO) posters.known(source.key, source.generationModified, source.size) else null
        val request = request(source, width, height, poster)
        val cache = loader.memoryCache ?: return null
        val image = cache[MemoryCache.Key(fitKey(source, width, height, poster))]?.image ?: run {
            val prefix = PreviewSource(source.key, source.generationModified, source.size, 1)
                .identity.canonicalKey.substringBeforeLast('|') + "|"
            val suffix = authority.volumeVersion(source.key.volumeName)?.let(::previewVersionSuffix) ?: return null
            cache.keys.asSequence().filter { it.key.startsWith(prefix) && it.key.endsWith(suffix) }
                .mapNotNull { cache[it]?.image }
                .filter { fitReady(it.width, it.height, source.width, source.height, width, height) }
                .minByOrNull { it.width.toLong() * it.height } ?: return null
        }
        return CoilViewerFrame(source, image, request)
    }

    override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
        if (source.key.kind == MediaKind.VIDEO) return try {
            val poster = withContext(Dispatchers.IO) {
                posters.frame(source.key, source.generationModified, source.size, source.viewerUri(), loader.diskCache, width, height, fill = false)
            }
            val request = request(source, width, height, poster.micros)
            val image = poster.bitmap.asImage()
            loader.memoryCache?.set(MemoryCache.Key(fitKey(source, width, height, poster.micros)), MemoryCache.Value(image))
            CoilViewerFrame(source, image, request).right()
        } catch (_: java.io.IOException) {
            ViewerMediaFailure.UNAVAILABLE.left()
        } catch (_: SecurityException) {
            ViewerMediaFailure.UNAVAILABLE.left()
        }
        val request = request(source, width, height, null)
        val result = loader.execute(request)
        return if (result is SuccessResult) CoilViewerFrame(source, result.image, request).right()
        else ViewerMediaFailure.UNAVAILABLE.left()
    }

    private fun request(source: MediaTile, width: Int, height: Int, poster: Long?): ImageRequest {
        require(width > 0 && height > 0)
        return ImageRequest.Builder(context)
            .apply { if (poster != null) extras.setAll(Extras.EMPTY.withVideoPoster(poster)) }
            .data(source.viewerUri())
            .size(width, height)
            .scale(Scale.FIT)
            .precision(Precision.EXACT)
            .memoryCacheKey(fitKey(source, width, height, poster))
            .diskCacheKey("${source.key}|${source.generationModified}|${source.size}")
            .diskCachePolicy(if (source.key.kind == MediaKind.VIDEO) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .crossfade(false)
            .build()
    }

    @Composable
    override fun Still(frame: ViewerFrame, modifier: Modifier, onClickLabel: String,
        description: String, onClick: () -> Unit) {
        val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 8f))
        val imageState = rememberZoomableImageState(zoom)
        val scope = rememberCoroutineScope()
        val zoomIn = stringResource(R.string.media_zoom_in)
        val zoomOut = stringResource(R.string.media_zoom_out)
        val reset = stringResource(R.string.media_zoom_reset)
        val level = stringResource(R.string.media_zoom_level, zoom.contentTransformation.scaleMetadata.userZoom)
        val imageSemantics = Modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Image
            stateDescription = level
            onClick(onClickLabel) { onClick(); true }
            customActions = listOf(
                CustomAccessibilityAction(zoomIn) { scope.launch { zoom.zoomBy(2f) }; true },
                CustomAccessibilityAction(zoomOut) { scope.launch { zoom.zoomBy(0.5f) }; true },
                CustomAccessibilityAction(reset) { scope.launch { zoom.resetZoom() }; true },
            )
        }
        Box(modifier.then(imageSemantics)) {
            CompositionLocalProvider(LocalHapticFeedback provides NoViewerZoomHaptics) {
                ZoomableAsyncImage(
                    model = (frame as CoilViewerFrame).request,
                    imageLoader = loader,
                    contentDescription = null,
                    state = imageState,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onClick = { onClick() },
                    onDoubleClick = DoubleClickToZoomListener { state, centroid ->
                        DoubleClickToZoomListener.cycle(maxZoomFactor = state.zoomSpec.maximum.factor / 2f)
                            .onDoubleClick(state, centroid)
                    },
                )
            }
            if ((zoom.zoomFraction ?: 0f) <= 0.001f || !imageState.isImageDisplayed) {
                Fit(frame, Modifier.fillMaxSize())
            }
        }
    }

    @Composable
    override fun Fit(frame: ViewerFrame, modifier: Modifier) {
        val context = LocalContext.current
        val painter = remember(frame, context) { (frame as CoilViewerFrame).image.asPainter(context) }
        Image(painter, null, modifier, contentScale = ContentScale.Fit)
    }
}

internal fun MediaTile.viewerUri(): Uri = when (key.kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(key.volumeName, key.mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(key.volumeName, key.mediaStoreId)
}

internal fun fitKey(source: MediaTile, width: Int, height: Int, poster: Long? = null): String =
    "mj-viewer-fit-v1|${source.key}|${source.generationModified}|${source.size}|${width}x$height" +
        if (poster == null) "" else "|$PREVIEW_TRANSFORM_VIDEO_POSTER:$poster"

internal fun fitReady(imageWidth: Int, imageHeight: Int, sourceWidth: Int, sourceHeight: Int,
    viewportWidth: Int, viewportHeight: Int): Boolean {
    if (imageWidth <= 0 || imageHeight <= 0) return false
    val fitScale = minOf(viewportWidth.toDouble() / imageWidth, viewportHeight.toDouble() / imageHeight)
    if (fitScale <= 1.0) return true
    return sourceWidth > 0 && sourceHeight > 0 &&
        maxOf(imageWidth, imageHeight) >= maxOf(sourceWidth, sourceHeight) &&
        minOf(imageWidth, imageHeight) >= minOf(sourceWidth, sourceHeight)
}
