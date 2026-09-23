package com.mudlej.mjgallery.media

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.request.SuccessResult
import coil3.request.ErrorResult
import coil3.toBitmap
import coil3.asImage
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewDiskCacheTest {
    @Test fun scrollingBurstPersistsBeyondFourPendingWritesWithoutRetainingAnotherBitmapCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val previews = PreviewDiskCache(PreviewTestAuthority(), counters)
        val base = createPreviewImageLoader(context, false, previews)
        val cache = checkNotNull(base.diskCache)
        cache.clear()
        val gate = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.CountDownLatch(1)
        val loader = coil3.ImageLoader.Builder(context).diskCache(object : coil3.disk.DiskCache by cache {
            override fun openEditor(key: String): coil3.disk.DiskCache.Editor? {
                entered.countDown()
                check(gate.await(10, java.util.concurrent.TimeUnit.SECONDS))
                return cache.openEditor(key)
            }
        }).components {
            add(previews as coil3.intercept.Interceptor)
            add(previews as coil3.fetch.Fetcher.Factory<AuthorizedPreview>)
            add(coil3.fetch.Fetcher.Factory<coil3.Uri> { _, _, _ -> coil3.fetch.Fetcher {
                coil3.fetch.ImageFetchResult(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).asImage(),
                    false, coil3.decode.DataSource.DISK)
            } })
        }.build()
        val sources = (1L..24L).map { PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, it).getOrNull()!!, 1, 100, 64) }
        try {
            val displayed = sources.map { source ->
                val result = loader.execute(source.imageRequest(context) {})
                if (result is ErrorResult) throw AssertionError("Burst load failed", result.throwable)
                result as SuccessResult
            }
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(24, displayed.size)
            assertTrue(counters.snapshot().thumbnailDiskWriteDeferrals >= 20)
            gate.countDown()
            withTimeout(10_000) { while (counters.snapshot().thumbnailDiskWrites < 24) delay(10) }
            assertEquals(0L, counters.snapshot().thumbnailDiskWriteSkips)
            assertTrue(counters.snapshot().thumbnailDiskEncodedBytes > 0)
            loader.memoryCache!!.clear()
            sources.forEach { assertTrue(loader.execute(it.imageRequest(context) {}) is SuccessResult) }
            assertEquals(24L, counters.snapshot().originalSourceDecodes)
            assertEquals(24L, counters.snapshot().thumbnailDiskHits)
        } finally {
            gate.countDown()
            previews.close()
            loader.shutdown()
            base.shutdown()
            cache.shutdown()
        }
    }

    @Test fun localPreviewProducesPersistentThumbnail() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-thumbnail-cache-test.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-thumbnail-cache-test/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        val authority = PreviewTestAuthority()
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val previews = PreviewDiskCache(authority, counters)
        var loader = createPreviewImageLoader(context, false, previews)
        try {
            val bitmap = Bitmap.createBitmap(192, 96, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.GREEN)
            checkNotNull(resolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val source = checkNotNull(resolver.query(uri,
                arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE), null, null, null)).use {
                check(it.moveToFirst())
                PreviewSource(checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE,
                    ContentUris.parseId(uri)).getOrNull()), it.getLong(0), it.getLong(1), 64)
            }
            loader.diskCache!!.clear()
            val cold = loader.execute(source.imageRequest(context) {}) as SuccessResult
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskWrites == 0L) delay(10) }
            assertTrue(loader.diskCache!!.size > 0L)
            val observed = object : com.mudlej.mjgallery.domain.media.MediaReadAuthority by authority {
                override fun currentPermit(source: com.mudlej.mjgallery.domain.media.MediaReadIdentity) = authority.permit.takeIf { authority.allowed }
            }
            val cached = CoilPreviewWorkEngine(context, loader, observed).cached(source, authority.permit)
            assertTrue("Actual Coil result keys must support the fast memory path", cached != null)
            assertTrue(cold.image.toBitmap().sameAs(cached!!.outcome.image.toBitmap()))
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            assertEquals(1L, counters.snapshot().memoryHits)
            loader.memoryCache!!.clear()
            val warm = loader.execute(source.imageRequest(context) {}) as SuccessResult
            assertTrue(cold.image.toBitmap().sameAs(warm.image.toBitmap()))
            assertEquals(1L, counters.snapshot().originalSourceDecodes)
            assertEquals(1L, counters.snapshot().thumbnailDiskHits)
            loader.shutdown()
            loader.diskCache!!.shutdown()
            loader = createPreviewImageLoader(context, false, previews)
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            assertEquals(2L, counters.snapshot().thumbnailDiskHits)
            assertEquals(1L, counters.snapshot().originalSourceDecodes)

            authority.allowed = false
            assertTrue("Authorization applies even to a warm RAM hit", loader.execute(source.imageRequest(context) {}) is ErrorResult)
            authority.allowed = true
            authority.permit = authority.permit.copy(volumeVersion = "rebuilt-volume")
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskWrites < 2L) delay(10) }
            assertEquals(2L, counters.snapshot().originalSourceDecodes)

            val key = previews.diskKey(source, authority.permit.volumeVersion)
            val editor = checkNotNull(loader.diskCache!!.openEditor(key))
            loader.diskCache!!.fileSystem.write(editor.data) { writeUtf8("broken") }
            editor.commit()
            loader.memoryCache!!.clear()
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskWrites < 3L) delay(10) }
            assertEquals(3L, counters.snapshot().originalSourceDecodes)
            assertEquals(1L, counters.snapshot().thumbnailDiskFailures)

            val delegate = checkNotNull(loader.diskCache)
            val previous = loader
            loader = previous.newBuilder().diskCache(object : coil3.disk.DiskCache by delegate {
                override fun openEditor(key: String): coil3.disk.DiskCache.Editor? = throw java.io.IOException("Storage full")
            }).build()
            previous.shutdown()
            assertTrue("Persistence failure must not turn a decoded image into an error",
                loader.execute(source.copy(actualEdgePx = 80).imageRequest(context) {}) is SuccessResult)
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskFailures < 2L) delay(10) }

            val entered = CompletableDeferred<Unit>()
            authority.beforeRead = { entered.complete(Unit); CompletableDeferred<Unit>().await() }
            val beforeCancel = counters.snapshot().originalSourceDecodes
            val cancelled = launch { loader.execute(source.copy(actualEdgePx = 96).imageRequest(context) {}) }
            withTimeout(3_000) { entered.await() }
            cancelled.cancelAndJoin()
            assertEquals(beforeCancel, counters.snapshot().originalSourceDecodes)
        } finally {
            previews.close()
            loader.shutdown()
            loader.diskCache?.shutdown()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun rasterRoundTripPreservesFloatColorAlphaAndGainmap() {
        val spaces = listOf(android.graphics.ColorSpace.Named.SRGB, android.graphics.ColorSpace.Named.DISPLAY_P3,
            android.graphics.ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        for (space in spaces) {
            val original = Bitmap.createBitmap(37, 21, Bitmap.Config.RGBA_F16, true, android.graphics.ColorSpace.get(space))
            original.eraseColor(android.graphics.Color.valueOf(0.8f, 0.2f, 0.1f, 0.4f, original.colorSpace!!).pack())
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                original.setGainmap(android.graphics.Gainmap(Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)).apply {
                    setRatioMax(4f, 3f, 2f)
                    setGamma(0.8f, 0.9f, 1.1f)
                    setDisplayRatioForFullHdr(4f)
                    if (android.os.Build.VERSION.SDK_INT >= 36) {
                        setAlternativeImagePrimaries(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3))
                        setGainmapDirection(android.graphics.Gainmap.GAINMAP_DIRECTION_HDR_TO_SDR)
                    }
                })
            }
            val encoded = java.io.ByteArrayOutputStream().also { PreviewPixels.write(original, it) }.toByteArray()
            val restored = PreviewPixels.read(encoded.inputStream())
            try {
                assertTrue(original.sameAs(restored))
                assertEquals(original.colorSpace, restored.colorSpace)
                assertEquals(original.config, restored.config)
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    assertTrue(restored.hasGainmap())
                    assertTrue(original.gainmap!!.gainmapContents.sameAs(restored.gainmap!!.gainmapContents))
                    org.junit.Assert.assertArrayEquals(original.gainmap!!.ratioMax, restored.gainmap!!.ratioMax, 0f)
                    org.junit.Assert.assertArrayEquals(original.gainmap!!.gamma, restored.gainmap!!.gamma, 0f)
                    if (android.os.Build.VERSION.SDK_INT >= 36) {
                        assertEquals(original.gainmap!!.alternativeImagePrimaries, restored.gainmap!!.alternativeImagePrimaries)
                        assertEquals(original.gainmap!!.gainmapDirection, restored.gainmap!!.gainmapDirection)
                    }
                }
            } finally { original.recycle(); restored.recycle() }
        }
    }

    @Test fun malformedAndOversizedRasterEntriesAreRejected() {
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(java.util.zip.DeflaterOutputStream(bytes)).use {
            it.writeInt(0x4d4a5001)
            it.writeInt(Int.MAX_VALUE)
            it.writeInt(Int.MAX_VALUE)
            it.writeUTF("ARGB_8888")
            it.writeBoolean(true)
            it.writeBoolean(true)
            it.writeInt(0)
            it.writeBoolean(true)
            it.writeInt(0)
            it.writeInt(4)
        }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { PreviewPixels.read(bytes.toByteArray().inputStream()) }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { PreviewPixels.read(byteArrayOf(1, 2, 3).inputStream()) }
    }
}
