package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.library.db.PublishedProjection
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProjectionCompatibilityTest {
    private val checkpoint = VolumeCheckpointEntity("primary", "opaque", 7, true, ReconcileState.READY, 1)
    private val projection = PublishedProjection(
        scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
        accessEpoch = 1,
        presentationRevision = 3,
        checkpoints = listOf(checkpoint),
        itemCount = 10,
        albumMetadataReady = true,
    )
    private val volumes = setOf("primary")
    private val fence = SnapshotFence(mapOf("primary" to VolumeFence("opaque", 7)))

    @Test
    fun unchangedAndAdvancingGenerationsAreCompatible() {
        assertTrue(projection.compatibleWith(fence, volumes))
        assertTrue(projection.compatibleWith(SnapshotFence(mapOf("primary" to VolumeFence("opaque", 8))), volumes))
    }

    @Test
    fun recycledOrRegressedIdentityIsNotCompatible() {
        assertFalse(projection.compatibleWith(SnapshotFence(mapOf("primary" to VolumeFence("other", 7))), volumes))
        assertFalse(projection.compatibleWith(SnapshotFence(mapOf("primary" to VolumeFence("opaque", 6))), volumes))
        assertFalse(projection.copy(checkpoints = listOf(checkpoint.copy(opaqueVersion = ""))).compatibleWith(fence, volumes))
    }

    @Test
    fun unknownRemountedAndOtherEpochCheckpointsAreNotCompatible() {
        for (invalid in listOf(
            checkpoint.copy(mounted = false),
            checkpoint.copy(committedAccessEpoch = 2),
            checkpoint.copy(reconcileState = ReconcileState.UNKNOWN),
            checkpoint.copy(durableGeneration = -1),
        )) {
            assertFalse(projection.copy(checkpoints = listOf(invalid)).compatibleWith(fence, volumes))
        }
        assertFalse(projection.copy(checkpoints = emptyList()).compatibleWith(fence, volumes))
    }

    @Test
    fun selectedAccessAndAlbumBackfillAreNotCompatible() {
        assertFalse(projection.copy(albumMetadataReady = false).compatibleWith(fence, volumes))
        assertFalse(projection.copy(scope = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.FULL)).compatibleWith(fence, volumes))
    }

    @Test
    fun everyMountedVolumeRequiresAFenceAndCheckpoint() {
        assertFalse(projection.compatibleWith(fence, volumes + "new"))
        assertFalse(projection.compatibleWith(SnapshotFence(emptyMap()), volumes))
        val newFence = SnapshotFence(fence.volumes + ("new" to VolumeFence("new", 1)))
        assertFalse(projection.compatibleWith(newFence, volumes + "new"))
    }

    @Test
    fun detachedCheckpointsDoNotBlockReuseOfRemainingVolumes() {
        val detached = checkpoint.copy(volumeName = "detached", mounted = false)
        assertTrue(projection.copy(checkpoints = listOf(checkpoint, detached)).compatibleWith(fence, volumes))
    }
}
