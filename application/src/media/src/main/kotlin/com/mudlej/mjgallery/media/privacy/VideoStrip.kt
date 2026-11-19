package com.mudlej.mjgallery.media.privacy

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

internal enum class VideoContainer(val extension: String, val mimeType: String, val muxer: Int) {
    MP4("mp4", "video/mp4", MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4),
    WEBM("webm", "video/webm", MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM),
    THREE_GPP("3gp", "video/3gpp", MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP),
}

internal data class VideoTracks(val container: VideoContainer, val video: Int, val audio: Int, val rotation: Int)

private const val MIN_SAMPLE_BUFFER = 2L * 1024 * 1024
private const val MAX_SAMPLE_BUFFER = 64L * 1024 * 1024

internal fun frameBytes(width: Int, height: Int): Long = width.toLong() * height * 3 / 2

internal fun sampleBufferSize(declared: List<Long>): Int {
    val size = declared.fold(MIN_SAMPLE_BUFFER, ::maxOf)
    if (size > MAX_SAMPLE_BUFFER) throw StripRejected("Declared sample size $size exceeds $MAX_SAMPLE_BUFFER")
    return size.toInt()
}

internal object VideoStrip {
    private val webmCodecs = setOf(MediaFormat.MIMETYPE_VIDEO_VP8, MediaFormat.MIMETYPE_VIDEO_VP9,
        MediaFormat.MIMETYPE_AUDIO_VORBIS, MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val threeGppCodecs = setOf(MediaFormat.MIMETYPE_VIDEO_H263, MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB)

    fun plan(context: Context, source: Uri): VideoTracks = extract(context, source) { extractor ->
        val formats = mediaTracks(extractor).map { extractor.getTrackFormat(it) }
        val mimes = formats.map { it.getString(MediaFormat.KEY_MIME).orEmpty() }
        val video = mimes.count { it.startsWith("video/") }
        if (video != 1) throw StripRejected("Expected one video track, found $video")
        VideoTracks(container(mimes), video, mimes.count { it.startsWith("audio/") },
            formats.first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }.rotation())
    }

    fun strip(context: Context, source: Uri, output: File, tracks: VideoTracks, checkActive: () -> Unit): List<Pair<String, Int>> =
        extract(context, source) { extractor ->
            val muxer = try { MediaMuxer(output.path, tracks.container.muxer) } catch (failure: IOException) {
                throw StripRejected("Muxer unavailable: ${failure.message}")
            }
            var started = false
            try {
                val mapping = HashMap<Int, Int>()
                val mimes = HashMap<Int, String>()
                val counts = HashMap<Int, Int>()
                val declared = ArrayList<Long>()
                for (track in mediaTracks(extractor)) {
                    val format = extractor.getTrackFormat(track)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        declared += format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).toLong()
                    } else if (format.containsKey(MediaFormat.KEY_WIDTH) && format.containsKey(MediaFormat.KEY_HEIGHT)) {
                        declared += frameBytes(format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT))
                    }
                    mapping[track] = muxer.addTrack(format)
                    mimes[track] = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    counts[track] = 0
                    extractor.selectTrack(track)
                }
                if (tracks.rotation != 0) muxer.setOrientationHint(tracks.rotation)
                muxer.start()
                started = true
                val bufferSize = sampleBufferSize(declared)
                val buffer = try { ByteBuffer.allocateDirect(bufferSize) } catch (_: OutOfMemoryError) {
                    throw StripRejected("Cannot allocate $bufferSize bytes for samples")
                }
                val info = MediaCodec.BufferInfo()
                var read = 0
                while (true) {
                    if (++read % 64 == 0) checkActive()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val track = extractor.sampleTrackIndex
                    val target = mapping[track] ?: throw StripRejected("Unselected track sample")
                    val time = extractor.sampleTime
                    if (time < 0) {
                        if (mimes.getValue(track).startsWith("video/")) throw StripRejected("Negative video timestamp")
                        extractor.advance()
                        continue
                    }
                    val sync = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    info.set(0, size, time, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(target, buffer, info)
                    counts[track] = counts.getValue(track) + 1
                    extractor.advance()
                }
                checkActive()
                if (counts.values.any { it == 0 }) throw StripRejected("A track has no samples")
                muxer.stop()
                started = false
                counts.map { (track, count) -> mimes.getValue(track) to count }.sortedWith(compareBy({ it.first }, { it.second }))
            } catch (failure: kotlinx.coroutines.CancellationException) {
                throw failure
            } catch (failure: IllegalStateException) {
                throw StripRejected("Muxer rejected the video: ${failure.message}")
            } catch (failure: IllegalArgumentException) {
                throw StripRejected("Muxer rejected a track: ${failure.message}")
            } finally {
                if (started) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
        }

    private fun container(mimes: List<String>): VideoContainer = when {
        mimes.all { it in webmCodecs } -> VideoContainer.WEBM
        mimes.any { it in webmCodecs } -> throw StripRejected("Mixed WebM and MP4 codecs: $mimes")
        mimes.any { it in threeGppCodecs } -> VideoContainer.THREE_GPP
        else -> VideoContainer.MP4
    }

    private fun mediaTracks(extractor: MediaExtractor): List<Int> = (0 until extractor.trackCount).filter {
        val mime = extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
        mime.startsWith("video/") || mime.startsWith("audio/")
    }

    private fun MediaFormat.rotation(): Int =
        if (containsKey(MediaFormat.KEY_ROTATION)) getInteger(MediaFormat.KEY_ROTATION) else 0

    private inline fun <T> extract(context: Context, source: Uri, block: (MediaExtractor) -> T): T {
        val extractor = MediaExtractor()
        try {
            try { extractor.setDataSource(context, source, null) } catch (failure: IOException) {
                throw StripRejected("Unreadable video: ${failure.message}")
            }
            return block(extractor)
        } finally {
            extractor.release()
        }
    }
}
