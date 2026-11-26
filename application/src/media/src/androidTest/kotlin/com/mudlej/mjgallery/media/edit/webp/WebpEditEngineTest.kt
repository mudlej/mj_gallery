package com.mudlej.mjgallery.media.edit.webp

import android.content.ContentValues
import android.graphics.ImageDecoder
import android.provider.MediaStore
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.getOrElse
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.AnimatedClock
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import com.mudlej.mjgallery.media.webp.WebpCompositor
import com.mudlej.mjgallery.media.webp.WebpFixtures
import com.mudlej.mjgallery.media.webp.WebpNative
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebpEditEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = WebpFixtures(context)
    private val engine = AndroidWebpEditEngine(context)
    private var keptForHost = 0

    @After fun cleanUp() = fixtures.cleanUp()

    private fun report(line: String) {
        Log.i("WebpTrim", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "WebpTrim $line\n") })
    }

    private fun read(file: File): WebpSource {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val animation = fixtures.open(file)
        val channel = FileInputStream(descriptor.fileDescriptor).channel
        return WebpSource(channel, WebpLayout.read(channel), animation)
    }

    @Test fun animatedFixturesProbeAndStillOrDamagedOnesAreNamed() = runBlocking {
        for (reference in fixtures.references) {
            val item = fixtures.insert(fixtures.bytes(reference.name))
            assertTrue(reference.name, engine.opens(EditSubject.Library(item)))
            val source = engine.probe(item).getOrElse { throw AssertionError("${reference.name}: $it") }
            assertEquals(reference.durations.size, source.frameCount)
            assertEquals(reference.width to reference.height, source.width to source.height)
            assertEquals("image/webp", source.mimeType)
        }
        val still = WebpNative.encodeLossless(IntArray(16) { -1 }, 4, 4)!!
        val stillItem = fixtures.insert(still)
        assertFalse(engine.opens(EditSubject.Library(stillItem)))
        assertEquals(AnimatedFailure.NOT_ANIMATED, engine.probe(stillItem).leftOrNull())
        val cut = fixtures.bytes("handmade-metadata.webp").let { it.copyOf(it.size - 40) }
        assertEquals(AnimatedFailure.MALFORMED, engine.probe(fixtures.insert(cut)).leftOrNull())
        assertEquals(AnimatedFailure.UNSUPPORTED, engine.probe(stillItem.copy(mimeType = "image/png")).leftOrNull())
    }

    @Test fun everyTrimKeepsTheSourcesFramesDelaysAndLoopAndPassesItsChecks() = runBlocking {
        for (reference in fixtures.references) {
            val item = fixtures.insert(fixtures.bytes(reference.name))
            val count = reference.durations.size
            val ranges = listOf(0 until count - 1, 1 until count, 2..count - 2, count / 2 until count)
            for (kept in ranges) for (metadata in EditMetadataPolicy.entries) {
                assertEquals(emptySet<EditWarning>(), engine.warnings(item, kept).getOrElse { throw AssertionError(it.toString()) })
                val staged = engine.export(item, kept, metadata).getOrElse { throw AssertionError("${reference.name} $kept $metadata: $it") }
                try {
                    assertEquals("image/webp", staged.mimeType)
                    assertEquals("webp", staged.extension)
                    val output = read(staged.file)
                    val facts = output.facts
                    assertEquals(kept.map { reference.durations[it] }, facts.frames.map { it.durationMs })
                    assertEquals(reference.loop, facts.loopCount)
                    val pictures = WebpCompositor(output.frames)
                    kept.forEachIndexed { index, frame ->
                        assertEquals("${reference.name} $kept frame $frame", reference.pictures[frame], WebpFixtures.hash(checkNotNull(pictures.picture(index))))
                    }
                    if (metadata == EditMetadataPolicy.REMOVE) {
                        verifyCleanImage(staged.file, ImageContainer.WEBP)
                        assertTrue(output.layout.metadata.none { it.id == "EXIF" || it.id == "XMP " })
                    } else {
                        assertEquals(read(fixtures.file(reference.name)).layout.metadata.map { it.id }, output.layout.metadata.map { it.id })
                    }
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(staged.file)) { _, info, _ -> assertTrue(info.isAnimated) }
                    keepForHost(staged.file, "${reference.name.removeSuffix(".webp")}-${kept.first}-${kept.last}-$metadata.webp")
                    (output.frames as AutoCloseable).close()
                } finally {
                    engine.discard(staged)
                }
            }
            assertArrayEquals(fixtures.bytes(reference.name), checkNotNull(context.contentResolver.openInputStream(fixtures.uri(item))).use { it.readBytes() })
        }
        report("trims kept for a host check in Download/mj-webp-trims: $keptForHost")
    }

    @Test fun aSourceChangedBeforeTheSaveIsRefused() = runBlocking {
        val item = fixtures.insert(fixtures.bytes("lossy-keyframes.webp"))
        val changed = item.copy(size = item.size + 1)
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(changed, 1..5, EditMetadataPolicy.KEEP).leftOrNull()?.failure)
    }

    @Test fun thePreviewShowsTheFrameAtEachPositionAndPausesOnTheLastKeptFrame() = runBlocking {
        val reference = fixtures.references.first { it.name == "lossy-keyframes.webp" }
        val session = engine.open(fixtures.insert(fixtures.bytes(reference.name))).getOrElse { throw AssertionError(it.toString()) }
        try {
            assertEquals(reference.durations.sum().toLong(), session.durationMs)
            val clock = AnimatedClock(session.frames)
            for (position in listOf(500L, 70L, 69L, 769L, 0L, 300L)) {
                session.seekTo(position)
                val frame = clock.frameAt(position)
                waitFor { session.frame.value?.index == frame && session.playback.value.positionMs == position }
                val bitmap = checkNotNull(session.frame.value).bitmap
                val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
                assertEquals("at $position", reference.pictures[frame], WebpFixtures.hash(pixels))
            }
            session.setRange(140, 420)
            session.play()
            waitFor { session.playback.value.playing }
            waitFor(3_000) { !session.playback.value.playing }
            assertEquals(350L, session.playback.value.positionMs)
            val strip = session.thumbnails(listOf(35_000L, 400_000L), 24)
            assertEquals(2, strip.size)
            assertEquals(32, strip[0].width)
        } finally {
            session.close()
        }
    }

    private fun keepForHost(file: File, name: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/mj-webp-trims/")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.getContentUri("external_primary"), values) ?: return
        context.contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
        keptForHost++
    }

    private fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out" }
            Thread.sleep(5)
        }
    }
}
