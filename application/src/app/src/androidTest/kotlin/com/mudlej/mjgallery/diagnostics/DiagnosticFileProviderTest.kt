package com.mudlej.mjgallery.diagnostics

import android.content.Intent
import android.content.ContextWrapper
import arrow.core.Either
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.MjGalleryApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class DiagnosticFileProviderTest {
    @Test
    fun providerIsDedicatedNonExportedReadOnlyAndChooserUsesClipData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val exportDirectory = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY).apply { mkdirs() }
        val export = File(exportDirectory, "diagnostic-test.zip").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val request = shareRequest(context, export)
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
        val exportDirectory = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val expired = File(exportDirectory, "diagnostic-expired.zip").apply {
            writeBytes(byteArrayOf(1))
        }
        val future = File(exportDirectory, "diagnostic-future.zip").apply {
            writeBytes(byteArrayOf(2))
        }
        val expiredUri = shareRequest(context, expired).contentUri
        val futureUri = shareRequest(context, future).contentUri
        expired.setLastModified(now - DIAGNOSTIC_EXPORT_LIFETIME_MILLIS - 1)
        future.setLastModified(now + DIAGNOSTIC_EXPORT_CLOCK_TOLERANCE_MILLIS + 60_000)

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
        val exportDirectory = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY).apply { mkdirs() }
        val now = System.currentTimeMillis()
        val expiredFile = File(exportDirectory, "diagnostic-expired-share.zip").apply {
            writeBytes(byteArrayOf(1))
            setLastModified(now - DIAGNOSTIC_EXPORT_LIFETIME_MILLIS - 1)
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
            shareRequest(context, expiredFile)
        }
        assertThrows(IllegalArgumentException::class.java) {
            shareRequest(context, missingFile)
        }
        assertTrue(unreadableFile.setReadable(false, false))
        try {
            assertFalse(unreadableFile.canRead())
            assertThrows(IllegalArgumentException::class.java) {
                shareRequest(context, unreadableFile)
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

    @Test
    fun shareValidatorChecksFilesOnItsOwnedDispatcherAndReturnsTypedExpectedFailure() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var cacheThread: String? = null
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext() = this

            override fun getCacheDir(): File {
                cacheThread = Thread.currentThread().name
                return super.getCacheDir()
            }
        }
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "settings-share-validation") }
        val failures = mutableListOf<DiagnosticEvent>()
        try {
            val validator = createDiagnosticShareValidator(
                context,
                executor.asCoroutineDispatcher(),
                createDiagnosticIdGenerator(),
                object : DiagnosticSink {
                    override fun record(event: DiagnosticEvent) {
                        failures += event
                    }
                },
            )
            val missing = DiagnosticExport(
                handle = DiagnosticExportHandle.create("typed-missing").getOrNull()!!,
                createdAtEpochMillis = 0,
                expiresAtEpochMillis = Long.MAX_VALUE,
                byteCount = 1,
                eventCount = 0,
                review = DiagnosticExportReview,
            )

            val result = validator.validate(missing)

            assertTrue(result is Either.Left)
            result as Either.Left
            assertEquals(
                DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
                result.value.code,
            )
            val recorded = failures.single() as DiagnosticEvent.ExternalFailure
            assertEquals(result.value.diagnosticId, recorded.diagnosticId)
            assertEquals(DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, recorded.failureCode)
            assertEquals("settings-share-validation", cacheThread)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun capabilityIssuedExportRequestCreatesExactlyOnceAndDisposalRetiresItIdempotently() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val capability = (context.applicationContext as MjGalleryApplication).diagnostics
        val request = capability.prepareExport()
        val created = capability.createExport(request)
        assertTrue(created is Either.Right)

        assertThrows(IllegalStateException::class.java) {
            runBlocking { capability.createExport(request) }
        }
        assertTrue(capability.discardExport(request) is Either.Right)
        assertTrue(capability.discardExport(request) is Either.Right)

        val disposedBeforeCreation = capability.prepareExport()
        assertTrue(capability.discardExport(disposedBeforeCreation) is Either.Right)
        assertTrue(capability.discardExport(disposedBeforeCreation) is Either.Right)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { capability.createExport(disposedBeforeCreation) }
        }
        Unit
    }

    private fun shareRequest(context: android.content.Context, file: File): DiagnosticShareRequest {
        val handle = file.name.removePrefix("diagnostic-").removeSuffix(".zip")
        return DiagnosticShareRequestFactory.create(
            context,
            DiagnosticExport(
                handle = DiagnosticExportHandle.create(handle).getOrNull()!!,
                createdAtEpochMillis = 0,
                expiresAtEpochMillis = Long.MAX_VALUE,
                byteCount = file.length(),
                eventCount = 0,
                review = DiagnosticExportReview,
            ),
        )
    }
}
