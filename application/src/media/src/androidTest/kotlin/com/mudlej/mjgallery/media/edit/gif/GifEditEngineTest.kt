package com.mudlej.mjgallery.media.edit.gif

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.getOrElse
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.AnimatedClock
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GifEditEngineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val engine = AndroidGifEditEngine(context)
    private val inserted = mutableListOf<Uri>()
    private val staging = File(context.noBackupFilesDir, "animated-edit-staging")

    @After fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
    }

    private val colors = intArrayOf(0x000000, 0xff0000, 0x00ff00, 0x0000ff, 0xffffff, 0x808080, 0x00ffff, 0xffff00)
    private fun opaque(index: Int) = (0xff shl 24) or colors[index]

    private fun fixture(comment: Boolean = false): ByteArray = TestGif(8, 6, colors).apply {
        loop(0)
        if (comment) comment("taken at home")
        frame(0, 0, 8, 6, IntArray(48) { 1 }, delayCs = 10, disposal = 1)
        frame(2, 1, 4, 3, IntArray(12) { 2 }, delayCs = 20, disposal = 2)
        frame(0, 0, 2, 2, IntArray(4) { 3 }, delayCs = 0, disposal = 1)
        frame(5, 3, 3, 3, IntArray(9) { 4 }, delayCs = 10, disposal = 1)
        frame(0, 0, 8, 6, IntArray(48) { 5 }, delayCs = 10)
    }.bytes()

    private fun expected(frame: Int): IntArray {
        val canvas = IntArray(48) { opaque(1) }
        fun fill(left: Int, top: Int, w: Int, h: Int, value: Int) {
            for (y in top until top + h) for (x in left until left + w) canvas[y * 8 + x] = value
        }
        if (frame == 1) fill(2, 1, 4, 3, opaque(2))
        if (frame >= 2) { fill(2, 1, 4, 3, 0); fill(0, 0, 2, 2, opaque(3)) }
        if (frame >= 3) fill(5, 3, 3, 3, opaque(4))
        if (frame == 4) canvas.fill(opaque(5))
        return canvas
    }

    private fun insert(bytes: ByteArray, name: String = "mj-gif-${System.nanoTime()}.gif"): MediaTile {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-gif-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (true) {
            val tile = tile(uri)
            if (tile != null && tile.size == bytes.size.toLong()) return tile
            check(SystemClock.elapsedRealtime() < deadline) { "MediaStore did not list $uri" }
            Thread.sleep(50)
        }
    }

    private fun tile(uri: Uri): MediaTile? {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.SIZE)
        return resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            val key = checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ContentUris.parseId(uri)).getOrNull())
            MediaTile(key, it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), 0L, 0L, it.getLong(4), it.getLong(5), it.getLong(6))
        }
    }

    private fun uri(tile: MediaTile) = MediaStore.Images.Media.getContentUri("external_primary", tile.key.mediaStoreId)

    private fun decode(file: File): Pair<GifFacts, List<IntArray>> {
        val bytes = GifBytes.of(file.readBytes())
        val facts = GifTrim.read(bytes).getOrElse { throw AssertionError(it.toString()) }
        val pictures = GifPictures(bytes, facts)
        return facts to facts.frames.indices.map { pictures.picture(it).getOrElse { error -> throw AssertionError(error.toString()) }.copyOf() }
    }

    private fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out" }
            Thread.sleep(5)
        }
    }

    private fun AnimatedEditSession.pixels(): IntArray {
        val bitmap = checkNotNull(frame.value).bitmap
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    }

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun theProbeAcceptsAnimatedGifsAndNamesWhyOthersAreRefused() = runBlocking {
        val animated = insert(fixture())
        val source = engine.probe(animated).getOrElse { throw AssertionError(it.toString()) }
        assertEquals(8, source.width)
        assertEquals(5, source.frameCount)
        assertEquals(500L, source.durationMs)
        val still = TestGif(4, 4, colors).apply { frame(0, 0, 4, 4, IntArray(16) { 2 }) }.bytes()
        assertEquals(AnimatedFailure.NOT_ANIMATED, engine.probe(insert(still)).leftOrNull())
        val untimed = TestGif(4, 4, colors).apply { frame(0, 0, 4, 4, IntArray(16) { 2 }, delayCs = 10); frame(0, 0, 4, 4, IntArray(16) { 3 }, delayCs = 0) }.bytes()
        assertEquals(AnimatedFailure.NOT_ANIMATED, engine.probe(insert(untimed)).leftOrNull())
        val cut = fixture().let { it.copyOf(it.size - 20) }
        assertEquals(AnimatedFailure.MALFORMED, engine.probe(insert(cut)).leftOrNull())
        assertEquals(AnimatedFailure.UNSUPPORTED, engine.probe(insert("not a gif at all".toByteArray())).leftOrNull())
        assertEquals(AnimatedFailure.UNSUPPORTED, engine.probe(animated.copy(mimeType = "image/png")).leftOrNull())
    }

    @Test fun thePreviewShowsTheCompositorsPicturesAtEachPositionAndPausesOnTheLastKeptFrame() = runBlocking {
        val session = engine.open(insert(fixture())).getOrElse { throw AssertionError(it.toString()) }
        try {
            assertEquals(500L, session.durationMs)
            waitFor { session.frame.value != null && session.playback.value.ready }
            assertArrayEquals(expected(0), session.pixels())
            val clock = AnimatedClock(session.frames)
            for (position in listOf(350L, 120L, 299L, 300L, 0L, 450L)) {
                session.seekTo(position)
                val frame = clock.frameAt(position)
                waitFor { session.frame.value?.index == frame && session.playback.value.positionMs == position }
                assertArrayEquals("at $position", expected(frame), session.pixels())
            }
            session.setRange(100, 400)
            session.play()
            waitFor { session.playback.value.playing }
            waitFor(3_000) { !session.playback.value.playing }
            assertEquals(300L, session.playback.value.positionMs)
            waitFor { session.frame.value?.index == 3 }
            assertArrayEquals(expected(3), session.pixels())
            val strip = session.thumbnails(listOf(50_000L, 150_000L, 450_000L), 12)
            assertEquals(3, strip.size)
            assertEquals(16, strip[0].width)
            assertEquals(opaque(1), strip[0].getPixel(8, 6))
            assertEquals(opaque(5), strip[2].getPixel(8, 6))
        } finally {
            session.close()
        }
    }

    @Test fun aTrimIsExportedFromMediaStoreCheckedAndCompositesToTheKeptFrames() = runBlocking {
        val bytes = fixture()
        val item = insert(bytes)
        assertEquals(emptySet<EditWarning>(), engine.warnings(item, 1..3).getOrElse { throw AssertionError(it.toString()) })
        val staged = engine.export(item, 1..3, EditMetadataPolicy.KEEP).getOrElse { throw AssertionError(it.toString()) }
        try {
            assertEquals("image/gif", staged.mimeType)
            assertEquals("gif", staged.extension)
            assertEquals(8 to 6, staged.width to staged.height)
            assertEquals(staged.file.length(), staged.bytes)
            assertEquals(sha256(staged.file), staged.sha256)
            assertEquals(staging, staged.file.parentFile)
            val (facts, pictures) = decode(staged.file)
            assertEquals(listOf(20, 0, 10), facts.frames.map { it.delayCs })
            assertEquals(0, facts.loopRepeats)
            pictures.forEachIndexed { index, picture -> assertArrayEquals("frame ${index + 1}", expected(index + 1), picture) }
            val platform = ImageDecoder.decodeBitmap(ImageDecoder.createSource(staged.file)) { decoder, info, _ ->
                assertTrue(info.isAnimated)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            assertArrayEquals(expected(1), IntArray(48).also { platform.getPixels(it, 0, 8, 0, 0, 8, 6) })
            platform.recycle()
            assertArrayEquals(bytes, checkNotNull(resolver.openInputStream(uri(item))).use { it.readBytes() })
        } finally {
            engine.discard(staged)
        }
        assertFalse(staged.file.exists())
    }

    @Test fun removeMetadataPassesSharesInspectorAndTheDroppedCommentIsNamed() = runBlocking {
        val item = insert(fixture(comment = true))
        assertEquals(setOf(EditWarning.EXTRA_BLOCKS_NOT_KEPT), engine.warnings(item, 0..3).getOrElse { throw AssertionError(it.toString()) })
        val staged = engine.export(item, 0..3, EditMetadataPolicy.REMOVE).getOrElse { throw AssertionError(it.toString()) }
        try {
            assertEquals(EditMetadataPolicy.REMOVE, staged.metadata)
            verifyCleanImage(staged.file, ImageContainer.GIF)
            assertFalse(String(staged.file.readBytes(), Charsets.ISO_8859_1).contains("taken at home"))
            decode(staged.file).second.forEachIndexed { index, picture -> assertArrayEquals(expected(index), picture) }
        } finally {
            engine.discard(staged)
        }
    }

    @Test fun aSourceChangedSinceOpeningIsRefusedAndLeavesNoStagedFile() = runBlocking {
        val item = insert(fixture())
        val before = staging.listFiles()?.size ?: 0
        checkNotNull(resolver.openOutputStream(uri(item), "wt")).use { it.write(fixture(comment = true)) }
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(item, 1..3, EditMetadataPolicy.KEEP).leftOrNull()?.failure)
        assertEquals(EditFailure.SOURCE_CHANGED, engine.warnings(item, 1..3).leftOrNull()?.failure)
        assertEquals(before, staging.listFiles()?.size ?: 0)
        val fresh = checkNotNull(tile(uri(item)))
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(fresh, 0..9, EditMetadataPolicy.KEEP).leftOrNull()?.failure)
        assertEquals(EditFailure.UNSUPPORTED, engine.export(fresh, 2..3, EditMetadataPolicy.KEEP).leftOrNull()?.failure)
    }

    @Test fun scrubbingALongGifStaysResponsive() = runBlocking {
        val size = 480
        val random = Random(7)
        val gif = TestGif(size, size, IntArray(256) { (it * 0x010203) and 0xffffff })
        gif.frame(0, 0, size, size, IntArray(size * size) { (it / size + it % size) % 256 }, delayCs = 4, disposal = 1)
        repeat(299) { index ->
            val w = 96
            val left = random.nextInt(size - w)
            val top = random.nextInt(size - w)
            gif.frame(left, top, w, w, IntArray(w * w) { random.nextInt(256) }, delayCs = 4, disposal = if (index % 5 == 0) 3 else 1)
        }
        val bytes = gif.bytes()
        val item = insert(bytes)
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        fun timed(pictures: GifPictures, from: Int, to: Int): Long {
            pictures.picture(from)
            val start = SystemClock.elapsedRealtimeNanos()
            pictures.picture(to)
            return (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
        }
        val plain = timed(GifPictures(source, facts), 299, 290)
        val budget = minOf(48L shl 20, Runtime.getRuntime().maxMemory() / 8)
        val cached = GifPictures(source, facts, budget)
        (0 until 300).forEach { cached.picture(it) }
        val backward = listOf(290, 150, 20, 275, 3, 199).zipWithNext().map { (from, to) -> timed(cached, from, to) }
        val session = engine.open(item).getOrElse { throw AssertionError(it.toString()) }
        val seeks = try {
            waitFor { session.frame.value != null }
            val clock = AnimatedClock(session.frames)
            session.seekTo(11_999)
            waitFor(20_000) { session.frame.value?.index == 299 }
            listOf(11_000L, 2_000L, 9_500L, 40L, 6_000L, 11_960L, 600L).map { position ->
                val start = SystemClock.elapsedRealtime()
                session.seekTo(position)
                waitFor { session.frame.value?.index == clock.frameAt(position) }
                SystemClock.elapsedRealtime() - start
            }
        } finally {
            session.close()
        }
        val report = "file ${bytes.size} B, budget ${budget shr 20} MiB, canvas ${4L * size * size shr 10} KiB; " +
            "back 9 frames without cache $plain ms; backward with cache $backward ms; session seeks $seeks ms"
        Log.i("GifScrub", report)
        assertTrue(report, seeks.max() < 250)
        assertTrue(report, backward.max() <= plain + 50)
    }
}

