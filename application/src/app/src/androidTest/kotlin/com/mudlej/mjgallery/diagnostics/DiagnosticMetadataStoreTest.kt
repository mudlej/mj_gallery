package com.mudlej.mjgallery.diagnostics

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class DiagnosticMetadataStoreTest {
    @Test
    fun metadataRewriteReservesAtomicBackupAndRejectsOneByteOverCap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "diagnostic-metadata-${System.nanoTime()}").apply { mkdirs() }
        try {
            val metadataFile = File(directory, "metadata.bin")
            val store = DiagnosticMetadataStore(metadataFile)
            val metadata = metadata(wallHighWaterMillis = 1)
            store.write(metadata)
            assertEquals(DiagnosticMetadata.MAX_SERIALIZED_BYTES.toLong(), metadataFile.length())

            val fillerLength =
                DiagnosticStorageBudget.MAX_TOTAL_BYTES -
                    DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES -
                    directory.listFiles()!!.sumOf(File::length)
            File(directory, "quota-filler").writeBytes(ByteArray(fillerLength.toInt()))
            val beforeRewrite = metadataFile.readBytes()

            var observedTransientBytes = 0L
            val rewriteStore = DiagnosticMetadataStore(metadataFile) {
                observedTransientBytes = directory.listFiles()!!.sumOf(File::length)
            }
            rewriteStore.write(metadata(wallHighWaterMillis = 2))

            assertTrue(
                directory.listFiles()!!.sumOf(File::length) <=
                    DiagnosticStorageBudget.MAX_TOTAL_BYTES -
                    DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES,
            )
            assertEquals(DiagnosticStorageBudget.MAX_TOTAL_BYTES, observedTransientBytes)
            File(directory, "one-byte-over").writeBytes(byteArrayOf(1))
            val committed = metadataFile.readBytes()
            try {
                rewriteStore.write(metadata(wallHighWaterMillis = 3))
                fail("Metadata rewrite exceeded the declared persistent plus transient cap")
            } catch (_: IOException) {
                Unit
            }
            assertArrayEquals(committed, metadataFile.readBytes())
            assertTrue(!beforeRewrite.contentEquals(committed))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun pendingClearMarkerSurvivesAtomicMetadataRoundTrip() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "diagnostic-metadata-clear-${System.nanoTime()}").apply { mkdirs() }
        try {
            val store = DiagnosticMetadataStore(File(directory, "metadata.bin"))
            store.write(metadata(wallHighWaterMillis = 4).copy(clearPending = true))

            val loaded = store.read()

            assertTrue(loaded is MetadataReadResult.Valid)
            assertTrue((loaded as MetadataReadResult.Valid).metadata.clearPending)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun metadata(wallHighWaterMillis: Long) = DiagnosticMetadata(
        epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { 1 },
        hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { 2 },
        wallHighWaterMillis = wallHighWaterMillis,
        exitFingerprints = List(DiagnosticMetadata.MAX_EXIT_FINGERPRINTS) { index ->
            ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { index.toByte() }
        },
    )
}
