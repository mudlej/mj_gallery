package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(UnstableApi::class)
internal class SurfacePlayer(context: Context, file: File, width: Int, height: Int) : AutoCloseable {
    private val thread = HandlerThread("surface-player").apply { start() }
    private val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 3)
    @Volatile private var code: Int? = null
    @Volatile private var shownUs = C.TIME_UNSET
    private lateinit var player: ExoPlayer

    init {
        reader.setOnImageAvailableListener({ source -> source.acquireLatestImage()?.use { code = VideoSampleTables.band(it) } },
            Handler(thread.looper))
        Handler(android.os.Looper.getMainLooper()).post {
            player = ExoPlayer.Builder(context).build().apply {
                setSeekParameters(SeekParameters.EXACT)
                volume = 0f
                setVideoSurface(reader.surface)
                setVideoFrameMetadataListener { presentationTimeUs, _, _, _ -> shownUs = presentationTimeUs }
                setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                prepare()
            }
        }
    }

    suspend fun seek(ms: Long): Pair<Long, Int> {
        delay(300)
        withContext(Dispatchers.Main) {
            if (player.currentPosition != ms) {
                code = null
                shownUs = C.TIME_UNSET
                player.seekTo(ms)
            }
        }
        return withTimeout(10_000) {
            while (code == null || shownUs == C.TIME_UNSET) delay(20)
            delay(300)
            shownUs to checkNotNull(code)
        }
    }

    override fun close() {
        val released = java.util.concurrent.CountDownLatch(1)
        Handler(android.os.Looper.getMainLooper()).post { player.release(); released.countDown() }
        released.await(5, java.util.concurrent.TimeUnit.SECONDS)
        reader.close()
        thread.quitSafely()
    }
}
