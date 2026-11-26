package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal object VideoAssets {
    const val FRAMES = 120

    fun copy(fixtures: VideoFixtures, name: String): File = fixtures.file(name).also { target ->
        InstrumentationRegistry.getInstrumentation().context.assets.open("video-fixtures/$name").use { input ->
            target.outputStream().use(input::copyTo)
        }
    }

    fun brand(file: File): String = RandomAccessFile(file, "r").use { access ->
        ByteArray(12).also(access::readFully).let { String(it, 4, 8, Charsets.US_ASCII) }
    }

    class Played(val durationMs: Long, val positionMs: Long, val tracks: Tracks)

    suspend fun play(context: Context, file: File): Played = withContext(Dispatchers.Main) {
        val player = ExoPlayer.Builder(context).build()
        try {
            player.volume = 0f
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            player.prepare()
            withTimeout(15_000) {
                while (player.playbackState != Player.STATE_READY) {
                    player.playerError?.let { throw AssertionError("player error for ${file.name}", it) }
                    delay(20)
                }
                player.play()
                while (player.currentPosition < 1_000 && player.playbackState != Player.STATE_ENDED) {
                    player.playerError?.let { throw AssertionError("player error for ${file.name}", it) }
                    delay(20)
                }
            }
            Played(player.duration, player.currentPosition, player.currentTracks)
        } finally {
            player.release()
        }
    }

    fun Tracks.has(type: Int) = groups.any { it.type == type && it.isSupported }
}
