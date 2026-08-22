package com.mudlej.mjgallery.diagnostics

import android.util.AtomicFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

internal data class DiagnosticMetadata(
    val epochBytes: ByteArray,
    val hmacKey: ByteArray,
    val wallHighWaterMillis: Long,
    val exitFingerprints: List<ByteArray>,
    val clearPending: Boolean = false,
) {
    init {
        require(epochBytes.size == EPOCH_BYTES)
        require(hmacKey.size == HMAC_KEY_BYTES)
        require(wallHighWaterMillis >= 0)
        require(exitFingerprints.size <= MAX_EXIT_FINGERPRINTS)
        require(exitFingerprints.all { it.size == EXIT_FINGERPRINT_BYTES })
    }

    val epochTag: String
        get() = Base64.getUrlEncoder().withoutPadding().encodeToString(epochBytes)

    val tokenEpoch: Long
        get() = ByteBuffer.wrap(epochBytes, 0, Long.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .long and Long.MAX_VALUE

    fun containsFingerprint(fingerprint: ByteArray): Boolean =
        exitFingerprints.any { it.contentEquals(fingerprint) }

    fun withFingerprint(fingerprint: ByteArray): DiagnosticMetadata {
        require(fingerprint.size == EXIT_FINGERPRINT_BYTES)
        val retained = (exitFingerprints.filterNot { it.contentEquals(fingerprint) } + listOf(fingerprint.copyOf()))
            .takeLast(MAX_EXIT_FINGERPRINTS)
        return copy(exitFingerprints = retained)
    }

    fun withFingerprints(fingerprints: Iterable<ByteArray>): DiagnosticMetadata {
        var updated = this
        fingerprints.forEach { updated = updated.withFingerprint(it) }
        return updated
    }

    fun hasSameCursor(other: DiagnosticMetadata): Boolean =
        exitFingerprints.size == other.exitFingerprints.size &&
            exitFingerprints.indices.all { exitFingerprints[it].contentEquals(other.exitFingerprints[it]) }

    companion object {
        const val EPOCH_BYTES = 16
        const val HMAC_KEY_BYTES = 32
        const val EXIT_FINGERPRINT_BYTES = 32
        const val MAX_EXIT_FINGERPRINTS = 64
        const val MAX_SERIALIZED_BYTES =
            8L +
                1L + EPOCH_BYTES +
                1L + HMAC_KEY_BYTES +
                8L +
                1L +
                1L + MAX_EXIT_FINGERPRINTS * EXIT_FINGERPRINT_BYTES
    }
}


internal sealed interface MetadataReadResult {
    data class Valid(val metadata: DiagnosticMetadata) : MetadataReadResult
    data object Missing : MetadataReadResult
    data object Invalid : MetadataReadResult
    data class Unavailable(val cause: IOException) : MetadataReadResult
}

internal class DiagnosticMetadataStore(
    private val file: File,
    private val beforeAtomicCommit: () -> Unit = {},
) {
    private val atomicFile = AtomicFile(file)

    fun read(): MetadataReadResult {
        val stream = try {
            atomicFile.openRead()
        } catch (_: FileNotFoundException) {
            return MetadataReadResult.Missing
        } catch (error: IOException) {
            return MetadataReadResult.Unavailable(error)
        }

        return try {
            DataInputStream(BufferedInputStream(stream)).use { input ->
                if (input.readInt() != MAGIC) return MetadataReadResult.Invalid
                val schemaVersion = input.readInt()
                if (schemaVersion != SCHEMA_VERSION && schemaVersion != LEGACY_SCHEMA_VERSION) {
                    return MetadataReadResult.Invalid
                }
                val epochLength = input.readUnsignedByte()
                if (epochLength != DiagnosticMetadata.EPOCH_BYTES) return MetadataReadResult.Invalid
                val epoch = ByteArray(epochLength).also(input::readFully)
                val keyLength = input.readUnsignedByte()
                if (keyLength != DiagnosticMetadata.HMAC_KEY_BYTES) return MetadataReadResult.Invalid
                val key = ByteArray(keyLength).also(input::readFully)
                val highWater = input.readLong()
                if (highWater < 0) return MetadataReadResult.Invalid
                val clearPending = schemaVersion >= SCHEMA_VERSION && input.readBoolean()
                val fingerprintCount = input.readUnsignedByte()
                if (fingerprintCount > DiagnosticMetadata.MAX_EXIT_FINGERPRINTS) return MetadataReadResult.Invalid
                val fingerprints = ArrayList<ByteArray>(fingerprintCount)
                repeat(fingerprintCount) {
                    fingerprints += ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES).also(input::readFully)
                }
                if (input.read() != -1) return MetadataReadResult.Invalid
                MetadataReadResult.Valid(DiagnosticMetadata(epoch, key, highWater, fingerprints, clearPending))
            }
        } catch (_: EOFException) {
            MetadataReadResult.Invalid
        } catch (_: IllegalArgumentException) {
            MetadataReadResult.Invalid
        } catch (error: IOException) {
            MetadataReadResult.Unavailable(error)
        }
    }

    @Throws(IOException::class)
    fun write(metadata: DiagnosticMetadata) {
        val parent = file.parentFile ?: throw IOException("Diagnostic metadata has no parent directory")
        if (!parent.isDirectory && (parent.exists() || !parent.mkdirs())) {
            throw IOException("Diagnostic directory unavailable")
        }
        val entries = parent.listFiles()
            ?: throw IOException("Unable to enumerate diagnostic storage")
        val currentBytes = entries.sumOf(File::length)
        if (currentBytes > DiagnosticStorageBudget.MAX_TOTAL_BYTES - DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES) {
            throw IOException("Diagnostic metadata write would exceed storage quota")
        }

        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            val output = DataOutputStream(BufferedOutputStream(stream))
            output.writeInt(MAGIC)
            output.writeInt(SCHEMA_VERSION)
            output.writeByte(metadata.epochBytes.size)
            output.write(metadata.epochBytes)
            output.writeByte(metadata.hmacKey.size)
            output.write(metadata.hmacKey)
            output.writeLong(metadata.wallHighWaterMillis)
            output.writeBoolean(metadata.clearPending)
            output.writeByte(metadata.exitFingerprints.size)
            metadata.exitFingerprints.forEach(output::write)
            output.flush()
            check(output.size() <= DiagnosticMetadata.MAX_SERIALIZED_BYTES)
            stream.fd.sync()
            beforeAtomicCommit()
            atomicFile.finishWrite(stream)
            stream = null
        } catch (error: IOException) {
            stream?.let(atomicFile::failWrite)
            throw error
        } catch (error: RuntimeException) {
            stream?.let(atomicFile::failWrite)
            throw error
        }
    }

    companion object {
        private const val MAGIC = 0x4D4A4447
        private const val LEGACY_SCHEMA_VERSION = 1
        private const val SCHEMA_VERSION = 2
    }
}

internal object DiagnosticStorageBudget {
    const val MAX_TOTAL_BYTES = 1024L * 1024L
    const val METADATA_WRITE_RESERVE_BYTES = DiagnosticMetadata.MAX_SERIALIZED_BYTES
}
