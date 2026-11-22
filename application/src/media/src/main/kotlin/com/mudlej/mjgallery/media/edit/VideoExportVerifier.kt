package com.mudlej.mjgallery.media.edit

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportResult
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.details.parseIso6709
import com.mudlej.mjgallery.media.privacy.Mp4Inspect
import com.mudlej.mjgallery.media.privacy.StripRejected
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.max

@OptIn(UnstableApi::class)
internal object VideoExportVerifier {
    private const val TAG = "VideoEditVerify"
    private const val LOCATION_TOLERANCE = 1.5e-4
    private const val FRAME_PROBE_SIZE = 320

    fun verify(file: File, probed: ProbedVideo, plan: VideoExportPlan, result: ExportResult, policy: EditMetadataPolicy) {
        val head = FileInputStream(file).use { input -> ByteArray(16).also { input.read(it) } }
        check(VideoContainers.sniff(head) == VideoExportPlanner.MP4) { "container" }
        val videoProcess = if (plan.transcodeVideo) ExportResult.CONVERSION_PROCESS_TRANSCODED else ExportResult.CONVERSION_PROCESS_TRANSMUXED
        check(result.videoConversionProcess == videoProcess) { "video process ${result.videoConversionProcess}" }
        val audioProcess = when (plan.audio) {
            VideoAudioMode.REMOVED -> ExportResult.CONVERSION_PROCESS_NA
            VideoAudioMode.KEPT -> ExportResult.CONVERSION_PROCESS_TRANSMUXED
            VideoAudioMode.TRANSCODED -> ExportResult.CONVERSION_PROCESS_TRANSCODED
        }
        check(result.audioConversionProcess == audioProcess) { "audio process ${result.audioConversionProcess}" }
        tracks(file, probed, plan)
        frames(file, probed, plan, policy)
        if (policy == EditMetadataPolicy.REMOVE) clean(file)
    }

    private fun clean(file: File) {
        val times = try {
            RandomAccessFile(file, "r").use { Mp4Inspect.creationTimes(it.channel) }
        } catch (failure: StripRejected) {
            Log.w(TAG, "structure ${failure.message}")
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
        check(times.isNotEmpty() && times.all { it == 0L }) { "creation times $times" }
    }

    private fun tracks(file: File, probed: ProbedVideo, plan: VideoExportPlan) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val videos = formats.filter { it.mime().startsWith("video/") }
            val audios = formats.filter { it.mime().startsWith("audio/") }
            val expectedAudio = if (plan.audio == VideoAudioMode.REMOVED) 0 else 1
            check(videos.size == 1 && audios.size == expectedAudio && formats.size == 1 + expectedAudio) { "tracks ${formats.map { it.mime() }}" }
            val video = videos.single()
            check(video.mime() == plan.videoMimeType) { "video mime ${video.mime()}" }
            val width = checkNotNull(video.int(MediaFormat.KEY_WIDTH))
            val height = checkNotNull(video.int(MediaFormat.KEY_HEIGHT))
            val rotation = Math.floorMod(video.int(MediaFormat.KEY_ROTATION) ?: 0, 360)
            val display = if (rotation % 180 == 0) width to height else height to width
            check(display == plan.width to plan.height) { "size $display rotation $rotation" }
            val duration = checkNotNull(video.long(MediaFormat.KEY_DURATION))
            check(abs(duration - plan.expectedVideoDurationUs) <= plan.durationToleranceUs) {
                "duration $duration expected ${plan.expectedVideoDurationUs}"
            }
            val transfer = video.int(MediaFormat.KEY_COLOR_TRANSFER)
            val hdr = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG
            if (plan.transcodeVideo) check(hdr == (probed.facts.hdr && plan.hdr == VideoHdrMode.KEEP)) { "transfer $transfer" }
            else check(!hdr || probed.facts.hdr) { "transfer $transfer" }
            audios.singleOrNull()?.let { audio ->
                check(audio.mime() == plan.audioMimeType) { "audio mime ${audio.mime()}" }
                probed.audioSampleRate?.let { check(audio.int(MediaFormat.KEY_SAMPLE_RATE) == it) { "sample rate" } }
                probed.audioChannels?.let { check(audio.int(MediaFormat.KEY_CHANNEL_COUNT) == it) { "channels" } }
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun frames(file: File, probed: ProbedVideo, plan: VideoExportPlan, policy: EditMetadataPolicy) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            val frameUs = (probed.facts.frameDurationMs * 1000).toLong()
            val last = max(0L, plan.expectedVideoDurationUs - 2 * frameUs)
            listOf(0L, plan.expectedVideoDurationUs / 2, last).forEach { time ->
                val frame = retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_PROBE_SIZE, FRAME_PROBE_SIZE)
                check(frame != null) { "no frame at $time" }
                frame?.recycle()
            }
            val created = VideoContainers.date(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
            val location = parseIso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            if (policy == EditMetadataPolicy.REMOVE) {
                check(created == null && retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) == null) {
                    "metadata left: created $created location $location"
                }
                return
            }
            check(created?.div(1000) == probed.metadata.createdMs?.div(1000)) { "created $created expected ${probed.metadata.createdMs}" }
            val expected = probed.metadata.location
            when {
                expected != null -> check(location != null && abs(location.latitude - expected.latitude) <= LOCATION_TOLERANCE &&
                    abs(location.longitude - expected.longitude) <= LOCATION_TOLERANCE) { "location $location expected $expected" }
                probed.facts.locationReadable -> check(location == null) { "location added $location" }
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    private inline fun check(value: Boolean, reason: () -> String) {
        if (!value) {
            Log.w(TAG, reason())
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
    }
}
