package com.mudlej.mjgallery.media

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.toBitmap
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerFrameFidelityTest {
    @Test fun sourceSizedSdrThumbnailCannotReplaceGainmapSourceFit() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val sourcePixels = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val gain = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        val thumbnail = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        sourcePixels.eraseColor(android.graphics.Color.GRAY)
        gain.eraseColor(android.graphics.Color.WHITE)
        sourcePixels.setGainmap(Gainmap(gain).apply { setRatioMax(4f, 4f, 4f) })
        thumbnail.eraseColor(android.graphics.Color.GRAY)
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "viewer-hdr-${System.nanoTime()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/MJViewerFidelity/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val loader = createPreviewImageLoader(context, false)
        try {
            resolver.openOutputStream(uri).use { check(sourcePixels.compress(Bitmap.CompressFormat.JPEG, 95, checkNotNull(it))) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val source = checkNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED,
                MediaStore.MediaColumns.SIZE), null, null, null)).use {
                check(it.moveToFirst())
                MediaTile(checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ContentUris.parseId(uri)).getOrNull()),
                    "hdr.jpg", "image/jpeg", 64, 48, 0, 1, 1, it.getLong(0), it.getLong(1))
            }
            val authority = PreviewTestAuthority().apply { recorded = true }
            val key = PreviewSource(source.key, source.generationModified, source.size, 48).identity.canonicalKey +
                previewVersionSuffix(authority.permit.volumeVersion)
            loader.memoryCache?.set(MemoryCache.Key(key), MemoryCache.Value(thumbnail.asImage()))
            val images = ViewerImages(context, loader, authority, VideoPosterFrames(context))
            assertNull("Full dimensions do not establish source/HDR fidelity for a persisted thumbnail",
                images.cached(source, 1080, 2400))
            val fit = images.prepare(source, 1080, 2400).getOrNull() as CoilViewerFrame
            assertTrue("Source decoding must preserve the JPEG/R gainmap", fit.image.toBitmap().hasGainmap())
            assertTrue("A small source is already a complete fit", fit.fits(1080, 2400))
            val cached = images.cached(source, 1080, 2400) as CoilViewerFrame
            assertSame(fit.image, cached.image)
            assertTrue(cached.image.toBitmap().hasGainmap())
        } finally {
            loader.shutdown()
            resolver.delete(uri, null, null)
            sourcePixels.recycle()
            thumbnail.recycle()
            gain.recycle()
        }
    }
}
