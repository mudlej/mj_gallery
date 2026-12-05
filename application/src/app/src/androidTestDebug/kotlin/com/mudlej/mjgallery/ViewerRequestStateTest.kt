package com.mudlej.mjgallery

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.feature.viewer.toViewerBundle
import com.mudlej.mjgallery.feature.viewer.viewerRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerRequestStateTest {
    private val tile = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 4).getOrNull()!!, "IMG_4.jpg", "image/jpeg",
        10, 10, 0, 4_000, 4, 1, 99)

    @Test fun everyOrderSurvivesTheBundleAndOlderVersionsReadAsDateTaken() {
        for (field in MediaSortField.entries) for (direction in TimelineDirection.entries) {
            val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Album(AlbumId("external_primary", "DCIM/")),
                direction, field), tile)
            assertEquals(request, request.toViewerBundle().viewerRequest())
        }
        val older = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), tile).toViewerBundle().apply {
            putInt("version", 3)
            putString("field", MediaSortField.SIZE.name)
        }
        assertEquals(MediaSortField.DATE_TAKEN, older.viewerRequest()?.collection?.field)
        val unknown = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), tile).toViewerBundle().apply {
            putString("field", "COLOR")
        }
        assertNull(unknown.viewerRequest())
    }

    @Test fun aLockedCollectionSurvivesTheBundle() {
        val locked = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Locked), tile)
        assertEquals(locked, locked.toViewerBundle().viewerRequest())
    }

    @Test fun aSearchKeepsItsQueryAndOlderVersionsStillDecode() {
        val search = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Search("Été ٢٠٢٣ %_")), tile)
        val bundle = search.toViewerBundle()
        assertEquals(6, bundle.getInt("version"))
        assertEquals(search, bundle.viewerRequest())
        assertNull(search.toViewerBundle().apply { putInt("version", 5) }.viewerRequest())
        assertNull(search.toViewerBundle().apply { remove("search.query") }.viewerRequest())
        assertNull(search.toViewerBundle().apply { putString("identity.volume", "external_primary") }.viewerRequest())
        for (version in 2..5) {
            val album = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Album(AlbumId("external_primary", "DCIM/"))), tile)
            assertEquals("version $version", album.collection.membership,
                album.toViewerBundle().apply { putInt("version", version) }.viewerRequest()?.collection?.membership)
        }
    }
}
