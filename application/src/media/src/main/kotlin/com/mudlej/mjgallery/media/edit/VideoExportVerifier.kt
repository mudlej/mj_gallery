package com.mudlej.mjgallery.media.edit

import android.content.Context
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
import com.mudlej.mjgallery.media.privacy.WebmInspect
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
    private const val BITRATE_OVERSHOOT = 1.5
    private const val RATE_SETTLE_US = 1_000_000.0
    private val CONFIGURED = setOf(VideoCodecs.AAC, VideoCodecs.OPUS, VideoCodecs.VORBIS)

    fun verify(context: Context, file: File, probed: ProbedVideo, plan: VideoExportPlan, recipe: EditRecipe, result: ExportResult,
        policy: EditMetadataPolicy): VideoPictures {
        val head = FileInputStream(file).use { input -> ByteArray(64).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
        check(VideoContainers.sniff(head) == plan.format.mimeType) { "container ${VideoContainers.sniff(head)}" }
        val ran = pictures(plan, result)
        val audioProcess = when (plan.audio) {
            VideoAudioMode.REMOVED -> ExportResult.CONVERSION_PROCESS_NA
            VideoAudioMode.KEPT -> ExportResult.CONVERSION_PROCESS_TRANSMUXED
            VideoAudioMode.TRANSCODED -> ExportResult.CONVERSION_PROCESS_TRANSCODED
        }
        check(result.audioConversionProcess == audioProcess) { "audio process ${result.audioConversionProcess}" }
        tracks(file, probed, plan)
        timeline(file, probed, plan)
        val samples = VideoSampleCheck.check(file, plan, ran)
        if (ran == VideoPictures.REENCODED) bitrate(samples, plan)
        if (plan.clips.isNotEmpty()) {
            VideoJoinCheck.check(context, file, probed.read, plan, recipe, samples)
        }
        if (plan.format == VideoOutputFormat.WEBM) structure(file)
        frames(file, probed, plan, policy)
        if (policy == EditMetadataPolicy.REMOVE) clean(file, plan.format)
        return ran
    }

    private fun pictures(plan: VideoExportPlan, result: ExportResult): VideoPictures {
        val video = result.videoConversionProcess
        val optimisation = result.optimizationResult
        val ran = when {
            optimisation == ExportResult.OPTIMIZATION_SUCCEEDED && video == ExportResult.CONVERSION_PROCESS_TRANSMUXED_AND_TRANSCODED ->
                VideoPictures.JOINED
            optimisation == ExportResult.OPTIMIZATION_NONE && video == ExportResult.CONVERSION_PROCESS_TRANSMUXED -> VideoPictures.COPIED
            optimisation != ExportResult.OPTIMIZATION_SUCCEEDED && video == ExportResult.CONVERSION_PROCESS_TRANSCODED -> VideoPictures.REENCODED
            else -> null
        }
        val abandoned = plan.pictures == VideoPictures.JOINED && ran == VideoPictures.REENCODED
        val planned = ran == plan.pictures && (ran == VideoPictures.JOINED || optimisation == ExportResult.OPTIMIZATION_NONE)
        check(planned || abandoned) {
            "pictures planned ${plan.pictures}, video process $video, trim optimisation $optimisation"
        }
        if (abandoned) Log.i(TAG, "join abandoned by Media3 ($optimisation), every picture re-encoded")
        return checkNotNull(ran)
    }

    private fun structure(file: File) = try {
        RandomAccessFile(file, "r").use { WebmInspect.checkTrackEntries(it.channel) }
    } catch (failure: StripRejected) {
        Log.w(TAG, "track entries ${failure.message}")
        throw Refusal(EditFailure.VERIFY_FAILED)
    }

    private fun clean(file: File, format: VideoOutputFormat) {
        try {
            RandomAccessFile(file, "r").use { access ->
                if (format == VideoOutputFormat.WEBM) WebmInspect.inspect(access.channel)
                else Mp4Inspect.creationTimes(access.channel).let { check(it.isNotEmpty() && it.all { time -> time == 0L }) { "creation times $it" } }
            }
        } catch (failure: StripRejected) {
            Log.w(TAG, "structure ${failure.message}")
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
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
            val transfer = video.int(MediaFormat.KEY_COLOR_TRANSFER)
            val hdr = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG
            if (plan.transcodeVideo) check(hdr == (probed.facts.hdr && plan.hdr == VideoHdrMode.KEEP)) { "transfer $transfer" }
            else check(!hdr || probed.facts.hdr) { "transfer $transfer" }
            audios.singleOrNull()?.let { audio ->
                check(audio.mime() == plan.audioMimeType) { "audio mime ${audio.mime()}" }
                if (plan.audioMimeType == probed.facts.audioMimeType) {
                    probed.audioSampleRate?.let { check(audio.int(MediaFormat.KEY_SAMPLE_RATE) == it) { "sample rate" } }
                }
                probed.audioChannels?.let { check(audio.int(MediaFormat.KEY_CHANNEL_COUNT) == it) { "channels" } }
                check((audio.int(MediaFormat.KEY_SAMPLE_RATE) ?: 0) > 0 && (audio.int(MediaFormat.KEY_CHANNEL_COUNT) ?: 0) > 0) { "audio $audio" }
                if (audio.mime() in CONFIGURED) check(audio.containsKey("csd-0")) { "no codec data in $audio" }
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun bitrate(samples: List<WrittenSample>, plan: VideoExportPlan) {
        val planned = plan.videoBitrate ?: return
        val times = samples.map { it.timeUs }.sorted()
        if (times.size < 2) return
        val lengthUs = times.last() - times.first() + plan.outputFrameUs
        val keys = samples.filter { it.sync }.sumOf { it.bytes }
        val measured = samples.sumOf { it.bytes } * 8 * 1_000_000.0 / lengthUs
        val allowed = planned * BITRATE_OVERSHOOT + (keys * 8 * 1_000_000.0 + planned * RATE_SETTLE_US) / lengthUs
        Log.i(TAG, "bitrate measured ${measured.toLong()} bps over $lengthUs us, planned $planned, allowed ${allowed.toLong()}")
        check(measured <= allowed) { "bitrate ${measured.toLong()} bps, planned $planned" }
    }

    private fun timeline(file: File, probed: ProbedVideo, plan: VideoExportPlan) {
        val spans = VideoTimeline.read(file)
        val video = spans["video"] ?: return check(false) { "no video samples" }
        val frameUs = plan.outputFrameUs
        val tolerance = plan.durationToleranceUs
        check(video.firstUs >= 0 && video.firstUs <= plan.firstVideoUs + max(tolerance, 3 * frameUs)) { "first picture at ${video.firstUs}" }
        val endUs = plan.firstVideoUs + plan.expectedVideoDurationUs
        check(abs(video.endUs - endUs) <= tolerance + frameUs) { "pictures end at ${video.endUs}, expected $endUs" }
        val audio = spans["audio"]
        if (plan.audio != VideoAudioMode.REMOVED) {
            check(audio != null) { "no sound samples" }
            audio ?: return
            val packet = max(audio.stepUs, 1_000)
            check(audio.firstUs >= video.firstUs - 2 * packet && audio.firstUs <= video.firstUs + max(tolerance, packet)) {
                "first sound at ${audio.firstUs}, first picture at ${video.firstUs}"
            }
            check(audio.endUs <= plan.firstVideoUs + plan.rangeUs + tolerance + packet) { "sound ends at ${audio.endUs}, kept ${plan.rangeUs}" }
            val available = if (plan.clips.isNotEmpty()) plan.rangeUs
                else probed.facts.audioDurationUs.takeIf { it > 0 }?.let { plan.outputUs(it - plan.clipStartUs) } ?: plan.rangeUs
            check(audio.endUs >= minOf(plan.rangeUs, available) - tolerance - 3 * packet) { "sound ends at ${audio.endUs}, kept ${plan.rangeUs}" }
            if (plan.speed != VideoSpeed.NORMAL && available >= plan.rangeUs) {
                check(abs(audio.endUs - video.endUs) <= tolerance + 2 * packet) { "sound ends at ${audio.endUs}, pictures at ${video.endUs}" }
            }
        }
        val longest = maxOf(video.endUs, audio?.endUs ?: 0)
        val stated = MediaMetadataRetriever().let { retriever ->
            try {
                retriever.setDataSource(file.path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.times(1000)
            } finally {
                runCatching { retriever.release() }
            }
        }
        check(stated != null && abs(stated - longest) <= tolerance + frameUs) { "container states $stated, samples end at $longest" }
    }

    private fun frames(file: File, probed: ProbedVideo, plan: VideoExportPlan, policy: EditMetadataPolicy) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            val last = max(0L, plan.expectedVideoDurationUs - 2 * plan.outputFrameUs)
            listOf(0L, plan.expectedVideoDurationUs / 2, last).forEach { time ->
                val frame = retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, FRAME_PROBE_SIZE, FRAME_PROBE_SIZE)
                check(frame != null) { "no frame at $time" }
                frame?.recycle()
            }
            val created = VideoContainers.date(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
            val location = parseIso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            if (policy == EditMetadataPolicy.REMOVE || plan.format == VideoOutputFormat.WEBM) {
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
