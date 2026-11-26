package com.mudlej.mjgallery.feature.editor

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.WEBP_MIME_TYPE
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditorEligibilityTest {
    private class Engine(private val animatedIds: Set<Long>, private val refusedIds: Set<Long>) : AnimatedEditEngine {
        val opensAsked = mutableListOf<Long>()
        val probes = mutableListOf<Long>()

        private fun id(subject: EditSubject) = (subject as EditSubject.Library).tile.key.mediaStoreId

        override fun supports(mimeType: String) = mimeType == GIF_MIME_TYPE || mimeType == WEBP_MIME_TYPE

        override suspend fun opens(subject: EditSubject): Boolean {
            opensAsked += id(subject)
            return subject.mimeType == GIF_MIME_TYPE || id(subject) in animatedIds
        }

        override suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource> {
            probes += id(subject)
            return if (id(subject) in refusedIds) AnimatedFailure.TOO_LARGE.left()
            else AnimatedSource(4, 4, 3, 300, subject.mimeType).right()
        }

        override suspend fun open(subject: EditSubject): Either<AnimatedFailure, AnimatedEditSession> = AnimatedFailure.UNSUPPORTED.left()
        override suspend fun warnings(subject: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>> = emptySet<EditWarning>().right()
        override suspend fun export(subject: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> =
            EditError(EditFailure.UNSUPPORTED).left()
        override suspend fun discard(staged: StagedEdit) = Unit
    }

    @Test
    fun `an animated WebP opens the trim editor and a still one the photo editor`() = runTest {
        val engine = Engine(animatedIds = setOf(2, 3), refusedIds = setOf(3))
        val eligibility = EditorEligibility(engine)
        val still = tile(1, WEBP_MIME_TYPE)
        val animated = tile(2, WEBP_MIME_TYPE)
        val tooLarge = tile(3, WEBP_MIME_TYPE)
        assertFalse(eligibility.animatedEditor(still))
        assertTrue(eligibility.canEdit(still))
        assertTrue(eligibility.animatedEditor(animated))
        assertTrue(eligibility.canEdit(animated))
        assertTrue(eligibility.animatedEditor(tooLarge))
        assertFalse(eligibility.canEdit(tooLarge))
        assertEquals(listOf(2L, 3L), engine.probes)
    }

    @Test
    fun `answers are remembered per version and a GIF is decided by its type`() = runTest {
        val engine = Engine(animatedIds = setOf(5), refusedIds = emptySet())
        val eligibility = EditorEligibility(engine)
        val webp = tile(5, WEBP_MIME_TYPE)
        repeat(3) { assertTrue(eligibility.canEdit(webp)) }
        assertEquals(listOf(5L), engine.opensAsked)
        assertEquals(listOf(5L), engine.probes)
        assertTrue(eligibility.canEdit(webp.copy(generationModified = webp.generationModified + 1)))
        assertEquals(listOf(5L, 5L), engine.opensAsked)
        assertTrue(eligibility.canEdit(tile(6, GIF_MIME_TYPE)))
        assertFalse(eligibility.animatedEditor(tile(7, "image/jpeg")))
        assertTrue(eligibility.canEdit(tile(7, "image/jpeg")))
        assertFalse(eligibility.canEdit(tile(8, "image/bmp")))
        assertFalse(eligibility.animatedEditor(tile(9, WEBP_MIME_TYPE, MediaKind.VIDEO)))
    }
}
