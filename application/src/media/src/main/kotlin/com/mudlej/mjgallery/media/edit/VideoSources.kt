package com.mudlej.mjgallery.media.edit

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.Clock
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.ts.PsExtractor
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory

@OptIn(UnstableApi::class, ExperimentalApi::class)
internal object VideoSources {
    val SEARCHED = setOf(VideoExtraction.MP2T, VideoExtraction.MP2P)

    fun fromStart(context: Context): AssetLoader.Factory {
        val extractors = ExtractorsFactory { VideoExtraction.extractors().map(::FromStart).toTypedArray() }
        val sources = DefaultMediaSourceFactory(context, extractors).setEnableClippingInMediaPeriod(true)
        return DefaultAssetLoaderFactory(context, DefaultDecoderFactory.Builder(context).build(), Clock.DEFAULT, sources,
            DataSourceBitmapLoader(context))
    }

    private class FromStart(extractor: Extractor) : ForwardingExtractor(extractor) {
        override fun init(output: ExtractorOutput) {
            val searched = underlyingImplementation is TsExtractor || underlyingImplementation is PsExtractor
            super.init(if (!searched) output else object : ForwardingExtractorOutput(output) {
                override fun seekMap(seekMap: SeekMap) = super.seekMap(SeekMap.Unseekable(seekMap.durationUs))
            })
        }
    }
}
