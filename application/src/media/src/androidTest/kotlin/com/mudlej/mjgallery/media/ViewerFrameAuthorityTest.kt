package com.mudlej.mjgallery.media

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerFrameAuthorityTest {
    @Test fun volumeResetRejectsFitCacheAndRetainedOpeningWithUnchangedRowIdentity() = withSource { source, images, authority ->
        val frame = checkNotNull(images.prepare(source, 1080, 2400).getOrNull())
        assertTrue("Native-sized small images remain complete fits", frame.fits(1080, 2400))
        assertNotNull(images.cached(source, 1080, 2400))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var token: String
        instrumentation.runOnMainSync { token = images.offerOpening(frame) }
        authority.permit = authority.permit.copy(volumeVersion = "replacement-volume")
        assertNull("Same row id, generation and size cannot reuse a prior volume's pixels", images.cached(source, 1080, 2400))
        assertFalse("Retained fit must also lose authority", frame.matches(source))
        instrumentation.runOnMainSync { assertNull(images.takeOpening(token, source)) }
        val replacement = checkNotNull(images.prepare(source, 1080, 2400).getOrNull())
        assertTrue(replacement.matches(source))
        assertNotSame(frame, replacement)
        assertFalse(frame.matches(source))
    }

    @Test fun deniedSourceCannotBeReadThroughTheViewerUriPath() = withSource { source, images, authority ->
        authority.allowed = false
        assertTrue(images.prepare(source, 1080, 2400).isLeft())
        assertNull(images.cached(source, 1080, 2400))
    }

    @Test fun volumeChangeDuringSourceDecodeRejectsTheResult() = withSource { source, images, authority ->
        authority.beforeRead = {
            if (authority.authorizations.get() == 2) authority.permit = authority.permit.copy(volumeVersion = "replacement-volume")
        }
        assertTrue("Decode completion is insufficient without matching authority afterward",
            images.prepare(source, 1080, 2400).isLeft())
    }

    private fun withSource(block: suspend (MediaTile, ViewerImages, PreviewTestAuthority) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "viewer-authority-${System.nanoTime()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/MJViewerAuthority/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val loader = createPreviewImageLoader(context, false)
        val pixels = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try {
            pixels.eraseColor(android.graphics.Color.CYAN)
            resolver.openOutputStream(uri).use { check(pixels.compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(it))) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val source = checkNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED,
                MediaStore.MediaColumns.SIZE), null, null, null)).use {
                check(it.moveToFirst())
                MediaTile(checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ContentUris.parseId(uri)).getOrNull()),
                    "source.png", "image/png", 64, 48, 0, 1, 1, it.getLong(0), it.getLong(1))
            }
            val authority = PreviewTestAuthority().apply { recorded = true }
            block(source, ViewerImages(context, loader, authority, VideoPosterFrames(context)), authority)
        } finally {
            pixels.recycle()
            loader.shutdown()
            resolver.delete(uri, null, null)
        }
    }
}
