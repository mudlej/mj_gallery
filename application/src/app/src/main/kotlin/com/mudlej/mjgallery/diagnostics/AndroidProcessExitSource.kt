package com.mudlej.mjgallery.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticFrameCode
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitFingerprint
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitReadFailure
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitReadFailureCode
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitSource
import com.mudlej.mjgallery.domain.diagnostics.ProcessImportance
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryPayload
import com.mudlej.mjgallery.domain.diagnostics.SanitizedProcessExit
import com.mudlej.mjgallery.domain.diagnostics.SanitizedStackFrame
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64

internal class AndroidProcessExitSource internal constructor(
    private val idGenerator: DiagnosticIdGenerator,
    private val ioDispatcher: CoroutineDispatcher,
    private val historicalExitReasons: () -> List<ApplicationExitInfo>,
    private val traceInputStream: (ApplicationExitInfo) -> InputStream? = ApplicationExitInfo::getTraceInputStream,
) : ProcessExitSource {
    constructor(
        context: Context,
        idGenerator: DiagnosticIdGenerator,
        ioDispatcher: CoroutineDispatcher,
    ) : this(
        idGenerator,
        ioDispatcher,
        {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, MAX_EXIT_RECORDS)
        },
    )


    override suspend fun newestUnseen(
        limit: Int,
        seen: Set<ProcessExitFingerprint>,
    ): Either<ProcessExitReadFailure, List<SanitizedProcessExit>> = withContext(ioDispatcher) {
        val boundedLimit = limit.coerceIn(0, MAX_EXIT_RECORDS)
        if (boundedLimit == 0) return@withContext emptyList<SanitizedProcessExit>().right()
        try {
            historicalExitReasons()
                .asSequence()
                .sortedByDescending(ApplicationExitInfo::getTimestamp)
                .mapNotNull(::sanitize)
                .filterNot { it.fingerprint in seen }
                .take(boundedLimit)
                .toList()
                .right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            ProcessExitReadFailure(
                ProcessExitReadFailureCode.PLATFORM_UNAVAILABLE,
                idGenerator.nextId(),
            ).left()
        } catch (_: RuntimeException) {
            ProcessExitReadFailure(
                ProcessExitReadFailureCode.PLATFORM_UNAVAILABLE,
                idGenerator.nextId(),
            ).left()
        }
    }

    private fun sanitize(info: ApplicationExitInfo): SanitizedProcessExit? {
        val rawReason = info.reason
        val category = category(rawReason) ?: return null
        val frames = if (rawReason == ApplicationExitInfo.REASON_ANR) {
            recognizedAnrFrames(optionalTraceInputStream(info))
        } else {
            emptyList()
        }
        if (Build.VERSION.SDK_INT >= 31 && rawReason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
            parseNativeTombstone(optionalTraceInputStream(info))
        }
        val summary = validatedProcessSummary(info.processStateSummary)
        val timestamp = info.timestamp.coerceAtLeast(0)
        val status = info.status.coerceIn(-65535, 65535)
        val importance = importance(info.importance)
        val pss = info.pss.takeIf { it >= 0 }?.coerceAtMost(MAX_EXIT_MEMORY_KB)
        val rss = info.rss.takeIf { it >= 0 }?.coerceAtMost(MAX_EXIT_MEMORY_KB)
        val fingerprintBytes = fingerprint(
            pid = info.pid,
            realUid = info.realUid,
            packageUid = info.packageUid,
            definingUid = info.definingUid,
            processName = info.processName,
            rawReason = rawReason,
            category = category,
            status = status,
            importance = importance,
            timestamp = timestamp,
            pss = pss,
            rss = rss,
        )
        val fingerprint = ProcessExitFingerprint.create(
            Base64.getUrlEncoder().withoutPadding().encodeToString(fingerprintBytes),
        ).fold({ error("SHA-256 fingerprint violated the opaque ID invariant: $it") }, { it })
        return SanitizedProcessExit(
            fingerprint = fingerprint,
            category = category,
            timestampMillis = timestamp,
            importance = importance,
            status = status,
            proportionalSetSizeKb = pss,
            residentSetSizeKb = rss,
            processSummary = summary,
            recognizedFrames = frames,
        )
    }

    private fun optionalTraceInputStream(info: ApplicationExitInfo): InputStream? = try {
        traceInputStream(info)
    } catch (_: IOException) {
        null
    }

    private fun recognizedAnrFrames(stream: InputStream?): List<SanitizedStackFrame> {
        if (stream == null) return emptyList()
        return try {
            readBounded(stream, MAX_TRACE_BYTES).toString(Charsets.UTF_8)
                .lineSequence()
                .mapNotNull(::parseFrame)
                .take(SanitizedProcessExit.MAX_RECOGNIZED_FRAMES)
                .toList()
        } catch (_: IOException) {
            emptyList()
        } finally {
            closeOptional(stream)
        }
    }

    private fun parseFrame(line: String): SanitizedStackFrame? {
        val match = RECOGNIZED_FRAME.matchEntire(line.trim().take(MAX_FRAME_CHARACTERS + 1)) ?: return null
        val declaringType = DiagnosticFrameCode.create(match.groupValues[1]).fold({ return null }, { it })
        val method = DiagnosticFrameCode.create(match.groupValues[2]).fold({ return null }, { it })
        val lineNumber = match.groupValues[3].toIntOrNull() ?: return null
        return SanitizedStackFrame(declaringType, method, lineNumber)
    }

    private fun parseNativeTombstone(stream: InputStream?): NativeEvidence {
        if (stream == null) return NativeEvidence(false, null)
        return try {
            val bytes = readBounded(stream, MAX_TRACE_BYTES)
            NativeEvidence(bytes.isNotEmpty(), TombstoneProtobufParser.architecture(bytes))
        } catch (_: IOException) {
            NativeEvidence(false, null)
        } finally {
            closeOptional(stream)
        }
    }

    private fun validatedProcessSummary(bytes: ByteArray?): ProcessSummaryPayload? {
        if (bytes == null || bytes.size !in PROCESS_SUMMARY_FIXED_BYTES..ProcessSummaryPayload.MAX_BYTES) return null
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        if (input.get() != PROCESS_SUMMARY_VERSION) return null
        val route = input.get().toInt() and 0xff
        val activeCount = input.int
        val operationCount = input.get().toInt() and 0xff
        if (route !in 1..11 || activeCount < 0 || operationCount > MAX_SUMMARY_OPERATIONS) return null
        if (bytes.size != PROCESS_SUMMARY_FIXED_BYTES + operationCount * PROCESS_SUMMARY_OPERATION_BYTES) return null
        repeat(operationCount) {
            input.long
            if ((input.get().toInt() and 0xff) !in 1..10) return null
        }
        return ProcessSummaryPayload.from(bytes)
    }

    private fun fingerprint(
        pid: Int,
        realUid: Int,
        packageUid: Int,
        definingUid: Int,
        processName: String?,
        rawReason: Int,
        category: ProcessExitCategory,
        status: Int,
        importance: ProcessImportance,
        timestamp: Long,
        pss: Long?,
        rss: Long?,
    ): ByteArray {
        val processNameBytes = boundedProcessNameBytes(processName)
        val bytes = ByteArrayOutputStream(FINGERPRINT_FIXED_BYTES + processNameBytes.size)
        DataOutputStream(bytes).use { output ->
            output.writeByte(FINGERPRINT_SCHEMA)
            output.writeInt(pid)
            output.writeInt(realUid)
            output.writeInt(packageUid)
            output.writeInt(definingUid)
            output.writeShort(processNameBytes.size)
            output.write(processNameBytes)
            output.writeInt(rawReason)
            output.writeByte(categoryWire(category))
            output.writeInt(status)
            output.writeByte(importanceWire(importance))
            output.writeLong(timestamp)
            output.writeLong(pss ?: -1)
            output.writeLong(rss ?: -1)
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
    }

    private fun boundedProcessNameBytes(processName: String?): ByteArray {
        val encoded = processName.orEmpty()
            .take(MAX_PROCESS_NAME_CHARACTERS)
            .toByteArray(Charsets.UTF_8)
        return if (encoded.size <= MAX_PROCESS_NAME_BYTES) encoded else encoded.copyOf(MAX_PROCESS_NAME_BYTES)
    }

    private fun categoryWire(category: ProcessExitCategory): Int = when (category) {
        ProcessExitCategory.CRASH -> 1
        ProcessExitCategory.NATIVE_CRASH -> 2
        ProcessExitCategory.ANR -> 3
        ProcessExitCategory.LOW_MEMORY -> 4
        ProcessExitCategory.RESOURCE_LIMIT -> 5
        ProcessExitCategory.SIGNAL -> 6
        ProcessExitCategory.PERMISSION_CHANGE -> 7
        ProcessExitCategory.APP_UPDATE -> 8
        ProcessExitCategory.USER_REQUESTED -> 9
    }

    private fun importanceWire(importance: ProcessImportance): Int = when (importance) {
        ProcessImportance.FOREGROUND -> 1
        ProcessImportance.FOREGROUND_SERVICE -> 2
        ProcessImportance.VISIBLE -> 3
        ProcessImportance.SERVICE -> 4
        ProcessImportance.CACHED -> 5
        ProcessImportance.GONE -> 6
    }

    private fun readBounded(stream: InputStream, maximum: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(maximum, 8192))
        val buffer = ByteArray(4096)
        var remaining = maximum
        while (remaining > 0) {
            val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            remaining -= read
        }
        return output.toByteArray()
    }

    private fun closeOptional(stream: InputStream) {
        try {
            stream.close()
        } catch (_: IOException) {
        }
    }

    private fun category(reason: Int): ProcessExitCategory? = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> ProcessExitCategory.CRASH
        ApplicationExitInfo.REASON_CRASH_NATIVE -> ProcessExitCategory.NATIVE_CRASH
        ApplicationExitInfo.REASON_ANR -> ProcessExitCategory.ANR
        ApplicationExitInfo.REASON_LOW_MEMORY -> ProcessExitCategory.LOW_MEMORY
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ProcessExitCategory.RESOURCE_LIMIT
        ApplicationExitInfo.REASON_SIGNALED -> ProcessExitCategory.SIGNAL
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> ProcessExitCategory.PERMISSION_CHANGE
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        -> ProcessExitCategory.APP_UPDATE
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        -> ProcessExitCategory.USER_REQUESTED
        else -> null
    }

    private fun importance(value: Int): ProcessImportance = when {
        value <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> ProcessImportance.FOREGROUND
        value <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> ProcessImportance.FOREGROUND_SERVICE
        value <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> ProcessImportance.VISIBLE
        value <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> ProcessImportance.SERVICE
        value < ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE -> ProcessImportance.CACHED
        else -> ProcessImportance.GONE
    }

    private data class NativeEvidence(val present: Boolean, val architecture: NativeArchitecture?)

    companion object {
        const val MAX_EXIT_RECORDS = 16
        private const val MAX_TRACE_BYTES = 64 * 1024
        private const val MAX_FRAME_CHARACTERS = 240
        private const val MAX_PROCESS_NAME_CHARACTERS = 256
        private const val MAX_PROCESS_NAME_BYTES = 256
        private const val MAX_EXIT_MEMORY_KB = 1024L * 1024L * 1024L
        private const val FINGERPRINT_SCHEMA = 2
        private const val FINGERPRINT_FIXED_BYTES = 64
        private const val PROCESS_SUMMARY_VERSION: Byte = 1
        private const val PROCESS_SUMMARY_FIXED_BYTES = 7
        private const val PROCESS_SUMMARY_OPERATION_BYTES = 9
        private const val MAX_SUMMARY_OPERATIONS = (ProcessSummaryPayload.MAX_BYTES - PROCESS_SUMMARY_FIXED_BYTES) / PROCESS_SUMMARY_OPERATION_BYTES
        private val RECOGNIZED_FRAME = Regex(
            "at ((?:com\\.mudlej\\.mjgallery|android|androidx|kotlin|kotlinx|java|javax)" +
                "(?:\\.[A-Za-z0-9_$.<>]+){1,12})\\.([A-Za-z0-9_$<>]{1,96})" +
                "\\([A-Za-z0-9_$.]{1,80}:(\\d{1,7})\\)",
        )
    }
}

