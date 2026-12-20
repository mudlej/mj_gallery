package com.mudlej.mjgallery.diagnostics

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class DiagnosticExportFacts(
    val appVersion: SafeIdentifier,
    val buildType: SafeIdentifier,
    val androidSdk: Int,
    val manufacturer: SafeIdentifier,
    val model: SafeIdentifier,
    val supportedAbis: List<SafeIdentifier>,
)

internal sealed interface ExportWriteResult {
    data class Success(val file: File) : ExportWriteResult
    data object TooLarge : ExportWriteResult
    data class Unavailable(val cause: IOException) : ExportWriteResult
}

internal class DiagnosticExportWriter(
    private val exportDirectory: File,
    private val revokeReadGrant: (File) -> Unit = {},
    private val listFiles: (File) -> Array<File>? = { it.listFiles() },
    private val deleteFile: (File) -> Boolean = { it.delete() },
) {
    fun cleanup(nowWallMillis: Long) {
        if (!exportDirectory.exists()) return
        val entries = listFiles(exportDirectory) ?: return
        entries.forEach { file ->
            val expired = !DiagnosticExportAccess.isWithinLifetime(file.lastModified(), nowWallMillis) ||
                file.extension !in setOf("zip", "tmp")
            if (expired) {
                try {
                    deleteChecked(file)
                } catch (_: IOException) {
                }
            }
        }
    }

    @Throws(IOException::class)
    fun clearAll() {
        if (!exportDirectory.exists()) return
        val entries = listFiles(exportDirectory)
            ?: throw IOException("Unable to enumerate diagnostic exports")
        entries.forEach(::deleteChecked)
    }

    @Throws(IOException::class)
    fun discard(exportId: SafeIdentifier) {
        deleteChecked(File(exportDirectory, "diagnostic-${exportId.value}.zip"))
    }

    fun write(
        exportId: SafeIdentifier,
        snapshot: DiagnosticStorageSnapshot,
        facts: DiagnosticExportFacts,
        createdAtEpochMillis: Long = System.currentTimeMillis(),
    ): ExportWriteResult {
        if (!exportDirectory.isDirectory && (exportDirectory.exists() || !exportDirectory.mkdirs())) {
            return ExportWriteResult.Unavailable(IOException("Diagnostic export directory unavailable"))
        }
        val temporary = File(exportDirectory, "diagnostic-${exportId.value}.tmp")
        val destination = File(exportDirectory, "diagnostic-${exportId.value}.zip")
        if (temporary.exists() || destination.exists()) {
            return ExportWriteResult.Unavailable(IOException("Diagnostic export request was already used"))
        }

        return try {
            FileOutputStream(temporary).use { fileOutput ->
                val bounded = BoundedOutputStream(fileOutput, MAX_EXPORT_BYTES)
                ZipOutputStream(bounded, Charsets.UTF_8).use { zip ->
                    zip.setLevel(Deflater.BEST_COMPRESSION)
                    DiagnosticExportReview.includedCategories.forEach { category ->
                        entry(zip, category.zipEntryName, includedContent(category, snapshot, facts))
                    }
                    zip.finish()
                    zip.flush()
                    fileOutput.fd.sync()
                }
            }
            if (!temporary.renameTo(destination)) throw IOException("Unable to finish diagnostic export")
            if (!destination.setLastModified(createdAtEpochMillis)) {
                throw IOException("Unable to timestamp diagnostic export")
            }
            ExportWriteResult.Success(destination)
        } catch (_: ExportSizeExceededException) {
            temporary.delete()
            destination.delete()
            ExportWriteResult.TooLarge
        } catch (error: IOException) {
            temporary.delete()
            destination.delete()
            ExportWriteResult.Unavailable(error)
        }
    }

    @Throws(IOException::class)
    private fun deleteChecked(file: File) {
        if (file.extension == "zip") revokeReadGrant(file)
        if (!deleteFile(file) && file.exists()) {
            throw IOException("Unable to remove diagnostic export")
        }
    }

    private fun entry(zip: ZipOutputStream, name: String, content: String) {
        val entry = ZipEntry(name).apply {
            time = DETERMINISTIC_ZIP_TIME_MILLIS
            comment = null
            extra = null
        }
        zip.putNextEntry(entry)
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
    private fun includedContent(
        category: DiagnosticExportIncludedCategory,
        snapshot: DiagnosticStorageSnapshot,
        facts: DiagnosticExportFacts,
    ): String = when (category) {
        DiagnosticExportIncludedCategory.MANIFEST -> manifest(snapshot)
        DiagnosticExportIncludedCategory.STRUCTURED_EVENTS ->
            snapshot.validLines.joinToString(
                separator = "\n",
                postfix = if (snapshot.validLines.isEmpty()) "" else "\n",
            )
        DiagnosticExportIncludedCategory.SANITIZED_PROCESS_EXIT_EVIDENCE ->
            filtered(snapshot, "\"code\":\"process_exit\"")
        DiagnosticExportIncludedCategory.UNRESOLVED_OPERATION_PHASES ->
            filtered(snapshot, "\"phase\":\"unresolved\"")
        DiagnosticExportIncludedCategory.ALLOWLISTED_APP_BUILD_DEVICE_FACTS -> factsJson(facts)
        DiagnosticExportIncludedCategory.EXPORT_REVIEW_DECLARATION -> reviewDeclaration()
    }

    private fun reviewDeclaration(): String = buildString {
        appendLine("Included ZIP categories:")
        DiagnosticExportReview.includedCategories.forEach { category ->
            appendLine("- ${category.name}: ${category.zipEntryName} — ${category.declaration}")
        }
        appendLine("Excluded sensitive categories:")
        DiagnosticExportReview.excludedCategories.forEach { category ->
            appendLine("- ${category.name}: ${category.declaration}")
        }
    }


    private fun filtered(snapshot: DiagnosticStorageSnapshot, marker: String): String =
        snapshot.validLines.asSequence()
            .filter { marker in it }
            .joinToString(separator = "\n", postfix = if (snapshot.validLines.any { marker in it }) "\n" else "")

    private fun manifest(snapshot: DiagnosticStorageSnapshot): String = buildString {
        appendLine("MJ Gallery local diagnostic export")
        appendLine("schema: 1")
        appendLine("authority: non-authoritative observability only")
        appendLine("records: ${snapshot.validRecords}")
        appendLine("retained-bytes: ${snapshot.bytes}")
        appendLine("oldest-wall-ms: ${snapshot.oldestWallTimeMillis ?: 0}")
        appendLine("newest-wall-ms: ${snapshot.newestWallTimeMillis ?: 0}")
        appendLine("See review.txt before sharing.")
    }

    private fun factsJson(facts: DiagnosticExportFacts): String = buildString {
        append("{\"schema\":1")
        append(",\"app_version\":\"").append(facts.appVersion.value).append('"')
        append(",\"build_type\":\"").append(facts.buildType.value).append('"')
        append(",\"android_sdk\":").append(facts.androidSdk.coerceAtLeast(0))
        append(",\"manufacturer\":\"").append(facts.manufacturer.value).append('"')
        append(",\"model\":\"").append(facts.model.value).append('"')
        append(",\"abis\":[")
        facts.supportedAbis.take(MAX_ABIS).forEachIndexed { index, abi ->
            if (index > 0) append(',')
            append('"').append(abi.value).append('"')
        }
        append("]}")
    }

    private class BoundedOutputStream(
        output: OutputStream,
        private val maximumBytes: Long,
    ) : FilterOutputStream(output) {
        private var written = 0L

        override fun write(value: Int) {
            reserve(1)
            out.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            reserve(length.toLong())
            out.write(buffer, offset, length)
        }

        private fun reserve(bytes: Long) {
            if (bytes < 0 || written > maximumBytes - bytes) throw ExportSizeExceededException()
            written += bytes
        }
    }

    private class ExportSizeExceededException : IOException()

    companion object {
        const val MAX_EXPORT_BYTES = 2L * 1024L * 1024L
        const val EXPORT_LIFETIME_MILLIS = DIAGNOSTIC_EXPORT_LIFETIME_MILLIS
        internal const val CLOCK_TOLERANCE_MILLIS = DIAGNOSTIC_EXPORT_CLOCK_TOLERANCE_MILLIS
        private const val DETERMINISTIC_ZIP_TIME_MILLIS = 315532800000L
        private const val MAX_ABIS = 8
    }
}

internal object DiagnosticExportAccess {
    fun isWithinLifetime(lastModifiedMillis: Long, nowWallMillis: Long): Boolean =
        lastModifiedMillis > 0L &&
            lastModifiedMillis > nowWallMillis - DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS &&
            lastModifiedMillis <= nowWallMillis + DiagnosticExportWriter.CLOCK_TOLERANCE_MILLIS
}