internal class TestGif(private val width: Int, private val height: Int, global: IntArray) {
    private val out = ByteArrayOutputStream()
    private val bits = bits(global.size)

    init {
        out.write("GIF89a".toByteArray())
        word(width); word(height)
        out.write(0xf0 or (bits - 1)); out.write(0); out.write(0)
        for (index in 0 until (1 shl bits)) {
            val color = global.getOrElse(index) { 0 }
            out.write((color shr 16) and 0xff); out.write((color shr 8) and 0xff); out.write(color and 0xff)
        }
    }

    fun loop(repeats: Int) {
        out.write(0x21); out.write(0xff); out.write(11); out.write("NETSCAPE2.0".toByteArray())
        out.write(3); out.write(1); word(repeats); out.write(0)
    }

    fun comment(text: String) {
        out.write(0x21); out.write(0xfe); out.write(text.length); out.write(text.toByteArray()); out.write(0)
    }

    fun frame(left: Int, top: Int, w: Int, h: Int, indices: IntArray, delayCs: Int = 10, disposal: Int = 0, transparent: Int = -1) {
        out.write(0x21); out.write(0xf9); out.write(4)
        out.write((disposal shl 2) or if (transparent >= 0) 1 else 0)
        word(delayCs); out.write(maxOf(transparent, 0)); out.write(0)
        out.write(0x2c); word(left); word(top); word(w); word(h); out.write(0)
        GifLzwEncoder.encode(ByteArray(indices.size) { indices[it].toByte() }, indices.size, maxOf(2, bits), out)
    }

    fun bytes(): ByteArray = out.toByteArray() + 0x3b.toByte()

    private fun word(value: Int) { out.write(value and 0xff); out.write(value shr 8) }

    private companion object {
        fun bits(colors: Int): Int {
            var bits = 1
            while ((1 shl bits) < colors) bits++
            return bits
        }
    }
}
