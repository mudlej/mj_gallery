package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
internal class PreviewAudioChain(val volume: VolumeProcessor) : AudioProcessorChain {
    val speed = SonicAudioProcessor()
    private val processors = arrayOf<AudioProcessor>(speed, volume)

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        speed.setSpeed(playbackParameters.speed)
        speed.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = false

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (speed.isActive) speed.getMediaDuration(playoutDuration) else playoutDuration

    override fun getSkippedOutputFrameCount() = 0L
}
