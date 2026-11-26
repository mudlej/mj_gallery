package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import com.mudlej.mjgallery.media.edit.VideoEditSession
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.VideoSavePlan
import com.mudlej.mjgallery.media.edit.VideoSource
import java.util.Collections
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow

internal fun deviceVideoTile() = MediaTile(MediaKey.create("external_primary", MediaKind.VIDEO, 8).getOrNull()!!,
    "VID_8.mp4", "video/mp4", 1920, 1080, 10_000, 10, 10, 3, 4096)

internal fun deviceVideoSource(mime: String = "video/mp4", hasAudio: Boolean = true, warnings: Set<EditWarning> = emptySet()) =
    VideoSource(1920, 1080, 10_000, 1000.0 / 30, hasAudio, mime, warnings)

internal class DeviceVideoSession(override val source: VideoSource) : VideoEditSession {
    override val playback = MutableStateFlow(PreviewPlayback(ready = true))
    val seeks: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    override fun setParts(parts: List<com.mudlej.mjgallery.media.edit.VideoRange>) = Unit

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
        playback.value = playback.value.copy(positionMs = positionMs)
    }

    override fun play() { playback.value = playback.value.copy(playing = true) }

    override fun pause() { playback.value = playback.value.copy(playing = false) }

    override fun setAudio(muted: Boolean, volume: Int) = Unit

    val tones: MutableList<com.mudlej.mjgallery.media.edit.ToneColor> = Collections.synchronizedList(mutableListOf())

    override fun setTone(tone: com.mudlej.mjgallery.media.edit.ToneColor) { tones += tone }

    override suspend fun shownFrameUs(): Long? = playback.value.positionMs * 1000

    override suspend fun suspendForExport() = Unit

    override fun resumeAfterExport() = Unit

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> = List(timesUs.size) { index ->
        Bitmap.createBitmap(heightPx * 16 / 9, heightPx, Bitmap.Config.ARGB_8888).apply {
            eraseColor(if (index % 2 == 0) android.graphics.Color.rgb(40, 90, 160) else android.graphics.Color.rgb(160, 90, 40))
        }
    }

    @Composable
    override fun Frame(modifier: Modifier) {
        Box(modifier.background(Color(0xFF2E7D32)).testTag("fake-video-frame"))
    }

    override fun close() = Unit
}

internal class DeviceVideoEngine(private val source: VideoSource, private val warnings: Set<EditWarning> = emptySet(),
    private val output: String = "video/mp4", private val openFailure: EditError? = null, private val frameRate: Int? = null) :
    VideoEditEngine {
    lateinit var session: DeviceVideoSession

    override fun supports(mimeType: String) = true

    override suspend fun check(item: EditSubject): EditError? = openFailure

    override suspend fun open(item: EditSubject): Either<EditError, VideoEditSession> =
        openFailure?.left() ?: DeviceVideoSession(source).also { session = it }.right()

    override suspend fun planSave(item: EditSubject, recipe: EditRecipe): Either<EditError, VideoSavePlan> =
        VideoSavePlan(warnings, output, "video/x-vnd.on2.vp9", "audio/opus", frameRate).right()

    var cancelledOutside = false

    override suspend fun export(item: EditSubject, recipe: EditRecipe, metadata: com.mudlej.mjgallery.domain.media.EditMetadataPolicy,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        if (cancelledOutside) throw kotlin.coroutines.cancellation.CancellationException("notification Cancel")
        awaitCancellation()
    }

    override suspend fun discard(staged: StagedEdit) = Unit
}
