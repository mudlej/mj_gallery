package com.mudlej.mjgallery.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Scale
import coil3.video.VideoFrameDecoder
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

internal const val CENTER_CROP_TRANSFORM = "center-crop"

data class PreviewRequest(
    val key: MediaKey,
    val generationModified: Long,
    val sourceSize: Long,
    val contentDescription: String,
    val failureDescription: String,
)

fun interface PreviewRenderer {
    @Composable
    operator fun invoke(request: PreviewRequest, modifier: Modifier)
}

@Singleton
internal class CoilMediaPreview @Inject constructor(
    private val imageLoader: ImageLoader,
) : PreviewRenderer {
    @Composable
    override fun invoke(request: PreviewRequest, modifier: Modifier) {
        var measuredPx by remember(request.key) { mutableIntStateOf(0) }
        var failed by remember(request.key, measuredPx) { mutableStateOf(false) }
        Box(
            modifier = modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .onSizeChanged { size -> measuredPx = maxOf(0, size.width, size.height) },
            contentAlignment = Alignment.Center,
        ) {
            if (measuredPx > 0) {
                AsyncImage(
                    model = ImageRequest.Builder(androidx.compose.ui.platform.LocalContext.current)
                        .data(request.key.contentUri())
                        .size(measuredPx, measuredPx)
                        .scale(Scale.FILL)
                        .memoryCacheKey(request.cacheKey(measuredPx))
                        .diskCacheKey(request.cacheKey(measuredPx))
                        .build(),
                    imageLoader = imageLoader,
                    contentDescription = request.contentDescription,
                    contentScale = ContentScale.Crop,
                    onSuccess = { failed = false },
                    onError = { failed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (failed) {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = request.failureDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun PreviewRequest.cacheKey(actualPx: Int): String = buildString {
    append(key.volumeName.length).append(':').append(key.volumeName)
    append('|').append(key.kind.name)
    append('|').append(key.mediaStoreId)
    append('|').append(generationModified)
    append('|').append(sourceSize)
    append('|').append(CENTER_CROP_TRANSFORM)
    append('|').append(actualPx)
}

private fun MediaKey.contentUri(): Uri = when (kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volumeName, mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volumeName, mediaStoreId)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PreviewBindingModule {
    @Binds abstract fun bindPreviewRenderer(renderer: CoilMediaPreview): PreviewRenderer
}

@Module
@InstallIn(SingletonComponent::class)
internal object CoilLoaderModule {
    @Provides
    @Singleton
    fun imageLoader(@ApplicationContext context: Context): ImageLoader = ImageLoader.Builder(context)
        .components { add(VideoFrameDecoder.Factory()) }
        .build()
}
