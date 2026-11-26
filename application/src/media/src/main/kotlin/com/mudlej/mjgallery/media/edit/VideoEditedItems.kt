package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects

@OptIn(UnstableApi::class)
internal data class ConstantSpeed(val speed: Float) : SpeedProvider {
    override fun getSpeed(timeUs: Long): Float = speed

    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
}

@OptIn(UnstableApi::class, ExperimentalApi::class)
internal object VideoEditedItems {
    fun edited(plan: VideoExportPlan, item: MediaItem, clip: VideoClip?, sourceEndUs: Long): EditedMediaItem {
        val effects: List<Effect> = buildList {
            if (plan.frameStep > 1) add(FrameDropEffect.createSimpleFrameDropEffect(plan.frameStep.toFloat(), 1f))
            plan.effects.forEach { step ->
                add(when (step) {
                    is VideoEffectStep.Crop -> Crop(step.left, step.right, step.bottom, step.top)
                    VideoEffectStep.Mirror -> ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
                    is VideoEffectStep.Rotate ->
                        ScaleAndRotateTransformation.Builder().setRotationDegrees(step.counterClockwiseDegrees.toFloat()).build()
                    is VideoEffectStep.Size -> Presentation.createForWidthAndHeight(step.width, step.height, Presentation.LAYOUT_STRETCH_TO_FIT)
                    is VideoEffectStep.Tone -> VideoToneTable.effect(step.tone)
                })
            }
        }
        val placed = clip?.let {
            val lead = plan.outputUs((it.soundUs ?: it.startUs) - it.startUs)
            val length = plan.outputUs((it.endUs ?: sourceEndUs) - it.startUs)
            if (it.offsetUs == 0L) VideoPartSound(0, length - lead) else VideoPartSound(lead, length)
        }
        val audio: List<AudioProcessor> = listOfNotNull(placed) + plan.gain?.let { listOf(VolumeProcessor(it)) }.orEmpty()
        return EditedMediaItem.Builder(item)
            .setRemoveAudio(plan.audio == VideoAudioMode.REMOVED)
            .setEffects(Effects(audio, effects))
            .apply {
                if (plan.speed != VideoSpeed.NORMAL) setSpeed(SpeedParameters(ConstantSpeed(plan.speed.factor.toFloat()), true))
            }
            .build()
    }
}
