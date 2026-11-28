package com.mudlej.mjgallery

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File

internal fun createViewerTestVideo(file: File, width: Int = 64, height: Int = 64, luma: Int? = null) {
    val codec = MediaCodec.createEncoderByType("video/avc")
    val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var started = false
    try {
        codec.configure(MediaFormat.createVideoFormat("video/avc", width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 120_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        var inputFrame = 0
        var eosQueued = false
        var track = -1
        val info = MediaCodec.BufferInfo()
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!eosQueued) {
                val input = codec.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    if (inputFrame == 360) {
                        codec.queueInputBuffer(input, 0, 0, 12_000_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        eosQueued = true
                    } else {
                        val bytes = ByteArray(width * height * 3 / 2) { index ->
                            if (index < width * height) (luma ?: (40 + inputFrame * 2)).toByte() else 128.toByte()
                        }
                        requireNotNull(codec.getInputBuffer(input)).apply { clear(); put(bytes) }
                        codec.queueInputBuffer(input, 0, bytes.size, inputFrame * 1_000_000L / 30, 0)
                        inputFrame++
                    }
                }
            }
            val output = codec.dequeueOutputBuffer(info, 10_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
                started = true
            } else if (output >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    check(started)
                    muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(output)), info)
                }
                codec.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
        error("Video fixture encoder timed out")
    } finally {
        codec.release()
        if (started) muxer.stop()
        muxer.release()
    }
}
