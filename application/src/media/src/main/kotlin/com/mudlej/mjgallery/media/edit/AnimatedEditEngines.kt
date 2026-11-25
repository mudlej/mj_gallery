package com.mudlej.mjgallery.media.edit

import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.gif.AndroidGifEditEngine
import com.mudlej.mjgallery.media.edit.webp.AndroidWebpEditEngine
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class AnimatedEditEngines @Inject constructor(
    private val gif: AndroidGifEditEngine,
    private val webp: AndroidWebpEditEngine,
) : AnimatedEditEngine {
    private fun of(mimeType: String): AnimatedEditEngine? = when {
        gif.supports(mimeType) -> gif
        webp.supports(mimeType) -> webp
        else -> null
    }

    override fun supports(mimeType: String): Boolean = of(mimeType) != null

    override suspend fun opens(subject: EditSubject): Boolean = of(subject.mimeType)?.opens(subject) == true

    override suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource> =
        of(subject.mimeType)?.probe(subject) ?: AnimatedFailure.UNSUPPORTED.left()

    override suspend fun open(subject: EditSubject): Either<AnimatedFailure, AnimatedEditSession> =
        of(subject.mimeType)?.open(subject) ?: AnimatedFailure.UNSUPPORTED.left()

    override suspend fun warnings(subject: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>> =
        of(subject.mimeType)?.warnings(subject, kept) ?: EditError(EditFailure.UNSUPPORTED).left()

    override suspend fun export(subject: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> =
        of(subject.mimeType)?.export(subject, kept, metadata) ?: EditError(EditFailure.UNSUPPORTED).left()

    override suspend fun discard(staged: StagedEdit) {
        of(staged.mimeType)?.discard(staged)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AnimatedEditModule {
    @Binds abstract fun bindAnimatedEditEngine(engines: AnimatedEditEngines): AnimatedEditEngine
}
