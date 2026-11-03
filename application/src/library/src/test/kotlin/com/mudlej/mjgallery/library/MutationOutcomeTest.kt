package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.MutationItemEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MutationOutcomeTest {
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val selected = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.FULL)
    private val expected = MutationItemEntity("op", 0, 0, "external_primary", "IMAGE", 1, "uri", "name",
        "v1", 1, "FULL", "FULL", 10, 1, 50, false, 5, "UNRESOLVED", "PROVIDER_UNAVAILABLE", null)
    private val row = StagedMedia("external_primary", MediaKind.IMAGE, 1, displayName = "name", mimeType = "image/jpeg",
        width = 20, height = 20, durationMillis = 0, timelineInstant = 5_000, dateAdded = 5,
        generationModified = 12, size = 50, generationAdded = 1)

    @Test fun `absent delete needs full authority but missing restore is never success`() {
        assertEquals("CHANGED", classifyMutation(MutationAction.PERMANENT_DELETE, expected, null, full).status)
        assertEquals("UNRESOLVED", classifyMutation(MutationAction.PERMANENT_DELETE, expected, null, selected).status)
        assertEquals("ITEM_MISSING", classifyMutation(MutationAction.RESTORE, expected, null, full).reason)
    }

    @Test fun `actual postcondition wins over callback and mutation generation may advance`() {
        assertEquals("CHANGED", classifyMutation(MutationAction.TRASH, expected, row.copy(isTrashed = true), full).status)
        assertEquals("UNCHANGED", classifyMutation(MutationAction.TRASH, expected, row, full).status)
        assertEquals("CHANGED", classifyMutation(MutationAction.RESTORE, expected.copy(expectedTrashed = true), row, full).status)
        assertEquals("UNCHANGED", classifyMutation(MutationAction.PERMANENT_DELETE, expected, row, full).status)
    }

    @Test fun `a replacement row cannot establish success but a metadata or size update of the same item can`() {
        for (replacement in listOf(row.copy(generationAdded = 2), row.copy(dateAdded = 6))) {
            val outcome = classifyMutation(MutationAction.TRASH, expected, replacement.copy(isTrashed = true), full)
            assertEquals("UNCHANGED", outcome.status)
            assertEquals("SOURCE_CHANGED", outcome.reason)
        }
        assertEquals("CHANGED", classifyMutation(MutationAction.TRASH, expected,
            row.copy(size = 51, generationModified = row.generationModified + 3, isTrashed = true), full).status)
    }

    @Test fun `pending postcondition is not restored membership`() {
        assertEquals("UNCHANGED", classifyMutation(MutationAction.RESTORE, expected, row.copy(isPending = true), full).status)
    }

    @Test fun `review identity ignores metadata but preserves identity authority path and state`() {
        val source = MutationSource(key("external_primary", 1), row, "v1", 1, "FULL", "FULL")
        assertTrue(source.sameIdentity(source.copy(row = row.copy(generationModified = 20, size = 100,
            displayName = "updated", width = 30, height = 40, timelineInstant = 6_000))))
        for (changed in listOf(
            source.copy(key = key("card", 1)), source.copy(version = "v2"), source.copy(accessEpoch = 2),
            source.copy(imageGrant = "SELECTED"), source.copy(videoGrant = "DENIED"),
            source.copy(row = row.copy(dateAdded = 6)), source.copy(row = row.copy(generationAdded = 2)),
            source.copy(row = row.copy(relativePath = "Pictures/")), source.copy(row = row.copy(isTrashed = true)),
        )) assertFalse(source.sameIdentity(changed), changed.toString())
    }

    @Test fun `consent matches the persisted path while allowing metadata updates`() {
        val source = MutationSource(key("external_primary", 1), row, "v1", 1, "FULL", "FULL")
        assertTrue(expected.matches(source))
        assertFalse(expected.matches(source.copy(row = row.copy(relativePath = "Pictures/"))))
        assertTrue(expected.copy(relativePath = "Pictures/").matches(source.copy(row = row.copy(relativePath = "Pictures/"))))
    }

    @Test fun `consent partition never mixes volumes or exceeds platform limit`() {
        val keys = (1L..4_001L).map { key("external_primary", it) } + listOf(key("card", 1))
        val batches = mutationBatches(keys)
        assertEquals(listOf(1, 2_000, 2_000, 1), batches.map { it.size })
        assertEquals(keys.toSet(), batches.flatten().toSet())
        assertTrue(batches.all { it.map { key -> key.volumeName }.distinct().size == 1 })
    }

    @Test fun `unresolved stays distinct from known partial and unchanged outcomes`() {
        val changed = MutationItemResult(key("external_primary", 1), "", MutationItemStatus.CHANGED, MutationReason.NONE)
        val unchanged = changed.copy(key = key("external_primary", 2), status = MutationItemStatus.UNCHANGED)
        assertEquals(MutationPhase.COMPLETE, mutationPhase(listOf(changed)))
        assertEquals(MutationPhase.PARTIAL, mutationPhase(listOf(changed, unchanged)))
        assertEquals(MutationPhase.UNRESOLVED, mutationPhase(listOf(changed, unchanged.copy(status = MutationItemStatus.UNRESOLVED))))
    }

    private fun key(volume: String, id: Long) = checkNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())
}
