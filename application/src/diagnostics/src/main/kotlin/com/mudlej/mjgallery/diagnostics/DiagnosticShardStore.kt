package com.mudlej.mjgallery.diagnostics


import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal data class AppendResult(
    val persisted: SeverityCounts,
    val persistedRecordCount: Int,
)

internal data class StoredProcessExitRecord(
    val fingerprint: ByteArray,
    val category: ProcessExitCategory,
    val timestampMillis: Long,
)


internal data class DiagnosticStorageSnapshot(
    val bytes: Long,
    val validRecords: Long,
    val severities: SeverityCounts,
    val oldestWallTimeMillis: Long?,
    val newestWallTimeMillis: Long?,
    val validLines: List<String>,
    val exitFingerprints: List<ByteArray> = emptyList(),
    val processExitRecords: List<StoredProcessExitRecord> = emptyList(),
    val lastProcessExit: ProcessExitCategory? = null,
)

internal class DiagnosticShardStore(
    private val directory: File,
    private val listFiles: (File) -> Array<File>? = { it.listFiles() },
    private val afterDurableAppend: () -> Unit = {},
    private val openAppendOutput: (File) -> FileOutputStream = { FileOutputStream(it, true) },
    private val syncOutput: (FileOutputStream) -> Unit = { it.fd.sync() },
) {
    @Throws(IOException::class)
    fun prepare(metadata: DiagnosticMetadata): DiagnosticStorageSnapshot {
        ensureDirectory()
        prune(metadata)
        return snapshot(metadata)
    }

    @Throws(IOException::class)
    fun append(
        metadata: DiagnosticMetadata,
        records: List<EncodedDiagnosticRecord>,
    ): AppendResult {
        if (records.isEmpty()) return AppendResult(SeverityCounts(), 0)
        ensureDirectory()
        val metadata = metadata.copy(wallHighWaterMillis = maxOf(metadata.wallHighWaterMillis, records.maxOf { it.wallTimeMillis }))

        var persisted = SeverityCounts()
        var offset = 0
        while (offset < records.size) {
            val day = shardDay(maxOf(records[offset].wallTimeMillis, metadata.wallHighWaterMillis))
            val shard = writableShard(metadata.epochTag, day, records[offset].byteCount)
            val room = (MAX_SHARD_BYTES - shard.length()).coerceAtLeast(0).toInt()
            val group = ArrayList<EncodedDiagnosticRecord>()
            var bytes = 0
            var index = offset
            while (index < records.size) {
                val candidate = records[index]
                val candidateDay = shardDay(maxOf(candidate.wallTimeMillis, metadata.wallHighWaterMillis))
                if (candidateDay != day || bytes + candidate.byteCount > room) break
                group += candidate
                bytes += candidate.byteCount
                index++
            }
            check(group.isNotEmpty())

            try {
                prune(metadata, bytes.toLong())
                when (appendGroup(shard, group)) {
                    AppendGroupResult.COMMITTED -> {
                        group.forEach { persisted = persisted.increment(it.severity) }
                        offset = index
                    }
                    AppendGroupResult.COMMITTED_CLOSE_FAILED -> {
                        group.forEach { persisted = persisted.increment(it.severity) }
                        offset = index
                        return AppendResult(persisted, offset)
                    }
                    AppendGroupResult.NOT_COMMITTED -> return AppendResult(persisted, offset)
                }
            } catch (error: IOException) {
                if (error is AppendRollbackException) throw AppendRollbackException(error.cause ?: error, offset)
                return AppendResult(persisted, offset)
            }
        }
        return AppendResult(persisted, records.size)
    }

    private fun appendGroup(
        shard: File,
        records: List<EncodedDiagnosticRecord>,
    ): AppendGroupResult {
        val existedBeforeAppend = shard.exists()
        val preAppendLength = shard.length()
        var fileOutput: FileOutputStream? = null
        var output: BufferedOutputStream? = null
        var committed = false
        var failure: Throwable? = null
        try {
            fileOutput = openAppendOutput(shard)
            output = BufferedOutputStream(fileOutput)
            records.forEach { record ->
                output.write(record.ndjson.toByteArray(Charsets.UTF_8))
                output.write('\n'.code)
            }
            output.flush()
            syncOutput(fileOutput)
            committed = true
            afterDurableAppend()
        } catch (error: Throwable) {
            failure = error
        }

        try {
            output?.close()
        } catch (closeError: Throwable) {
            failure?.addSuppressed(closeError) ?: run { failure = closeError }
        }
        try {
            fileOutput?.close()
        } catch (closeError: Throwable) {
            failure?.addSuppressed(closeError) ?: run { failure = closeError }
        }

        var rollbackFailure: Throwable? = null
        if (!committed && failure != null) {
            try {
                rollbackAppend(shard, existedBeforeAppend, preAppendLength)
            } catch (error: Throwable) {
                rollbackFailure = error
            }
        }

        rollbackFailure?.let { error ->
            throw AppendRollbackException(error).also { failure?.let(it::addSuppressed) }
        }

        val error = failure ?: return AppendGroupResult.COMMITTED
        if (error is IOException) {
            return if (committed) AppendGroupResult.COMMITTED_CLOSE_FAILED else AppendGroupResult.NOT_COMMITTED
        }
        throw error
    }

    @Throws(IOException::class)
    private fun rollbackAppend(shard: File, existedBeforeAppend: Boolean, preAppendLength: Long) {
        if (!existedBeforeAppend) {
            if (!shard.delete() && shard.exists()) throw IOException("Unable to roll back diagnostic append")
            return
        }
        java.io.RandomAccessFile(shard, "rw").use { file ->
            file.setLength(preAppendLength)
            file.fd.sync()
        }
    }

    private enum class AppendGroupResult {
        COMMITTED,
        COMMITTED_CLOSE_FAILED,
        NOT_COMMITTED,
    }

    class AppendRollbackException(cause: Throwable, val committedRecords: Int = 0) :
        IOException("Unable to roll back diagnostic append", cause)

    @Throws(IOException::class)
    fun snapshot(metadata: DiagnosticMetadata): DiagnosticStorageSnapshot {
        ensureDirectory()
        var severities = SeverityCounts()
        val validLines = ArrayList<String>()
        val exitFingerprints = ArrayList<ByteArray>()
        val processExitRecords = ArrayList<StoredProcessExitRecord>()
        var bytes = 0L
        var oldest: Long? = null
        var newest: Long? = null
        var newestExitWall: Long? = null
        var lastProcessExit: ProcessExitCategory? = null
        currentEpochShards(metadata.epochTag).forEach { shard ->
            bytes += shard.length()
            readBoundedLines(shard) { line ->
                if (isValidEncodedLine(line)) {
                    severities = when {
                        "\"severity\":\"error\"" in line -> severities.increment(EncodedSeverity.ERROR)
                        "\"severity\":\"warning\"" in line -> severities.increment(EncodedSeverity.WARNING)
                        else -> severities.increment(EncodedSeverity.INFO)
                    }
                    validLines += line
                    val exitFingerprint = exitFingerprint(line)
                    exitFingerprint?.let { fingerprint ->
                        val previousIndex = exitFingerprints.indexOfFirst { it.contentEquals(fingerprint) }
                        if (previousIndex >= 0) exitFingerprints.removeAt(previousIndex)
                        if (exitFingerprints.size == DiagnosticMetadata.MAX_EXIT_FINGERPRINTS) {
                            exitFingerprints.removeAt(0)
                        }
                        exitFingerprints += fingerprint
                    }
                    val wall = WALL_FIELD.find(line)?.groupValues?.get(1)?.toLongOrNull()
                    if (wall != null) {
                        oldest = oldest?.let { minOf(it, wall) } ?: wall
                        newest = newest?.let { maxOf(it, wall) } ?: wall
                        exitCategory(line)?.let { category ->
                            exitFingerprint?.let { fingerprint ->
                                processExitRecords += StoredProcessExitRecord(
                                    fingerprint = fingerprint,
                                    category = category,
                                    timestampMillis = wall,
                                )
                            }
                            val currentNewestExitWall = newestExitWall
                            if (currentNewestExitWall == null || wall > currentNewestExitWall) {
                                newestExitWall = wall
                                lastProcessExit = category
                            }
                        }
                    }
                }
            }
        }
        return DiagnosticStorageSnapshot(
            bytes = bytes,
            validRecords = validLines.size.toLong(),
            severities = severities,
            oldestWallTimeMillis = oldest,
            newestWallTimeMillis = newest,
            validLines = validLines,
            exitFingerprints = exitFingerprints,
            processExitRecords = processExitRecords,
            lastProcessExit = lastProcessExit,
        )
    }

    @Throws(IOException::class)
    fun deleteOtherEpochShards(retainedEpoch: String) {
        if (!directory.exists()) return
        val entries = listFiles(directory)
            ?: throw IOException("Unable to enumerate diagnostic storage")
        entries.filter { file ->
            file.name.startsWith(SHARD_PREFIX) && parseShardName(file.name)?.epoch != retainedEpoch
        }.forEach { file ->
            if (!file.delete() && file.exists()) throw IOException("Unable to remove pre-clear diagnostic shard")
        }
    }

    @Throws(IOException::class)
    private fun prune(metadata: DiagnosticMetadata, requiredBytes: Long = 0L) {
        val highWaterDay = shardDay(metadata.wallHighWaterMillis)
        val oldestDay = highWaterDay.minusDays(RETENTION_DAYS - 1)
        val all = listFiles(directory)?.toList()
            ?: throw IOException("Unable to enumerate diagnostic storage")
        all.filter { it.name.startsWith(SHARD_PREFIX) }.forEach { file ->
            val parsed = parseShardName(file.name)
            val invalid = parsed == null ||
                parsed.epoch != metadata.epochTag ||
                parsed.day.isAfter(highWaterDay) ||
                parsed.day.isBefore(oldestDay) ||
                file.length() > MAX_SHARD_BYTES ||
                !isReadableShard(file)
            if (invalid && !file.delete() && file.exists()) {
                throw IOException("Unable to prune invalid diagnostic shard")
            }
        }

        val retained = currentEpochShards(metadata.epochTag).sortedWith(SHARD_ORDER).toMutableList()
        var persistentBytes = listFiles(directory)?.sumOf(File::length)
            ?: throw IOException("Unable to enumerate diagnostic storage")
        val availableBeforeGrowth =
            DiagnosticStorageBudget.MAX_TOTAL_BYTES -
                DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES -
                requiredBytes
        while (persistentBytes > availableBeforeGrowth && retained.isNotEmpty()) {
            val oldest = retained.removeAt(0)
            val length = oldest.length()
            if (!oldest.delete() && oldest.exists()) throw IOException("Unable to enforce diagnostic quota")
            persistentBytes -= length
        }
        if (persistentBytes > availableBeforeGrowth) {
            throw IOException("Diagnostic metadata and reserved append exceed quota")
        }
    }

    private fun writableShard(epoch: String, day: LocalDate, recordBytes: Int): File {
        require(recordBytes <= EncodedDiagnosticRecord.MAX_RECORD_BYTES)
        val matching = currentEpochShards(epoch)
            .mapNotNull { file -> parseShardName(file.name)?.takeIf { it.day == day }?.let { it.index to file } }
            .sortedBy { it.first }
        val last = matching.lastOrNull()
        if (last != null && last.second.length() + recordBytes <= MAX_SHARD_BYTES && hasCompleteTail(last.second)) {
            return last.second
        }
        val nextIndex = (last?.first ?: -1) + 1
        return File(directory, "$SHARD_PREFIX${epoch}_${day}_$nextIndex.ndjson")
    }

    private fun currentEpochShards(epoch: String): List<File> {
        val files = listFiles(directory)
            ?: throw IOException("Unable to enumerate diagnostic storage")
        return files
            .filter { parseShardName(it.name)?.epoch == epoch }
            .sortedWith(SHARD_ORDER)
    }

    private fun ensureDirectory() {
        if (directory.isDirectory) return
        if (directory.exists() || !directory.mkdirs()) throw IOException("Diagnostic directory unavailable")
    }

    private fun isReadableShard(file: File): Boolean = try {
        FileInputStream(file).use { input -> input.read() }
        true
    } catch (_: IOException) {
        false
    }

    private fun hasCompleteTail(file: File): Boolean {
        if (file.length() == 0L) return true
        return try {
            java.io.RandomAccessFile(file, "r").use { input ->
                input.seek(input.length() - 1)
                input.read() == '\n'.code
            }
        } catch (_: IOException) {
            false
        }
    }

    @Throws(IOException::class)
    private fun readBoundedLines(file: File, consume: (String) -> Unit) {
        BufferedInputStream(FileInputStream(file)).use { input ->
            val buffer = ByteArray(EncodedDiagnosticRecord.MAX_RECORD_BYTES)
            var length = 0
            var oversized = false
            while (true) {
                val byte = input.read()
                if (byte == -1) break
                if (byte == '\n'.code) {
                    if (!oversized && length > 0) {
                        consume(buffer.copyOf(length).toString(Charsets.UTF_8))
                    }
                    length = 0
                    oversized = false
                } else if (!oversized) {
                    if (length == buffer.size) oversized = true else buffer[length++] = byte.toByte()
                }
            }
        }
    }

    private fun isValidEncodedLine(line: String): Boolean {
        val structurallyValid =
            line.length <= EncodedDiagnosticRecord.MAX_RECORD_BYTES &&
                line.startsWith("{\"schema\":1,") &&
                line.endsWith('}') &&
                SAFE_LINE.matches(line) &&
                CODE_FIELD.containsMatchIn(line) &&
                SEVERITY_FIELD.containsMatchIn(line) &&
                WALL_FIELD.containsMatchIn(line) &&
                KEY_FIELD.findAll(line).all { it.groupValues[1] in ALLOWED_KEYS }
        val processExit = PROCESS_EXIT_CODE_FIELD.containsMatchIn(line)
        return structurallyValid &&
            (!processExit || (exitFingerprint(line) != null && exitCategory(line) != null))
    }

    private fun exitFingerprint(line: String): ByteArray? {
        if (!PROCESS_EXIT_CODE_FIELD.containsMatchIn(line)) return null
        val encoded = EXIT_FINGERPRINT_FIELD.find(line)?.groupValues?.get(1) ?: return null
        return try {
            Base64.getUrlDecoder().decode(encoded).takeIf { bytes ->
                bytes.size == DiagnosticMetadata.EXIT_FINGERPRINT_BYTES &&
                    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == encoded
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun exitCategory(line: String): ProcessExitCategory? {
        if (!PROCESS_EXIT_CODE_FIELD.containsMatchIn(line)) return null
        return when (EXIT_CATEGORY_FIELD.find(line)?.groupValues?.get(1)) {
            "crash" -> ProcessExitCategory.CRASH
            "native_crash" -> ProcessExitCategory.NATIVE_CRASH
            "anr" -> ProcessExitCategory.ANR
            "low_memory" -> ProcessExitCategory.LOW_MEMORY
            "resource_limit" -> ProcessExitCategory.RESOURCE_LIMIT
            "signal" -> ProcessExitCategory.SIGNAL
            "permission_change" -> ProcessExitCategory.PERMISSION_CHANGE
            "app_update" -> ProcessExitCategory.APP_UPDATE
            "user_requested" -> ProcessExitCategory.USER_REQUESTED
            "dependency_died" -> ProcessExitCategory.DEPENDENCY_DIED
            "startup_failure" -> ProcessExitCategory.STARTUP_FAILURE
            "other" -> ProcessExitCategory.OTHER
            else -> null
        }
    }

    private data class ShardName(val epoch: String, val day: LocalDate, val index: Int)

    private fun parseShardName(name: String): ShardName? {
        val match = SHARD_NAME.matchEntire(name) ?: return null
        return try {
            ShardName(match.groupValues[1], LocalDate.parse(match.groupValues[2]), match.groupValues[3].toInt())
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun shardDay(wallMillis: Long): LocalDate =
        Instant.ofEpochMilli(wallMillis.coerceAtLeast(0)).atZone(ZoneOffset.UTC).toLocalDate()

    companion object {
        const val MAX_SHARD_BYTES = 256L * 1024L
        const val MAX_PERSISTENT_BYTES = DiagnosticStorageBudget.MAX_TOTAL_BYTES
        const val RETENTION_DAYS = 7L
        private const val SHARD_PREFIX = "shard_"
        private val SHARD_NAME = Regex("shard_([A-Za-z0-9_-]{22})_(\\d{4}-\\d{2}-\\d{2})_(\\d+)\\.ndjson")
        private val CODE_FIELD = Regex(
            "\\\"code\\\":\\\"(?:external_failure|operation_transition|recovery_transition|" +
                "owner_lifecycle|resource_pressure|records_dropped|process_exit|" +
                "process_summary_failure)\\\"",
        )
        private val SEVERITY_FIELD = Regex("\\\"severity\\\":\\\"(?:info|warning|error)\\\"")
        private val PROCESS_EXIT_CODE_FIELD = Regex("\\\"code\\\":\\\"process_exit\\\"")
        private val EXIT_FINGERPRINT_FIELD = Regex("\\\"exit_fingerprint\\\":\\\"([A-Za-z0-9_-]{43})\\\"")
        private val EXIT_CATEGORY_FIELD = Regex(
            "\\\"exit_category\\\":\\\"(crash|native_crash|anr|low_memory|resource_limit|signal|" +
                "permission_change|app_update|user_requested|dependency_died|startup_failure|other)\\\"",
        )
        private val WALL_FIELD = Regex("\\\"wall_ms\\\":(\\d+)")
        private val SAFE_LINE = Regex("[A-Za-z0-9_$ {}\\\":,.\\-\\[\\]]+".replace(" ", ""))
        private val KEY_FIELD = Regex("\\\"([a-z_]+)\\\":")
        private val ALLOWED_KEYS = setOf(
            "schema", "code", "severity", "category", "build", "session", "wall_ms", "mono_ms",
            "operation_id", "diagnostic_id", "media_token_epoch", "media_token", "component",
            "failure_code", "phase", "transition", "owner", "state", "resource", "exit_category",
            "exit_fingerprint", "status", "importance", "pss_kb", "rss_kb", "process_summary",
            "anr_frames", "count", "flag",
        )
        private val SHARD_ORDER = compareBy<File>({ parseOrderDay(it.name) }, { parseOrderIndex(it.name) })

        private fun parseOrderDay(name: String): String = SHARD_NAME.matchEntire(name)?.groupValues?.get(2).orEmpty()
        private fun parseOrderIndex(name: String): Int = SHARD_NAME.matchEntire(name)?.groupValues?.get(3)?.toIntOrNull() ?: Int.MIN_VALUE
    }
}
