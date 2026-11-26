package com.mudlej.mjgallery.media.edit

import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
import android.os.Build
import android.util.Size
import androidx.annotation.OptIn
import androidx.media3.common.ColorInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EncoderUtil
import kotlin.math.max
import kotlin.math.min

internal class VideoEncoderChoice(val info: MediaCodecInfo, val bitrates: IntRange, val frameRate: Double = Double.MAX_VALUE)

@OptIn(UnstableApi::class)
internal object VideoEncoders {
    fun choose(mimeType: String, width: Int, height: Int, hdr: ColorInfo?, portrait: Boolean = false): VideoEncoderChoice? {
        val size = if (portrait) Size(width, height) else Size(max(width, height), min(width, height))
        val all = EncoderUtil.getSupportedEncoders(mimeType)
        val ordered = all.filter { EncoderUtil.isHardwareAccelerated(it, mimeType) } + all.filterNot { EncoderUtil.isHardwareAccelerated(it, mimeType) }
        val info = ordered.firstOrNull { encoder ->
            (hdr == null || (Build.VERSION.SDK_INT >= 33 && EncoderUtil.isHdrEditingSupported(encoder, mimeType, hdr))) &&
                EncoderUtil.getSupportedResolution(encoder, mimeType, size.width, size.height) == size &&
                EncoderUtil.isBitrateModeSupported(encoder, mimeType, BITRATE_MODE_VBR)
        } ?: return null
        val range = EncoderUtil.getSupportedBitrateRange(info, mimeType)
        return VideoEncoderChoice(info, range.lower..range.upper, frameRate(info, mimeType, size))
    }

    private fun frameRate(info: MediaCodecInfo, mimeType: String, size: Size): Double {
        val video = runCatching { info.getCapabilitiesForType(mimeType).videoCapabilities }.getOrNull() ?: return Double.MAX_VALUE
        return runCatching { video.getSupportedFrameRatesFor(size.width, size.height).upper }.getOrNull()
            ?: video.supportedFrameRates.upper.toDouble()
    }
}
