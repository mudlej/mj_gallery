package com.mudlej.mjgallery.media

import coil3.Canvas
import coil3.Image
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PreviewPresentationStateTest {
    @Test
    fun `lifecycle stop retains success while start reacquires without blanking`() {
        val identity = identity(1)
        val success = PreviewLoadOutcome.Success(TEST_IMAGE)
        val loaded = PreviewPresentationState(identity).completed(identity, success)

        val stopped = loaded.ownershipStopped()

        assertEquals(success, stopped.outcome)
    }

    @Test
    fun `lifecycle stop clears transient failure`() {
        val identity = identity(1)
        val failed = PreviewPresentationState(identity).completed(identity, PreviewLoadOutcome.Error)

        val stopped = failed.ownershipStopped()

        assertNull(stopped.outcome)
    }

    @Test
    fun `identity replacement starts empty and rejects stale completion`() {
        val oldIdentity = identity(1)
        val newIdentity = identity(2)
        val retainedOld = PreviewPresentationState(oldIdentity)
            .completed(oldIdentity, PreviewLoadOutcome.Success(TEST_IMAGE))
            .ownershipStopped()

        val replacement = PreviewPresentationState(newIdentity)
            .completed(oldIdentity, requireNotNull(retainedOld.outcome))

        assertNull(replacement.outcome)
    }

    private fun identity(id: Long) = PreviewSource(
        key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        generationModified = 7,
        sourceSize = 1_024,
        actualEdgePx = 112,
    ).identity

    private companion object {
        val TEST_IMAGE = object : Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: Canvas) = Unit
        }
    }
}
