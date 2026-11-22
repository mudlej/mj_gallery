package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.gif.AndroidGifEditEngine
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditInboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val inbox = EditInbox(context)
    private val stills = StillFixtures(context)
    private val videos = VideoFixtures(context)
    private val slots = mutableListOf<String>()
    private val none = ImportProgress { _, _ -> }

    @After fun cleanUp() {
        runBlocking { slots.forEach { inbox.discard(it) } }
        stills.cleanUp()
        videos.cleanUp()
        stills.staging.deleteRecursively()
        videos.staging.deleteRecursively()
    }

    private fun slot() = inbox.newSlot().also(slots::add)

    private suspend fun imported(file: File): EditSubject.Imported {
        val outcome = inbox.import(Uri.fromFile(file), slot(), progress = none)
        return (outcome as? ImportOutcome.Imported ?: throw AssertionError("$outcome")).subject
    }

    private fun jpeg(): File = stills.write("inbox.jpg", 96, 64, stills.photo(96, 64, 3), Bitmap.CompressFormat.JPEG, 92).also {
        ExifInterface(it.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2022:03:04 05:06:07")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+02:00")
            saveAttributes()
        }
    }

    private fun gif(frames: Int): File = stills.file("inbox.gif").apply {
        writeBytes(java.io.ByteArrayOutputStream().apply {
            fun raw(vararg bytes: Int) = bytes.forEach(::write)
            write("GIF89a".toByteArray(Charsets.US_ASCII))
            raw(1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 255, 64, 32)
            repeat(frames) { index -> raw(0x21, 0xf9, 4, 0, 50, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, if (index % 2 == 0) 0x44 else 0x4c, 1, 0) }
            raw(0x3b)
        }.toByteArray())
    }

    @Test fun aPhotoIsCopiedIntoItsSlotSniffedNamedAndDatedFromItsOwnBytes() = runBlocking {
        val source = jpeg()
        val subject = imported(source)
        assertEquals(MediaKind.IMAGE, subject.kind)
        assertEquals("image/jpeg", subject.mimeType)
        assertEquals("$IMPORT_DEFAULT_NAME.jpg", subject.displayName)
        assertEquals(1_646_363_167_000L, subject.capturedAtMillis)
        val file = File(subject.path)
        assertEquals(EditInbox.directory(context).canonicalFile, file.canonicalFile.parentFile!!.parentFile)
        assertEquals("source.jpg", file.name)
        assertTrue(source.readBytes().contentEquals(file.readBytes()))
        assertEquals(file.length(), subject.size)
        assertEquals(file.lastModified(), subject.modifiedMillis)
    }

    @Test fun theStillEngineEditsAnImportedPhotoAndNoticesWhenItsFileChanges() = runBlocking {
        val engine = AndroidStillEditEngine(context)
        val subject = imported(jpeg())
        val session = engine.open(subject, 512, 512).value()
        assertEquals(96 to 64, session.source.width to session.source.height)
        assertFalse(EditWarning.LOCATION_NOT_READABLE in session.source.warnings)
        session.close()
        val recipe = EditRecipe(EditCrop(0, 0, 96, 64), EditOrientation(1))
        val staged = engine.export(subject, recipe, EditMetadataPolicy.KEEP).value()
        assertEquals(64 to 96, staged.width to staged.height)
        engine.discard(staged)
        File(subject.path).appendBytes(byteArrayOf(0))
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(subject, recipe, EditMetadataPolicy.KEEP).failure())
        val outside = subject.copy(path = stills.file("inbox.jpg").path)
        assertEquals(EditFailure.UNREADABLE, engine.open(outside, 512, 512).failure())
        assertEquals(EditFailure.UNREADABLE, engine.export(subject.copy(path = subject.path + "/../../x"), recipe,
            EditMetadataPolicy.KEEP).failure())
    }

    @Test fun theVideoEngineProbesAndTrimsAnImportedClip() = runBlocking {
        val engine = AndroidVideoEditEngine(context)
        val subject = imported(videos.clip("inbox.mp4", 320, 240, frames = 60))
        assertEquals(MediaKind.VIDEO, subject.kind)
        assertEquals("video/mp4", subject.mimeType)
        assertNull(engine.check(subject))
        val source = engine.open(subject).value().let { session -> session.source.also { session.close() } }
        val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height), video = VideoEdit(0, source.durationMs / 2))
        val staged = engine.export(subject, recipe, EditMetadataPolicy.KEEP) {}.value()
        assertEquals("video/mp4", staged.mimeType)
        engine.discard(staged)
    }

    @Test fun theGifEngineTrimsAnImportedGif() = runBlocking {
        val engine = AndroidGifEditEngine(context)
        val subject = imported(gif(4))
        assertEquals("image/gif", subject.mimeType)
        assertEquals(4, (engine.probe(subject).getOrNull() ?: throw AssertionError("not animated")).frameCount)
        val staged = engine.export(subject, 1..3, EditMetadataPolicy.KEEP).value()
        assertEquals("image/gif", staged.mimeType)
        engine.discard(staged)
    }

    @Test fun bytesNoEditorReadsAreRefusedAndLeaveNothing() = runBlocking {
        val cases = listOf(stills.file("x.png").apply { writeBytes(ByteArray(70_000) { (it * 7).toByte() }) },
            stills.file("y.jpg").apply { writeBytes(ByteArray(0)) },
            stills.file("z.webp").apply { writeBytes("RIFF\u0000\u0000\u0000\u0000WEBPVP8X".toByteArray() + ByteArray(64)) })
        for (file in cases) {
            val slot = slot()
            assertEquals(file.name, ImportOutcome.Refused(ImportRefusal.FORMAT), inbox.import(Uri.fromFile(file), slot, progress = none))
            assertTrue(File(EditInbox.directory(context), slot).list().isNullOrEmpty())
        }
        assertEquals(ImportOutcome.Refused(ImportRefusal.FAILED), inbox.import(Uri.fromFile(stills.file("missing")), slot(), progress = none))
    }

    @Test fun theHeadIsSniffedByTheImageSnifferAndTheMediaExtractors() {
        val jpeg = jpeg()
        val head = stills.file("head.part").apply { writeBytes(jpeg.readBytes().copyOf(16)) }
        assertEquals(MediaKind.IMAGE, headKind(head))
        val clip = videos.clip("head.mp4", 320, 240, frames = 30)
        head.writeBytes(clip.readBytes().copyOf(64 * 1024))
        assertEquals(MediaKind.VIDEO, headKind(head))
        head.writeBytes(ByteArray(64 * 1024))
        assertNull(headKind(head))
    }

    @Test fun theSweepRemovesSlotsUnusedForADayAndKeepsTheRest() = runBlocking {
        val root = EditInbox.directory(context).apply { mkdirs() }
        val old = File(root, slot()).apply { mkdirs(); File(this, "source.jpg").writeText("x"); setLastModified(System.currentTimeMillis() - 25 * 3_600_000L) }
        val kept = File(root, slot()).apply { mkdirs(); File(this, "source.jpg").writeText("x"); setLastModified(System.currentTimeMillis() - 25 * 3_600_000L) }
        val fresh = File(root, slot()).apply { mkdirs() }
        inbox.sweep(keepSlot = kept.name)
        assertFalse(old.exists())
        assertTrue(kept.exists() && fresh.exists())
        val subject = EditSubject.Imported(File(kept, "source.jpg").path, "a.jpg", MediaKind.IMAGE, "image/jpeg", 1, 1)
        inbox.touch(subject)
        inbox.sweep()
        assertTrue(kept.exists())
        assertEquals(kept.name, inbox.slotOf(subject))
    }
}
