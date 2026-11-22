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

@OptIn(UnstableApi::class)
internal class VideoEditCore(private val context: Context) {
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

    suspend fun open(uri: Uri, original: Uri?): Either<EditError, VideoEditSession> = probe(uri, original).map { probed ->
        withContext(Dispatchers.Main.immediate) { VideoPreviewSession(context, probed.read, probed.source) }
    }

    suspend fun warnings(uri: Uri, original: Uri?, recipe: EditRecipe): Either<EditError, Set<EditWarning>> =
        probe(uri, original).flatMap { VideoExportPlanner.plan(it.facts, recipe) }.map { it.warnings }

    suspend fun export(uri: Uri, original: Uri?, recipe: EditRecipe, onProgress: (Int?) -> Unit = {},
        policy: EditMetadataPolicy = EditMetadataPolicy.KEEP,
        recheck: suspend () -> EditError? = { null }): Either<EditError, StagedEdit> = exports.withLock {
        recheck()?.let { return@withLock it.left() }
        var target: File? = null
        var kept = false
        try {
            guarded(EditFailure.UNREADABLE) {
                val probed = withContext(Dispatchers.IO) { VideoSourceProbe.probe(context, uri, original) }
                val planned = VideoExportPlanner.plan(probed.facts, recipe).getOrElse { throw Refusal(it) }
                if (planned.isIdentity) throw Refusal(EditFailure.UNSUPPORTED)
                val encoder = if (planned.transcodeVideo) {
                    VideoEncoders.choose(planned.videoMimeType, planned.width, planned.height,
                        probed.hdrColor.takeIf { planned.hdr == VideoHdrMode.KEEP }) ?: throw Refusal(EditFailure.UNSUPPORTED)
                } else null
                val plan = encoder?.let { VideoExportPlanner.forEncoder(planned, it.bitrates) } ?: planned
                val file = withContext(Dispatchers.IO) {
                    val usable = staging.usableSpace
                    if (plan.stagingBytes > usable) throw Refusal(EditError(EditFailure.NO_SPACE, plan.stagingBytes, usable))
                    File(staging, "edit-${UUID.randomUUID()}.$VIDEO_OUTPUT_EXTENSION")
                }
                target = file
                onProgress(null)
                val result = transform(probed, plan, encoder, file, onProgress, policy)
                val sha = withContext(Dispatchers.IO) {
                    phase(EditFailure.VERIFY_FAILED) {
                        VideoExportVerifier.verify(file, probed, plan, result, policy)
                        sha256(file)
                    }
                }
                recheck()?.let { throw Refusal(it) }
                kept = true
                StagedEdit(file, VIDEO_OUTPUT_MIME_TYPE, VIDEO_OUTPUT_EXTENSION, plan.width, plan.height, file.length(), sha, policy)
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

    private class Capturing(private val delegate: Codec.EncoderFactory) : Codec.EncoderFactory by delegate {
        @Volatile var video: Format? = null

        override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec =
            delegate.createForVideoEncoding(format, logSessionId).also { video = it.configurationFormat }
    }

    private suspend fun transform(probed: ProbedVideo, plan: VideoExportPlan, encoder: VideoEncoderChoice?, file: File,
        onProgress: (Int?) -> Unit, policy: EditMetadataPolicy): ExportResult {
        val encoders = Capturing(encoders(plan, encoder))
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
        val muxer = InAppMp4Muxer.Factory { entries ->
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
            .setMuxerFactory(muxer)
            .setUsePlatformDiagnostics(false)
            .addListener(listener)
            .apply {
                if (plan.videoMimeType != probed.facts.videoMimeType) setVideoMimeType(plan.videoMimeType)
                plan.audioMimeType?.let { if (it != probed.facts.audioMimeType) setAudioMimeType(it) }
            }
            .build()
    }

    private fun composition(probed: ProbedVideo, plan: VideoExportPlan): Composition {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionUs(plan.clipStartUs)
            .apply { plan.clipEndUs?.let(::setEndPositionUs) }
            .build()
        val item = MediaItem.Builder().setUri(probed.read).setClippingConfiguration(clipping).build()
        val effects: List<Effect> = plan.effects.map { step ->
            when (step) {
                is VideoEffectStep.Crop -> Crop(step.left, step.right, step.bottom, step.top)
                VideoEffectStep.Mirror -> ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
                is VideoEffectStep.Rotate -> ScaleAndRotateTransformation.Builder().setRotationDegrees(step.counterClockwiseDegrees.toFloat()).build()
                is VideoEffectStep.Size -> Presentation.createForWidthAndHeight(step.width, step.height, Presentation.LAYOUT_STRETCH_TO_FIT)
            }
        }
        val audio: List<AudioProcessor> = plan.gain?.let { listOf(VolumeProcessor(it)) }.orEmpty()
        val edited = EditedMediaItem.Builder(item)
            .setRemoveAudio(plan.audio == VideoAudioMode.REMOVED)
            .setEffects(Effects(audio, effects))
            .build()
        val tracks = if (plan.audio == VideoAudioMode.REMOVED) setOf(C.TRACK_TYPE_VIDEO) else setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)
        return Composition.Builder(EditedMediaItemSequence.Builder(tracks).addItem(edited).build())
            .setHdrMode(if (plan.hdr == VideoHdrMode.KEEP) Composition.HDR_MODE_KEEP_HDR else Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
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
