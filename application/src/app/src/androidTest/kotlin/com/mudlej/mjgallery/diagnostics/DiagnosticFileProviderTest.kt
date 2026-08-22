package com.mudlej.mjgallery.diagnostics

import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException

@RunWith(AndroidJUnit4::class)
class DiagnosticFileProviderTest {
    @Test
    fun providerIsDedicatedNonExportedReadOnlyAndChooserUsesClipData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exportDirectory = File(context.cacheDir, LocalDiagnosticRecorder.EXPORT_DIRECTORY).apply { mkdirs() }
        val export = File(exportDirectory, "diagnostic-test.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val request = DiagnosticShareRequestFactory.create(context, export)
        val send = IntentCompat.getParcelableExtra(
            request.chooserIntent,
            Intent.EXTRA_INTENT,
            Intent::class.java,
        )
        assertNotNull(send)
        assertEquals(Intent.ACTION_CHOOSER, request.chooserIntent.action)
        assertEquals(Intent.ACTION_SEND, send!!.action)
        assertEquals(DiagnosticShareRequestFactory.MIME_TYPE, send.type)
        assertEquals(
            request.contentUri,
            IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, android.net.Uri::class.java),
        )
        assertEquals(request.contentUri, send.clipData!!.getItemAt(0).uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)

        @Suppress("DEPRECATION")
        val provider = context.packageManager.resolveContentProvider(
            request.contentUri.authority!!,
            0,
        )!!
        assertEquals(DiagnosticFileProvider::class.java.name, provider.name)
        assertFalse(provider.exported)
        context.contentResolver.openFileDescriptor(request.contentUri, "r")!!.use { descriptor ->
            assertTrue(descriptor.statSize >= 0)
        }
        assertThrows(FileNotFoundException::class.java) {
            context.contentResolver.openFileDescriptor(request.contentUri, "w")
        }
    }

    @Test
    fun providerDeniesExpiredAndFutureInvalidExportsWithoutWaiting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exportDirectory = File(context.cacheDir, LocalDiagnosticRecorder.EXPORT_DIRECTORY).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val expired = File(exportDirectory, "diagnostic-expired.zip").apply {
            writeBytes(byteArrayOf(1))
        }
        val future = File(exportDirectory, "diagnostic-future.zip").apply {
            writeBytes(byteArrayOf(2))
        }
        val expiredUri = DiagnosticShareRequestFactory.create(context, expired).contentUri
        val futureUri = DiagnosticShareRequestFactory.create(context, future).contentUri
        expired.setLastModified(now - DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS - 1)
        future.setLastModified(now + DiagnosticExportWriter.CLOCK_TOLERANCE_MILLIS + 60_000)

        assertThrows(FileNotFoundException::class.java) {
            context.contentResolver.openFileDescriptor(expiredUri, "r")
        }
        assertThrows(FileNotFoundException::class.java) {
            context.contentResolver.openFileDescriptor(futureUri, "r")
        }
    }

    @Test
    fun shareRequestRejectsExpiredMissingAndUnreadableArchivesBeforeLaunchingChooser() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exportDirectory = File(context.cacheDir, LocalDiagnosticRecorder.EXPORT_DIRECTORY).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val expiredFile = File(exportDirectory, "diagnostic-expired-share.zip").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS - 1)
        }
        val missingFile = File(exportDirectory, "diagnostic-missing-share.zip").apply { delete() }
        val unreadableFile = File(exportDirectory, "diagnostic-unreadable-share.zip").apply {
            writeBytes(byteArrayOf(2))
        }
        val expiredExport = DiagnosticExport(
            handle = DiagnosticExportHandle.create("expired-share").getOrNull()!!,
            createdAtEpochMillis = 0,
            expiresAtEpochMillis = now - 1,
            byteCount = 1,
            eventCount = 0,
            review = DiagnosticExportReview,
        )

        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticShareRequestFactory.create(context, expiredExport)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticShareRequestFactory.create(context, expiredFile)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticShareRequestFactory.create(context, missingFile)
        }
        assertTrue(unreadableFile.setReadable(false, false))
        try {
            assertFalse(unreadableFile.canRead())
            assertThrows(IllegalArgumentException::class.java) {
                DiagnosticShareRequestFactory.create(context, unreadableFile)
            }
        } finally {
            unreadableFile.setReadable(true, true)
            unreadableFile.delete()
        }
    }

    @Test
    fun providerCannotCreateUriOutsideDiagnosticExports() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val hostile = File(context.cacheDir, "secret.jpg").apply { writeText("private") }

        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, context.packageName + ".diagnostics", hostile)
        }
    }
}
