package com.mudlej.mjgallery.media

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ViewerMediaBindings {
    @Binds abstract fun previews(images: ViewerImages): PreviewLoader
    @Binds abstract fun stills(images: ViewerImages): StillZoomRenderer
    @Binds abstract fun video(factory: ViewerVideoFactory): VideoSessionEngineFactory
    @Binds abstract fun animated(factory: ViewerGifFactory): AnimatedMediaEngineFactory
}
