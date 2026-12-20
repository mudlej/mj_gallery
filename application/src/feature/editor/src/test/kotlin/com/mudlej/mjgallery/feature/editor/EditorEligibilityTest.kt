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
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditorEligibilityTest {
    private class Engine(private val animatedIds: Set<Long>, private val refusedIds: Set<Long>) : AnimatedEditEngine {
        val opensAsked = mutableListOf<Long>()
        val probes = mutableListOf<Long>()
        val opensFailures = mutableMapOf<Long, Throwable>()
        val probeFailures = mutableMapOf<Long, AnimatedFailure>()

        private fun mediaId(subject: EditSubject) = (subject as EditSubject.Library).tile.key.mediaStoreId

        override fun supports(mimeType: String) = mimeType == GIF_MIME_TYPE || mimeType == WEBP_MIME_TYPE

        override suspend fun opens(subject: EditSubject): Boolean {
            val id = mediaId(subject)
            opensAsked += id
            opensFailures.remove(id)?.let { throw it }
            return subject.mimeType == GIF_MIME_TYPE || id in animatedIds
        }

        override suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource> {
            val id = mediaId(subject)
            probes += id
            probeFailures.remove(id)?.let { return it.left() }
            return if (id in refusedIds) AnimatedFailure.TOO_LARGE.left()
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
    fun `transient animation checks are not remembered`() = runTest {
        val engine = Engine(animatedIds = setOf(2, 3, 4, 5), refusedIds = emptySet())
        val eligibility = EditorEligibility(engine)
        engine.opensFailures[2] = IOException("gone")
        assertFalse(eligibility.animatedEditor(tile(2, WEBP_MIME_TYPE)))
        assertTrue(eligibility.animatedEditor(tile(2, WEBP_MIME_TYPE)))
        assertEquals(listOf(2L, 2L), engine.opensAsked)
        engine.opensFailures[3] = SecurityException("denied")
        assertFalse(eligibility.animatedEditor(tile(3, WEBP_MIME_TYPE)))
        assertTrue(eligibility.animatedEditor(tile(3, WEBP_MIME_TYPE)))
        assertEquals(listOf(2L, 2L, 3L, 3L), engine.opensAsked)
        engine.probeFailures[4] = AnimatedFailure.NO_MEMORY
        assertFalse(eligibility.canEdit(tile(4, WEBP_MIME_TYPE)))
        assertTrue(eligibility.canEdit(tile(4, WEBP_MIME_TYPE)))
        engine.probeFailures[5] = AnimatedFailure.UNREADABLE
        assertFalse(eligibility.canEdit(tile(5, WEBP_MIME_TYPE)))
        assertTrue(eligibility.canEdit(tile(5, WEBP_MIME_TYPE)))
        assertEquals(listOf(4L, 4L, 5L, 5L), engine.probes)
    }

    @Test
    fun `answers are keyed by size and bounded`() = runTest {
        val engine = Engine(animatedIds = (1L..80L).toSet(), refusedIds = emptySet())
        val eligibility = EditorEligibility(engine)
        val item = tile(1, WEBP_MIME_TYPE)
        assertTrue(eligibility.canEdit(item))
        assertTrue(eligibility.canEdit(item.copy(size = item.size + 1)))
        assertEquals(listOf(1L, 1L), engine.opensAsked)
        (10L..74L).forEach { assertTrue(eligibility.canEdit(tile(it, WEBP_MIME_TYPE))) }
        assertTrue(eligibility.canEdit(tile(1, WEBP_MIME_TYPE)))
        assertEquals(3, engine.opensAsked.count { it == 1L })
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
