package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidLibraryInvalidationSourceTest {
    @Test
    fun descendantAndCollectionNotificationsRemainNarrowFacts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = AndroidLibraryInvalidationSource(context)
        val events = LinkedBlockingQueue<LibraryInvalidation>()
        source.start(events::add)
        source.updateRegistrations(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED),
            setOf(VOLUME),
        )
        val collection = MediaStore.Images.Media.getContentUri(VOLUME)
        val exactUri = ContentUris.withAppendedId(collection, 42)
        context.contentResolver.notifyChange(exactUri, null)

        val exact = events.poll(3, TimeUnit.SECONDS)
        assertNotNull(exact)
        assertEquals(
            LibraryInvalidation.Exact(
                requireNotNull(MediaKey.create(VOLUME, MediaKind.IMAGE, 42).getOrNull()),
            ),
            exact,
        )

        context.contentResolver.notifyChange(collection, null)
        val collectionEvent = events.poll(3, TimeUnit.SECONDS)
        assertNotNull(collectionEvent)
        assertEquals(
            LibraryInvalidation.Collection(VOLUME, MediaKind.IMAGE),
            collectionEvent,
        )
    }

    private companion object {
        const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
    }
}
