package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.media.metrics.LogSessionId
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.transformer.Codec
import com.google.common.collect.ImmutableList
import kotlin.math.abs
import kotlin.math.max
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4LocationData
import androidx.media3.container.Mp4OrientationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.TransformationRequest
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import arrow.core.Either
import arrow.core.flatMap
import arrow.core.getOrElse
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class, ExperimentalApi::class)
internal class VideoEditCore(private val context: Context, private val fastStart: Boolean = true) {
    private val exports = Mutex()
    private val staging: File by lazy {
        File(context.noBackupFilesDir, STAGING).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    suspend fun probe(uri: Uri, original: Uri?): Either<EditError, ProbedVideo> = withContext(Dispatchers.IO) {
        guarded(EditFailure.UNREADABLE) { VideoSourceProbe.probe(context, uri, original) }
    }

    suspend fun open(uri: Uri, original: Uri?): Either<EditError, VideoEditSession> = probe(uri, original).flatMap { probed ->
        if (!probed.facts.videoDecodable) return@flatMap EditError(EditFailure.UNDECODABLE).left()
        withContext(Dispatchers.Main.immediate) { VideoPreviewSession(context, probed.read, probed.source) }.right()
    }

    suspend fun planSave(uri: Uri, original: Uri?, recipe: EditRecipe): Either<EditError, VideoSavePlan> =
        probe(uri, original).flatMap { probed -> withContext(Dispatchers.IO) { resolve(probed, recipe) } }.map { (plan, _) ->
            VideoSavePlan(plan.warnings, plan.format.mimeType, plan.videoMimeType, plan.audioMimeType)
        }

    private fun resolve(probed: ProbedVideo, recipe: EditRecipe): Either<EditError, Pair<VideoExportPlan, VideoEncoderChoice?>> {
        val unavailable = HashSet<String>()
        val cut = cut(probed, recipe)
        val times = if ((recipe.video?.kept?.size ?: 1) > 1) VideoSourceProbe.sampleTimes(context, probed.read) else null
        while (true) {
            val plan = VideoExportPlanner.plan(probed.facts, recipe, unavailable, cut, times?.pictures, times?.sounds)
                .getOrElse { return it.left() }
            if (!plan.transcodeVideo) return (plan to null).right()
            val encoder = VideoEncoders.choose(plan.videoMimeType, plan.width, plan.height,
                probed.hdrColor.takeIf { plan.hdr == VideoHdrMode.KEEP }, plan.portrait)
            if (encoder != null) return (VideoExportPlanner.forEncoder(plan, encoder.bitrates) to encoder).right()
            if (!unavailable.add(plan.videoMimeType)) return EditError(EditFailure.UNSUPPORTED).left()
        }
    }

    private fun cut(probed: ProbedVideo, recipe: EditRecipe): VideoCut? {
        val startMs = recipe.video?.trimStartMs ?: 0L
        if ((startMs <= 0 && !probed.facts.videoHidden) || probed.facts.containerMimeType in VideoSources.SEARCHED) return null
        val cut = VideoSourceProbe.cut(context, probed.read, startMs * 1000) ?: return null
        return if (fastStart) cut else cut.copy(firstKeptClean = false, nextKeyUs = null)
    }

    suspend fun export(uri: Uri, original: Uri?, recipe: EditRecipe, onProgress: (Int?) -> Unit = {},
        policy: EditMetadataPolicy = EditMetadataPolicy.KEEP,
        recheck: suspend () -> EditError? = { null }): Either<EditError, StagedEdit> = exports.withLock {
        recheck()?.let { return@withLock it.left() }
        var target: File? = null
        var kept = false
        try {
            guarded(EditFailure.UNREADABLE) {
                val probed = withContext(Dispatchers.IO) { VideoSourceProbe.probe(context, uri, original) }
                val (plan, encoder) = withContext(Dispatchers.IO) { resolve(probed, recipe) }.getOrElse { throw Refusal(it) }
                if (plan.isIdentity) throw Refusal(EditFailure.UNSUPPORTED)
                val file = withContext(Dispatchers.IO) {
                    val usable = staging.usableSpace
                    if (plan.stagingBytes > usable) throw Refusal(EditError(EditFailure.NO_SPACE, plan.stagingBytes, usable))
                    File(staging, "edit-${UUID.randomUUID()}.${plan.format.extension}")
                }
                target = file
                onProgress(null)
                val result = transform(probed, plan, encoder, file, onProgress, policy)
                val (ran, sha) = withContext(Dispatchers.IO) {
                    phase(EditFailure.VERIFY_FAILED) {
                        VideoExportVerifier.verify(context, file, probed, plan, recipe, result, policy) to sha256(file)
                    }
                }
                Log.i(TAG, "pictures planned ${plan.pictures}, written $ran, trim optimisation ${result.optimizationResult}")
                recheck()?.let { throw Refusal(it) }
                kept = true
                StagedEdit(file, plan.format.mimeType, plan.format.extension, plan.width, plan.height, file.length(), sha, policy, ran)
            }
        } finally {
            if (!kept) target?.let { withContext(NonCancellable + Dispatchers.IO) { it.delete() } }
        }
    }

    fun discard(file: File) {
        if (file.parentFile == staging) file.delete()
    }

    private sealed interface Outcome {
        class Done(val result: ExportResult) : Outcome
        class Failed(val error: EditError) : Outcome
    }

    private class Capturing(private val delegate: Codec.EncoderFactory, private val transcode: Boolean) :
        Codec.EncoderFactory by delegate {
        @Volatile var video: Format? = null

        override fun videoNeedsEncoding(): Boolean = transcode

        override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
            delegate.createForVideoEncoding(format, logSessionId).also { video = it.configurationFormat }
    }

    private suspend fun transform(probed: ProbedVideo, plan: VideoExportPlan, encoder: VideoEncoderChoice?, file: File,
        onProgress: (Int?) -> Unit, policy: EditMetadataPolicy): ExportResult {
        val encoders = Capturing(encoders(plan, encoder), plan.pictures == VideoPictures.REENCODED)
        val thread = HandlerThread("mj-video-export").apply { start() }
        val handler = Handler(thread.looper)
        val outcome = CompletableDeferred<Outcome>()
        var transformer: Transformer? = null
        var finished = false
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                finished = true
                outcome.complete(Outcome.Done(exportResult))
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                Log.w(TAG, "export failed: ${exportException.errorCodeName}", exportException)
                finished = true
                outcome.complete(Outcome.Failed(EditError(failure(exportException))))
            }

            override fun onFallbackApplied(composition: Composition, original: TransformationRequest, fallback: TransformationRequest) {
                if (!acceptable(plan, original, fallback)) outcome.complete(Outcome.Failed(EditError(EditFailure.UNSUPPORTED)))
            }
        }
        try {
            handler.post {
                try {
                    transformer = transformer(probed, plan, encoders, thread.looper, listener, policy)
                        .also { it.start(composition(probed, plan), file.path) }
                } catch (failure: RuntimeException) {
                    finished = true
                    outcome.complete(Outcome.Failed(EditError(EditFailure.ENCODE_FAILED)))
                }
            }
            val done = coroutineScope {
                val poll = launch {
                    val holder = ProgressHolder()
                    var last: Int? = null
                    while (true) {
                        val value = handler.call {
                            transformer?.takeIf { it.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE }?.let { holder.progress }
                        }
                        if (value != last) {
                            last = value
                            onProgress(value)
                        }
                        delay(PROGRESS_INTERVAL_MS)
                    }
                }
                try {
                    outcome.await()
                } finally {
                    poll.cancel()
                }
            }
            return when (done) {
                is Outcome.Done -> done.result.also { result ->
                    if (encoder != null) {
                        val configured = encoders.video?.averageBitrate
                        val expected = checkNotNull(plan.videoBitrate)
                        if (result.videoEncoderName != encoder.info.name || configured == null ||
                            abs(configured - expected) > max(BITRATE_TOLERANCE, expected / 100)) {
                            Log.w(TAG, "encoder ${result.videoEncoderName} at $configured, planned ${encoder.info.name} at $expected")
                            throw Refusal(EditFailure.VERIFY_FAILED)
                        }
                    }
                }
                is Outcome.Failed -> throw Refusal(done.error)
            }
        } finally {
            withContext(NonCancellable) {
                handler.call { if (!finished) transformer?.cancel() }
                thread.quitSafely()
            }
        }
    }

    private fun encoders(plan: VideoExportPlan, encoder: VideoEncoderChoice?): Codec.EncoderFactory =
        DefaultEncoderFactory.Builder(context)
            .setEnableFallback(true)
            .setEnableFormatFallback(false)
            .apply {
                encoder?.let { choice -> setVideoEncoderSelector { ImmutableList.of(choice.info) } }
                plan.videoBitrate?.let { setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(it).build()) }
            }
            .build()

    private fun transformer(probed: ProbedVideo, plan: VideoExportPlan, encoders: Codec.EncoderFactory, looper: Looper,
        listener: Transformer.Listener, policy: EditMetadataPolicy): Transformer {
        val metadata = probed.metadata
        val located = probed.facts.locationReadable
        val mp4 = InAppMp4Muxer.Factory { entries ->
            if (policy == EditMetadataPolicy.REMOVE) {
                entries.removeAll { it !is Mp4OrientationData }
                entries += Mp4TimestampData(0L, 0L)
                return@Factory
            }
            if (!located) entries.removeAll { it is Mp4LocationData }
            if (entries.none { it is Mp4TimestampData }) {
                val seconds = metadata.createdMs?.let(Mp4TimestampData::unixTimeToMp4TimeSeconds) ?: 0L
                entries += Mp4TimestampData(seconds, seconds)
            }
            val location = metadata.location
            if (location != null && entries.none { it is Mp4LocationData }) {
                entries += Mp4LocationData(location.latitude.toFloat(), location.longitude.toFloat())
            }
        }
        return Transformer.Builder(context)
            .setLooper(looper)
            .setEncoderFactory(encoders)
            .setMuxerFactory(VideoMuxers.factory(plan.format, mp4))
            .setPortraitEncodingEnabled(plan.portrait)
            .setEnsureFileStartsOnVideoFrameEnabled(plan.dropsEarlySound)
            .experimentalSetTrimOptimizationEnabled(plan.pictures == VideoPictures.JOINED)
            .setUsePlatformDiagnostics(false)
            .addListener(listener)
            .apply {
                if (fromStart(probed, plan)) setAssetLoaderFactory(VideoSources.fromStart(context))
                if (plan.videoMimeType != probed.facts.videoMimeType) setVideoMimeType(plan.videoMimeType)
                plan.audioMimeType?.let { if (it != probed.facts.audioMimeType) setAudioMimeType(it) }
            }
            .build()
    }

    private fun fromStart(probed: ProbedVideo, plan: VideoExportPlan) =
        (plan.clipStartUs > 0 || plan.clips.any { it.startUs > 0 }) && probed.facts.containerMimeType in VideoSources.SEARCHED

    private fun composition(probed: ProbedVideo, plan: VideoExportPlan): Composition {
        val ranges = plan.clips.map { it.startUs to it.endUs }.ifEmpty { listOf(plan.clipStartUs to plan.clipEndUs) }
        val items = ranges.mapIndexed { index, (startUs, endUs) ->
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionUs(startUs)
                .setAllowUnseekableMedia(!probed.seekable || fromStart(probed, plan))
                .setStartsAtKeyFrame(plan.startsAtKeyFrame)
                .apply { endUs?.let(::setEndPositionUs) }
                .build()
            edited(plan, MediaItem.Builder().setUri(probed.read).setClippingConfiguration(clipping).build(), plan.clips.getOrNull(index),
                probed.facts.durationMs * 1000)
        }
        val tracks = if (plan.audio == VideoAudioMode.REMOVED) setOf(C.TRACK_TYPE_VIDEO) else setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)
        return Composition.Builder(EditedMediaItemSequence.Builder(tracks).addItems(items).build())
            .setHdrMode(if (plan.hdr == VideoHdrMode.KEEP) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
    }

    private fun edited(plan: VideoExportPlan, item: MediaItem, clip: VideoClip?, sourceEndUs: Long): EditedMediaItem {
        val effects: List<Effect> = plan.effects.map { step ->
            when (step) {
                is VideoEffectStep.Crop -> Crop(step.left, step.right, step.bottom, step.top)
                VideoEffectStep.Mirror -> ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
                is VideoEffectStep.Rotate -> ScaleAndRotateTransformation.Builder().setRotationDegrees(step.counterClockwiseDegrees.toFloat()).build()
                is VideoEffectStep.Size -> Presentation.createForWidthAndHeight(step.width, step.height, Presentation.LAYOUT_STRETCH_TO_FIT)
            }
        }
        val placed = clip?.let {
            val lead = (it.soundUs ?: it.startUs) - it.startUs
            val length = (it.endUs ?: sourceEndUs) - it.startUs
            if (it.offsetUs == 0L) VideoPartSound(0, length - lead) else VideoPartSound(lead, length)
        }
        val audio: List<AudioProcessor> = listOfNotNull(placed) + plan.gain?.let { listOf(VolumeProcessor(it)) }.orEmpty()
        return EditedMediaItem.Builder(item)
            .setRemoveAudio(plan.audio == VideoAudioMode.REMOVED)
            .setEffects(Effects(audio, effects))
            .build()
    }

    private fun acceptable(plan: VideoExportPlan, original: TransformationRequest, fallback: TransformationRequest): Boolean {
        val hdr = if (plan.hdr == VideoHdrMode.KEEP) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
        return fallback.hdrMode == hdr &&
            (fallback.videoMimeType == null || fallback.videoMimeType == plan.videoMimeType) &&
            (fallback.audioMimeType == null || fallback.audioMimeType == plan.audioMimeType) &&
            (fallback.outputHeight == original.outputHeight || fallback.outputHeight == plan.width || fallback.outputHeight == plan.height)
    }

    private fun failure(exception: ExportException): EditFailure = when (exception.errorCode) {
        ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED, ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> EditFailure.UNSUPPORTED
        in IO_ERRORS -> EditFailure.UNREADABLE
        else -> if (staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else EditFailure.ENCODE_FAILED
    }

    private suspend fun <T> Handler.call(block: () -> T): T = suspendCancellableCoroutine { continuation ->
        if (!post { continuation.resume(block()) }) continuation.cancel()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private inline fun <T> phase(failure: EditFailure, block: () -> T): T = try {
        block()
    } catch (refusal: Refusal) {
        throw refusal
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        throw Refusal(EditFailure.NO_MEMORY)
    } catch (_: IOException) {
        throw Refusal(failure)
    } catch (_: RuntimeException) {
        throw Refusal(failure)
    }

    private inline fun <T> guarded(failure: EditFailure, block: () -> T): Either<EditError, T> = try {
        phase(failure, block).right()
    } catch (refusal: Refusal) {
        refusal.error.left()
    }

    private companion object {
        const val TAG = "VideoEditCore"
        const val BITRATE_TOLERANCE = 1_000
        const val STAGING = "video-edit-staging"
        const val SPACE_MARGIN = 8L shl 20
        const val PROGRESS_INTERVAL_MS = 250L
        val IO_ERRORS = 2000..2999
    }
}
