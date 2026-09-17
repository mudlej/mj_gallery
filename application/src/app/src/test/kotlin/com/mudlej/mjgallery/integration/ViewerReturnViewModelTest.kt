package com.mudlej.mjgallery.integration

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerReturnViewModelTest {
    @Test fun `delivered result restores only descriptor and identity until a matching terminal receipt`() {
        val saved = SavedStateHandle()
        val original = ViewerReturnViewModel(saved)
        original.delivered(result())
        val request = requireNotNull(original.state.value?.pending)
        val restored = ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(request, restored.state.value?.pending)
        assertFalse(restored.acknowledge(ViewerReturnReceipt("stale", ViewerReturnOutcome.PLACED)))
        assertEquals(request, restored.state.value?.pending)
        assertTrue(restored.acknowledge(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED)))
        assertFalse(restored.acknowledge(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED)))
        assertNull(restored.state.value?.pending)
        assertEquals(ViewerReturnOutcome.PLACED, restored.state.value?.outcome)
    }

    @Test fun `two delivered results supersede even with an unchanged key and old receipts cannot release newer work`() {
        val saved = SavedStateHandle()
        val model = ViewerReturnViewModel(saved)
        model.delivered(result())
        val first = requireNotNull(model.state.value?.pending)
        model.delivered(result())
        val second = requireNotNull(model.state.value?.pending)
        assertNotEquals(first.id, second.id)
        assertFalse(model.acknowledge(ViewerReturnReceipt(first.id, ViewerReturnOutcome.TERMINAL_FALLBACK)))
        assertEquals(second, model.state.value?.pending)
        model.cancel()
        assertEquals(ViewerReturnOutcome.CANCELLED, model.state.value?.outcome)
        assertNull(ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })).state.value)
    }

    @Test fun `route matching rejects another directory root and surface`() {
        val model = ViewerReturnViewModel(SavedStateHandle())
        for (surface in MediaCollectionSurface.entries) {
            model.delivered(result(surface))
            val request = requireNotNull(model.state.value?.pending)
            val route = when (surface) {
                MediaCollectionSurface.TIMELINE -> RootKey(RootDestination.TIMELINE)
                MediaCollectionSurface.ALBUM -> AlbumKey(ALBUM)
                MediaCollectionSurface.FOLDER -> FolderKey(FolderId(ALBUM.volumeName, ALBUM.relativePath))
            }
            assertTrue(request.matches(route))
            assertFalse(request.matches(SettingsKey))
            assertFalse(request.matches(FolderKey(FolderId("other", "Pictures/Test/"))))
        }
    }

    private fun result(surface: MediaCollectionSurface = MediaCollectionSurface.TIMELINE) = MediaViewingRequest(
        MediaCollection(surface, ALBUM.takeUnless { surface == MediaCollectionSurface.TIMELINE }),
        MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()),
            "not-persisted.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 100),
    )

    private companion object { val ALBUM = AlbumId("external_primary", "Pictures/Test/") }
}
