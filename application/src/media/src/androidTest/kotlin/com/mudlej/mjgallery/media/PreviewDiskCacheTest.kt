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
    @Test fun prefetchedPixelsAreOnDiskWhenTheRequestCompletesThoughNothingHoldsThem() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val previews = PreviewDiskCache(PreviewTestAuthority(), counters, VideoPosterFrames(context))
        val cache = checkNotNull(createPreviewImageLoader(context, false, previews).diskCache)
        cache.clear()
        val loader = coil3.ImageLoader.Builder(context).diskCache(cache).memoryCache(null).components {
            add(previews as coil3.intercept.Interceptor)
            add(previews as coil3.fetch.Fetcher.Factory<AuthorizedPreview>)
            add(coil3.fetch.Fetcher.Factory<coil3.Uri> { _, _, _ -> coil3.fetch.Fetcher {
                coil3.fetch.ImageFetchResult(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).asImage(),
                    false, coil3.decode.DataSource.DISK)
            } })
        }.build()
        try {
            (1L..24L).forEach { id ->
                val source = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!, 1, 100, 64)
                assertTrue(loader.execute(source.imageRequest(context, durable = true) {}) is SuccessResult)
                assertEquals(id, counters.snapshot().thumbnailDiskWrites)
            }
        } finally {
            loader.shutdown()
            cache.clear()
        }
    }

    @Test fun scrollingBurstPersistsBeyondFourPendingWritesWithoutRetainingAnotherBitmapCache() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val previews = PreviewDiskCache(PreviewTestAuthority(), counters, VideoPosterFrames(context))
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
        val previews = PreviewDiskCache(authority, counters, VideoPosterFrames(context))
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
            assertTrue(closeTo(cold.image.toBitmap(), warm.image.toBitmap()))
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
            authority.recorded = false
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

    @Test fun recordedPermitServesCachedPreviewsWithoutProviderAuthorization() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-thumbnail-record-test.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-thumbnail-record-test/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        val authority = PreviewTestAuthority()
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val previews = PreviewDiskCache(authority, counters, VideoPosterFrames(context))
        val loader = createPreviewImageLoader(context, false, previews)
        try {
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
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
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskWrites == 0L) delay(10) }
            assertEquals("Unrecorded source and post-decode checks; the write reuses the recorded permit", 2, authority.authorizations.get())

            authority.recorded = true
            authority.authorizations.set(0)
            loader.memoryCache!!.clear()
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            assertEquals(1L, counters.snapshot().thumbnailDiskHits)
            assertTrue(loader.execute(source.imageRequest(context) {}) is SuccessResult)
            assertEquals("Recorded disk and memory hits make no provider queries", 0, authority.authorizations.get())

            assertTrue(loader.execute(source.copy(actualEdgePx = 80).imageRequest(context) {}) is SuccessResult)
            withTimeout(3_000) { while (counters.snapshot().thumbnailDiskWrites < 2L) delay(10) }
            assertEquals("A source decode is still verified afterwards; its write is not", 1, authority.authorizations.get())

            authority.allowed = false
            loader.memoryCache!!.clear()
            assertTrue(loader.execute(source.imageRequest(context) {}) is ErrorResult)
        } finally {
            previews.close()
            loader.shutdown()
            loader.diskCache?.shutdown()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun webpRoundTripKeepsColorProfileAndDropsGainmap() {
        val spaces = listOf(android.graphics.ColorSpace.Named.SRGB, android.graphics.ColorSpace.Named.DISPLAY_P3,
            android.graphics.ColorSpace.Named.ADOBE_RGB)
        for (space in spaces) for (config in listOf(Bitmap.Config.ARGB_8888, Bitmap.Config.RGBA_F16)) {
            val original = Bitmap.createBitmap(37, 21, config, false, android.graphics.ColorSpace.get(space))
            original.eraseColor(android.graphics.Color.valueOf(0.8f, 0.2f, 0.1f, 1f, original.colorSpace!!).pack())
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                original.setGainmap(android.graphics.Gainmap(Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)).apply {
                    setRatioMax(4f, 3f, 2f)
                })
            }
            val encoded = java.io.ByteArrayOutputStream().also { PreviewPixels.write(original, it) }.toByteArray()
            val restored = PreviewPixels.read(encoded.inputStream())
            try {
                assertEquals("$space $config", android.graphics.ColorSpace.get(space), restored.colorSpace)
                assertEquals(Bitmap.Config.ARGB_8888, restored.config)
                assertEquals(original.width, restored.width)
                assertEquals(original.height, restored.height)
                val expected = original.getColor(18, 10).convert(restored.colorSpace!!)
                val actual = restored.getColor(18, 10)
                for (channel in 0..2) assertEquals("$space $config", expected.getComponent(channel), actual.getComponent(channel), 0.03f)
                if (android.os.Build.VERSION.SDK_INT >= 34) assertTrue(!restored.hasGainmap())
            } finally { original.recycle(); restored.recycle() }
        }
    }

    @Test fun malformedAndOversizedRasterEntriesAreRejected() {
        val width = 1024
        val height = previewPixelBudget() / (4 * width) + 1
        val oversized = java.io.ByteArrayOutputStream().also { output ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLACK)
                assertTrue(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 100, output))
            } finally { bitmap.recycle() }
        }.toByteArray()
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(oversized, 0, oversized.size, bounds)
        assertEquals("image/webp", bounds.outMimeType)
        assertTrue(bounds.outWidth.toLong() * bounds.outHeight * 4 > previewPixelBudget())
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { PreviewPixels.read(oversized.inputStream()) }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { PreviewPixels.read(byteArrayOf(1, 2, 3).inputStream()) }
    }

    private fun closeTo(expected: Bitmap, actual: Bitmap): Boolean {
        if (expected.width != actual.width || expected.height != actual.height) return false
        for (y in 0 until expected.height step 7) for (x in 0 until expected.width step 7) {
            val a = expected.getPixel(x, y)
            val b = actual.getPixel(x, y)
            for (shift in listOf(0, 8, 16, 24)) if (kotlin.math.abs((a shr shift and 0xff) - (b shr shift and 0xff)) > 8) return false
        }
        return true
    }
}