enum class NativeArchitecture { ARM32, ARM64, X86, X86_64, RISCV64 }

private object TombstoneProtobufParser {
    fun architecture(bytes: ByteArray): NativeArchitecture? {
        var offset = 0
        while (offset < bytes.size) {
            val key = readVarint(bytes, offset) ?: return null
            offset = key.next
            val field = (key.value ushr 3).toInt()
            val wire = (key.value and 7).toInt()
            if (field == 1 && wire == 0) {
                val value = readVarint(bytes, offset) ?: return null
                return NativeArchitecture.entries.getOrNull(value.value.toInt())
            }
            offset = skip(bytes, offset, wire) ?: return null
        }
        return null
    }

    private fun skip(bytes: ByteArray, offset: Int, wire: Int): Int? = when (wire) {
        0 -> readVarint(bytes, offset)?.next
        1 -> (offset + 8).takeIf { it <= bytes.size }
        2 -> {
            val length = readVarint(bytes, offset) ?: return null
            if (length.value > Int.MAX_VALUE) null else (length.next + length.value.toInt()).takeIf { it <= bytes.size }
        }
        5 -> (offset + 4).takeIf { it <= bytes.size }
        else -> null
    }

    private fun readVarint(bytes: ByteArray, start: Int): Varint? {
        var value = 0L
        var shift = 0
        var offset = start
        while (offset < bytes.size && shift < 64) {
            val byte = bytes[offset++].toInt() and 0xff
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return Varint(value, offset)
            shift += 7
        }
        return null
    }

    private data class Varint(val value: Long, val next: Int)
}
