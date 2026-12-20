package com.mudlej.mjgallery.media.privacy

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateShareExporterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val store = PrivateShareStore(context)
    private val exporter = AndroidPrivateShareExporter(context, store)
    private val inserted = mutableListOf<Uri>()
    private val token = "mj-privacy-${System.nanoTime()}"

    @After fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
        File(context.cacheDir, "private-share").deleteRecursively()
    }

    @Test fun stillImagesLoseDescriptiveMetadataButKeepOrientationAndPixels() = runBlocking<Unit> {
        for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSLESS)) {
            val extension = when (format) { Bitmap.CompressFormat.JPEG -> "jpg"; Bitmap.CompressFormat.PNG -> "png"; else -> "webp" }
            val file = File(context.cacheDir, "$token.$extension")
            Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3366cc.toInt()) }.let { bitmap ->
                file.outputStream().use { bitmap.compress(format, 90, it) }
                bitmap.recycle()
            }
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "37/1,25/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "122/1,5/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
                setAttribute(ExifInterface.TAG_MAKE, "MJ Camera"); setAttribute(ExifInterface.TAG_MODEL, "Secret Model")
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            check(ExifInterface(file.path).getAttribute(ExifInterface.TAG_MAKE) == "MJ Camera") { "$format fixture lacks EXIF" }
            val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.let { it.width to it.height }
            if (format == Bitmap.CompressFormat.JPEG) assertEquals(48 to 64, source)
            val copy = exportOne(insert(file, "image/${if (extension == "jpg") "jpeg" else extension}", MediaKind.IMAGE))
            val exif = ExifInterface(copy.path)
            assertTrue("$format GPS", !exif.getLatLong(FloatArray(2)))
            assertNull("$format date", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertNull("$format make", exif.getAttribute(ExifInterface.TAG_MAKE))
            assertNull("$format model", exif.getAttribute(ExifInterface.TAG_MODEL))
            assertEquals("$format orientation", ExifInterface.ORIENTATION_ROTATE_90,
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED))
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(copy)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                assertEquals("$format oriented size", source, decoded.width to decoded.height)
                val center = decoded.getPixel(decoded.width / 2, decoded.height / 2)
                assertTrue("$format red", kotlin.math.abs(android.graphics.Color.red(center) - 0x33) <= 12)
                assertTrue("$format green", kotlin.math.abs(android.graphics.Color.green(center) - 0x66) <= 12)
                assertTrue("$format blue", kotlin.math.abs(android.graphics.Color.blue(center) - 0xcc) <= 12)
            } finally { decoded.recycle() }
            assertTrue(copy.name.matches(Regex("MJ_[a-z0-9]{8}\\.$extension")))
            file.delete()
        }
    }

    @Test fun animationsAndAvifStayIntact() = runBlocking<Unit> {
        val gif = File(context.cacheDir, "$token.gif").apply { writeBytes(animatedGifWithComment()) }
        val webp = File(context.cacheDir, "$token.webp").apply { writeBytes(asset("privacy-animated.webp")) }
        val avif = File(context.cacheDir, "$token.avif").apply { writeBytes(asset("privacy-still.avif")) }
        val copies = mutableMapOf<String, File>()
        for ((file, mime) in listOf(gif to "image/gif", webp to "image/webp")) {
            val copy = exportOne(insert(file, mime, MediaKind.IMAGE))
            copies[mime] = copy
            assertTrue("$mime stays animated", ImageDecoder.decodeDrawable(ImageDecoder.createSource(copy)) is AnimatedImageDrawable)
        }
        assertTrue("GIF copy retains comment",
            !String(copies.getValue("image/gif").readBytes(), Charsets.ISO_8859_1).contains("secret comment"))
        val avifKey = insert(avif, "image/avif", MediaKind.IMAGE)
        if (decodes(avif)) {
            val copy = exportOne(avifKey)
            assertEquals(avif.length(), copy.length())
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(copy))
            assertEquals(64 to 48, decoded.width to decoded.height)
        } else {
            val shared = File(context.cacheDir, "private-share").walk().filter { it.isFile }.toSet()
            val result = exporter.export(listOf(PrivateShareSource(avifKey, avif.length()))) { _, _ -> }
            assertTrue("An AVIF this platform cannot decode is never shared unverified", result.copies.isEmpty())
            assertEquals(PrivateShareFailure.VERIFY_FAILED, result.failed[avifKey])
            assertEquals(shared, File(context.cacheDir, "private-share").walk().filter { it.isFile }.toSet())
        }
        listOf(gif, webp, avif).forEach(File::delete)
    }

    private fun decodes(file: File) = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.recycle()
        true
    } catch (_: java.io.IOException) { false }

    @Test fun videoLosesLocationAndKeepsGeometry() = runBlocking<Unit> {
        val file = File(context.cacheDir, "$token.mp4")
        encodeVideo(file)
        MediaMetadataRetriever().apply { setDataSource(file.path) }.let {
            check(it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) != null); it.release()
        }
        val copy = exportOne(insert(file, "video/mp4", MediaKind.VIDEO))
        val retriever = MediaMetadataRetriever().apply { setDataSource(copy.path) }
        try {
            assertNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            assertEquals("90", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
            assertEquals("64", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
            assertTrue(retriever.getFrameAtTime(0) != null)
        } finally { retriever.release() }
        assertTrue(copy.name.endsWith(".mp4"))
        file.delete()
    }

    @Test fun unsupportedFormatsFailClosedWithoutAnyCopy() = runBlocking<Unit> {
        val file = File(context.cacheDir, "$token.bmp")
        file.writeBytes(byteArrayOf('B'.code.toByte(), 'M'.code.toByte()) + ByteArray(64))
        val key = insert(file, "image/bmp", MediaKind.IMAGE)
        val result = exporter.export(listOf(PrivateShareSource(key, file.length()))) { _, _ -> }
        assertTrue(result.copies.isEmpty())
        assertEquals(PrivateShareFailure.UNSUPPORTED_FORMAT, result.failed[key])
        assertTrue(File(context.cacheDir, "private-share").listFiles().orEmpty().isEmpty())
        file.delete()
    }

    @Test fun cleanupRemovesExpiredCopiesAndLeftoverParts() {
        val root = File(context.cacheDir, "private-share")
        val now = System.currentTimeMillis()
        val expired = File(root, "${now - 2 * PRIVATE_SHARE_LIFETIME_MS}-old").apply { mkdirs() }
        File(expired, "MJ_x.jpg").apply { writeText("x"); setLastModified(now - PRIVATE_SHARE_LIFETIME_MS - 1) }
        val live = File(root, "${now - 2 * PRIVATE_SHARE_LIFETIME_MS}-new").apply { mkdirs() }
        val fresh = File(live, "MJ_y.jpg").apply { writeText("y"); setLastModified(now - 1000) }
        File(live, "abc.part").writeText("z")
        val uri = store.uri(fresh)
        assertTrue("A copy lives from its publication, not its request", store.live(uri, now))
        assertTrue(!store.live(uri, now - 1000 + PRIVATE_SHARE_LIFETIME_MS))
        assertTrue(!store.live(store.uri(File(live, "abc.part")), now))
        store.cleanup(now)
        assertTrue(!expired.exists())
        assertEquals(listOf("MJ_y.jpg"), live.list()?.toList())
    }

    @Test fun copiesStayLiveWhenTheWallClockMovesBack() = runBlocking<Unit> {
        val root = File(context.cacheDir, "private-share")
        val now = System.currentTimeMillis()
        val directory = File(root, "$now-ahead").apply { mkdirs() }
        val ahead = File(directory, "MJ_z.jpg").apply { writeText("z"); setLastModified(now + 10_000) }
        assertTrue(store.live(store.uri(ahead), now))
        store.cleanup(now)
        assertTrue(ahead.exists())

        val file = File(context.cacheDir, "$token.png")
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3366cc.toInt()) }.let { bitmap ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bitmap.recycle()
        }
        val copy = exportOne(insert(file, "image/png", MediaKind.IMAGE))
        val uri = store.uri(copy)
        assertTrue(store.live(uri, now - 2 * PRIVATE_SHARE_LIFETIME_MS))
        store.cleanup(now - 2 * PRIVATE_SHARE_LIFETIME_MS)
        assertTrue(copy.exists())
        file.delete()
    }

    @Test fun aSecondExportKeepsTheFirstExportsCopies() = runBlocking<Unit> {
        val photo = File(context.cacheDir, "$token.png")
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3366cc.toInt()) }.let { bitmap ->
            photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bitmap.recycle()
        }
        val video = File(context.cacheDir, "$token.mp4").also(::encodeVideo)
        val first = exportOne(insert(photo, "image/png", MediaKind.IMAGE))
        val second = exportOne(insert(video, "video/mp4", MediaKind.VIDEO))
        assertTrue(first.parentFile != second.parentFile)
        assertTrue(first.exists() && second.exists())
        assertTrue(store.live(store.uri(first), System.currentTimeMillis()))
        assertTrue(store.live(store.uri(second), System.currentTimeMillis()))
        exporter.cleanup()
        assertTrue(first.exists() && second.exists())
        listOf(photo, video).forEach(File::delete)
    }

    @Test fun cancellingDuringAVideoLeavesNoPartOrCopyAndFreesTheExporter() = runBlocking<Unit> {
        val video = File(context.cacheDir, "$token-long.mp4").also { encodeVideo(it, frames = 1800) }
        val key = insert(video, "video/mp4", MediaKind.VIDEO)
        val root = File(context.cacheDir, "private-share")
        var caught = false
        repeat(3) {
            if (caught) return@repeat
            val export = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                exporter.export(listOf(PrivateShareSource(key, video.length()))) { _, _ -> }
            }
            while (export.isActive && root.walk().none { it.name.endsWith(".part") }) Thread.sleep(2)
            if (!export.isActive) {
                root.deleteRecursively()
                return@repeat
            }
            caught = true
            val started = android.os.SystemClock.elapsedRealtime()
            export.cancelAndJoin()
            val stopped = android.os.SystemClock.elapsedRealtime() - started
            assertTrue("A cancelled video took $stopped ms to stop", stopped < 5_000)
            assertEquals(emptyList<File>(), root.walk().filter { it.isFile }.toList())
            assertEquals(emptyList<String>(), root.list()?.toList().orEmpty())
        }
        assertTrue("The video export finished before it could be cancelled", caught)
        val after = File(context.cacheDir, "$token-after.png")
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff3366cc.toInt()) }.let { bitmap ->
            after.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bitmap.recycle()
        }
        assertTrue(exportOne(insert(after, "image/png", MediaKind.IMAGE)).exists())
        listOf(video, after).forEach(File::delete)
    }

    private suspend fun exportOne(key: MediaKey): File {
        val result = exporter.export(listOf(PrivateShareSource(key, 1))) { _, _ -> }
        assertEquals("failures ${result.failed}", emptyMap<MediaKey, PrivateShareFailure>(), result.failed)
        val copy = result.copies.single()
        assertTrue(exporter.available(result.copies))
        return requireNotNull(store.file(Uri.parse(copy.uri)))
    }

    private fun insert(file: File, mime: String, kind: MediaKind): MediaKey {
        val collection = if (kind == MediaKind.IMAGE) MediaStore.Images.Media.getContentUri("external_primary")
            else MediaStore.Video.Media.getContentUri("external_primary")
        val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${file.name.substringBeforeLast('.')}-${inserted.size}.${file.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (kind == MediaKind.IMAGE) "Pictures/$token/" else "Movies/$token/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return checkNotNull(MediaKey.create("external_primary", kind, ContentUris.parseId(uri)).getOrNull())
    }

    private fun asset(name: String) = InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    private fun animatedGifWithComment(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("GIF89a".toByteArray()); out.write(byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0))
        out.write(byteArrayOf(0, 0, 0, 0xff.toByte(), 0xff.toByte(), 0xff.toByte()))
        out.write(byteArrayOf(0x21, 0xff.toByte(), 11)); out.write("NETSCAPE2.0".toByteArray()); out.write(byteArrayOf(3, 1, 0, 0, 0))
        out.write(byteArrayOf(0x21, 0xfe.toByte(), 14)); out.write("secret comment".toByteArray()); out.write(0)
        repeat(2) {
            out.write(byteArrayOf(0x21, 0xf9.toByte(), 4, 0, 10, 0, 0, 0))
            out.write(byteArrayOf(0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0))
            out.write(byteArrayOf(2, 2, 0x44, 0x01, 0))
        }
        out.write(0x3b)
        return out.toByteArray()
    }

    private fun encodeVideo(file: File, frames: Int = 30) {
        val codec = MediaCodec.createEncoderByType("video/avc")
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setLocation(37.42f, -122.08f)
        muxer.setOrientationHint(90)
        var started = false
        try {
            codec.configure(MediaFormat.createVideoFormat("video/avc", 64, 64).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 200_000); setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            var frame = 0
            var track = -1
            val info = MediaCodec.BufferInfo()
            val deadline = android.os.SystemClock.elapsedRealtime() + 20_000 + frames * 30L
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                if (frame <= frames) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (frame == frames) codec.queueInputBuffer(input, 0, 0, frames * 1_000_000L / 30, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            val bytes = ByteArray(64 * 64 * 3 / 2) { if (it < 64 * 64) (frame * 7).toByte() else 128.toByte() }
                            requireNotNull(codec.getInputBuffer(input)).apply { clear(); put(bytes) }
                            codec.queueInputBuffer(input, 0, bytes.size, frame * 1_000_000L / 30, 0)
                        }
                        frame++
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 10_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat); muxer.start(); started = true
                } else if (output >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(output)), info)
                    }
                    codec.releaseOutputBuffer(output, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
            error("Encoder timed out")
        } finally {
            codec.stop(); codec.release()
            if (started) muxer.stop()
            muxer.release()
        }
    }
}
