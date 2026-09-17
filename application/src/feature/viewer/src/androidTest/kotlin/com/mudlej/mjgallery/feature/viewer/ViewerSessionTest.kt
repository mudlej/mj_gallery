package com.mudlej.mjgallery.feature.viewer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionSurface
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerSessionTest {
    @Test fun requestRoundTripsAndRejectsUnknownVersion() {
        val request = MediaViewingRequest(MediaCollection(MediaCollectionSurface.FOLDER,
            AlbumId("external_primary", "Pictures/صور/")), item(1))
        val bundle = request.toViewerBundle()
        assertEquals(request, bundle.viewerRequest())
        bundle.putInt("version", 99)
        assertNull(bundle.viewerRequest())
    }

    @Test fun insertionKeepsTheKeyRemovalStaysUnavailableAndRestorationUsesTheSettledItem() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val first = item(2)
        val next = item(1)
        val inserted = item(3)
        val request = MediaViewingRequest(MediaCollection(MediaCollectionSurface.TIMELINE), first)
        val windows = MutableStateFlow(mapOf(
            first.key to ViewerWindow(emptyList(), first, listOf(next), 0, 2, 1),
            next.key to ViewerWindow(listOf(first), next, emptyList(), 1, 2, 1),
        ))
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                windows.map { checkNotNull(it[anchor.key]).right() }
        }
        val saved = SavedStateHandle()
        val owner = ViewModelStore()
        lateinit var model: ViewerViewModel
        instrumentation.runOnMainSync {
            model = ViewerViewModel(saved, reader,
                VideoSessionEngineFactory { error("Still session must not create video") },
                AnimatedMediaEngineFactory { error("Still session must not create animation") })
            owner.put("viewer", model)
            model.open(request)
        }
        try {
            instrumentation.waitForIdleSync()
            assertEquals(first.key, model.state.value.request!!.item.key)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), first, listOf(next), 1, 3, 2))
            instrumentation.waitForIdleSync()
            assertEquals(first.key, model.state.value.request!!.item.key)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), null, listOf(next), 1, 2, 3))
            instrumentation.waitForIdleSync()
            assertFalse(model.state.value.pages.single { it.media.key == first.key }.available)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), first, listOf(next), 1, 3, 4))
            instrumentation.waitForIdleSync()
            assertFalse("An unavailable page stays pinned until paging away", model.state.value.pages.single { it.media.key == first.key }.available)
            instrumentation.runOnMainSync { model.select(next.key) }
            instrumentation.waitForIdleSync()
            assertEquals(next.key, model.state.value.request!!.item.key)
            assertEquals(next.key, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item.key)
            instrumentation.runOnMainSync {
                owner.clear()
                model = ViewerViewModel(saved, reader,
                    VideoSessionEngineFactory { error("Restored still session must not create video") },
                    AnimatedMediaEngineFactory { error("Restored still session must not create animation") })
                owner.put("restored", model)
                model.open(request)
            }
            instrumentation.waitForIdleSync()
            assertEquals(next.key, model.state.value.request!!.item.key)
        } finally { instrumentation.runOnMainSync { owner.clear() } }
    }

    private fun item(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 20, 30, 0, id * 1000, id, 1, 100)
}
