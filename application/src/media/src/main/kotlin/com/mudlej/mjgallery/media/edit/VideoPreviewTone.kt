package com.mudlej.mjgallery.media.edit

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.PlaybackVideoGraphWrapper
import androidx.media3.exoplayer.video.VideoFrameReleaseControl
import java.lang.ref.WeakReference

@OptIn(UnstableApi::class)
internal class VideoPreviewTone {
    private var tone = ToneColor.IDENTITY
    private var graphed = WeakReference<ExoPlayer>(null)
    private var effect: ToneTableEffect? = null

    fun set(tone: ToneColor): Boolean {
        if (tone == this.tone) return false
        this.tone = tone
        return true
    }

    fun attach(player: ExoPlayer) {
        if (tone.isIdentity) return
        val table = VideoToneTable.effect(tone)
        player.setVideoEffects(listOf<Effect>(table))
        effect = table
        graphed = WeakReference(player)
    }

    fun drawn(player: ExoPlayer) = graphed.get() === player

    fun update(player: ExoPlayer) {
        effect?.set(tone)
        if (!player.isPlaying) player.setVideoEffects(VideoFrameProcessor.REDRAW)
    }

    fun renderers(context: Context, base: DefaultRenderersFactory, hdr: Boolean): RenderersFactory {
        if (tone.isIdentity) return base
        return RenderersFactory { handler, video, audio, text, metadata ->
            base.createRenderers(handler, video, audio, text, metadata).map { renderer ->
                if (renderer !is MediaCodecVideoRenderer) return@map renderer
                renderer.release()
                Replayable(MediaCodecVideoRenderer.Builder(context)
                    .setEventHandler(handler)
                    .setEventListener(video)
                    .setAllowedJoiningTimeMs(DefaultRenderersFactory.DEFAULT_ALLOWED_VIDEO_JOINING_TIME_MS)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_FRAMES), hdr)
            }.toTypedArray()
        }
    }

    @SuppressLint("RestrictedApi")
    private class Replayable(builder: MediaCodecVideoRenderer.Builder, private val hdr: Boolean) : MediaCodecVideoRenderer(builder) {
        override fun createPlaybackVideoGraphWrapper(context: Context, control: VideoFrameReleaseControl): PlaybackVideoGraphWrapper =
            PlaybackVideoGraphWrapper.Builder(context, control)
                .setEnablePlaylistMode(true)
                .setEnableReplayableCache(true)
                .setClock(clock)
                .build()
                .apply { if (hdr) setRequestOpenGlToneMapping(true) }
    }

    private companion object {
        const val MAX_DROPPED_FRAMES = 50
    }
}
