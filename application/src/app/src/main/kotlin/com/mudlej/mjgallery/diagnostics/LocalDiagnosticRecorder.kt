package com.mudlej.mjgallery.diagnostics

import android.content.Context
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticBuildId
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticClock
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportFailureCode
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticHealth
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticKeyMaterialSource
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticRetentionPeriod
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSeverityCounts
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStoreFailureCode
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitFingerprint
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitSource
import com.mudlej.mjgallery.domain.diagnostics.SanitizedDiagnosticEvent
import com.mudlej.mjgallery.domain.diagnostics.StoredDiagnosticRecord
import com.mudlej.mjgallery.domain.diagnostics.sanitize
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.BuildConfig
import com.mudlej.mjgallery.di.ApplicationScope
import com.mudlej.mjgallery.di.DiagnosticIo
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

internal suspend fun <T> withCancellationSafeExportCreation(
    ioDispatcher: CoroutineDispatcher,
    create: suspend (markProduced: (SafeIdentifier) -> Unit) -> T,
    discard: (SafeIdentifier) -> Unit,
): T {
    var producedExportId: SafeIdentifier? = null
    return try {
        withContext(ioDispatcher) {
            create { producedExportId = it }
        }
    } catch (cancelled: CancellationException) {
        producedExportId?.let { exportId ->
            try {
                withContext(NonCancellable + ioDispatcher) {
                    discard(exportId)
                }
            } catch (cleanupFailure: IOException) {
                cancelled.addSuppressed(cleanupFailure)
            }
        }
        throw cancelled
    }
}

internal enum class DiagnosticClearBoundary {
    REPLACEMENT_DURABLE,
    REPLACEMENT_EXPOSED,
    OLD_SHARDS_DELETED,
    EXPORTS_DELETED,
    COMPLETION_DURABLE,
}

internal open class DiagnosticClearBoundaryObserver @Inject constructor() {
    @Throws(IOException::class)
    internal open fun crossed(boundary: DiagnosticClearBoundary) = Unit
}


data class DiagnosticProcessExitRecord(
    val fingerprint: ProcessExitFingerprint,
    val category: ProcessExitCategory,
    val timestampMillis: Long,
)

data class DiagnosticProcessExitEvidence(
    val durableCursor: List<ProcessExitFingerprint>,
    val records: List<DiagnosticProcessExitRecord>,
)

@Singleton
class LocalDiagnosticRecorder @Inject internal constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @DiagnosticIo private val ioDispatcher: CoroutineDispatcher,
    private val clock: DiagnosticClock,
    private val keyMaterialSource: DiagnosticKeyMaterialSource,
    private val random: com.mudlej.mjgallery.domain.diagnostics.DiagnosticRandom,
    private val idGenerator: DiagnosticIdGenerator,
    private val processExitSource: ProcessExitSource,
    private val mediaKeyCodec: MediaKeyCodec,
    private val mirror: DiagnosticEncodedMirror,
    private val clearBoundaryObserver: DiagnosticClearBoundaryObserver = DiagnosticClearBoundaryObserver(),
) : DiagnosticSink, DiagnosticStore {
    private val queue = DiagnosticQueue()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val storeMutex = Mutex()
    private val diagnosticDirectory by lazy(LazyThreadSafetyMode.NONE) {
        File(context.noBackupFilesDir, DIAGNOSTIC_DIRECTORY)
    }
    private val metadataStore by lazy(LazyThreadSafetyMode.NONE) {
        DiagnosticMetadataStore(File(diagnosticDirectory, METADATA_FILE))
    }
    private val shardStore by lazy(LazyThreadSafetyMode.NONE) {
        DiagnosticShardStore(diagnosticDirectory)
    }
    private val exportWriter by lazy(LazyThreadSafetyMode.NONE) {
        DiagnosticExportWriter(
            exportDirectory = File(context.cacheDir, EXPORT_DIRECTORY),
            revokeReadGrant = { exportFile -> DiagnosticShareRequestFactory.revoke(context, exportFile) },
        )
    }
    private val buildId = DiagnosticBuildId.create(
        (BuildConfig.VERSION_NAME + "_" + BuildConfig.BUILD_TYPE).replace(NON_IDENTIFIER, "_"),
    ).fold({ error("Build ID violates diagnostic schema: $it") }, { it })
    private val sessionId = SafeIdentifier.checked(
        Base64.getUrlEncoder().withoutPadding().encodeToString(random.nextBytes(16)),
    )
    private val mutableSummary = MutableStateFlow(
        DiagnosticSummary.EMPTY.copy(health = DiagnosticHealth.UNAVAILABLE),
    )

    @Volatile
    private var activeMetadata: DiagnosticMetadata? = null
    private var exitImportComplete = false

    override val summary: StateFlow<DiagnosticSummary> = mutableSummary.asStateFlow()

    init {
        applicationScope.launch(CoroutineName("mj-diagnostic-writer")) {
            runDiagnosticWriterLoop(
                wake = wake,
                onUnavailable = {
                    mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                },
                flush = ::flushWriter,
            )
        }
        wake.trySend(Unit)
    }

    override fun record(event: DiagnosticEvent) {
        val severity = event.severity.encoded()
        val encoded = queue.offerOrDrop(severity) {
            val metadata = activeMetadata ?: return@offerOrDrop null
            val sanitized = event.sanitize(DiagnosticMediaTokenizer(metadata, mediaKeyCodec))
            val record = StoredDiagnosticRecord(
                buildId = buildId,
                wallTimeMillis = clock.wallTimeMillis().coerceAtLeast(0),
                elapsedRealtimeMillis = clock.elapsedRealtimeMillis().coerceAtLeast(0),
                event = sanitized,
            )
            StoredDiagnosticEncoder.encode(record, sessionId)
        }
        encoded?.let(mirror::accept)
        wake.trySend(Unit)
    }

    override suspend fun clear(): Either<DiagnosticStoreFailure, Unit> = withContext(ioDispatcher) {
        storeMutex.withLock {
            val now = clock.wallTimeMillis().coerceAtLeast(0)
            if (ensureOpenUnderMutex() == null) {
                return@withLock storeFailure(DiagnosticStoreFailureCode.STORAGE_UNAVAILABLE).left()
            }
            val exitFingerprints = newestExitFingerprints()
                ?: run {
                    mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.DEGRADED)
                    return@withLock storeFailure(DiagnosticStoreFailureCode.STORAGE_UNAVAILABLE).left()
                }
            val pending = newMetadata(now, exitFingerprints).copy(clearPending = true)
            try {
                metadataStore.write(pending)
                clearBoundaryObserver.crossed(DiagnosticClearBoundary.REPLACEMENT_DURABLE)
                val completed = completePendingClearUnderMutex(pending, observeBoundaries = true)
                val snapshot = shardStore.prepare(completed)
                updateSummary(DiagnosticHealth.HEALTHY, snapshot)
                Unit.right()
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                storeFailure(DiagnosticStoreFailureCode.WRITE_FAILED).left()
            }
        }
    }

    override suspend fun createExport(): Either<DiagnosticExportFailure, DiagnosticExport> =
        withCancellationSafeExportCreation(
            ioDispatcher = ioDispatcher,
            create = { markProduced ->
                storeMutex.withLock {
                    val metadata = ensureOpenUnderMutex() ?: return@withLock exportFailure(
                        DiagnosticExportFailureCode.STORAGE_UNAVAILABLE,
                    ).left()
                    val importHealth = try {
                        importProcessExitsUnderMutex(metadata)
                    } catch (_: IOException) {
                        return@withLock exportFailure(DiagnosticExportFailureCode.STORAGE_UNAVAILABLE).left()
                    }
                    if (!appendQueueUnderMutex(metadata, importHealth)) {
                        return@withLock exportFailure(DiagnosticExportFailureCode.SYNC_FAILED).left()
                    }
                    val snapshot = try {
                        shardStore.snapshot(metadata)
                    } catch (_: IOException) {
                        return@withLock exportFailure(DiagnosticExportFailureCode.STORAGE_UNAVAILABLE).left()
                    }
                    val now = clock.wallTimeMillis().coerceAtLeast(0)
                    try {
                        exportWriter.cleanup(now)
                    } catch (_: IOException) {
                        return@withLock exportFailure(DiagnosticExportFailureCode.WRITE_FAILED).left()
                    }
                    val handle = DiagnosticExportHandle.create(idGenerator.nextId().value)
                        .fold({ error("Generated export handle violated opaque ID invariant: $it") }, { it })
                    val exportId = SafeIdentifier.checked(handle.value)
                    when (
                        val result = exportWriter.write(
                            exportId,
                            snapshot,
                            AndroidDiagnosticFacts.read(),
                            now,
                        )
                    ) {
                        is ExportWriteResult.Success -> {
                            markProduced(exportId)
                            updateSummary(importHealth, snapshot)
                            DiagnosticExport(
                                handle = handle,
                                createdAtEpochMillis = now,
                                expiresAtEpochMillis = now + DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS,
                                byteCount = result.file.length(),
                                eventCount = snapshot.validRecords,
                                review = DiagnosticExportReview,
                            ).right()
                        }
                        ExportWriteResult.TooLarge -> exportFailure(DiagnosticExportFailureCode.SIZE_LIMIT_EXCEEDED).left()
                        is ExportWriteResult.Unavailable -> exportFailure(DiagnosticExportFailureCode.WRITE_FAILED).left()
                    }
                }
            },
            discard = exportWriter::discard,
        )

    override suspend fun discardExport(
        export: DiagnosticExport,
    ): Either<DiagnosticExportFailure, Unit> = withContext(ioDispatcher) {
        storeMutex.withLock {
            try {
                exportWriter.discard(SafeIdentifier.checked(export.handle.value))
                Unit.right()
            } catch (_: IOException) {
                exportFailure(DiagnosticExportFailureCode.WRITE_FAILED).left()
            }
        }
    }

    suspend fun refresh() = withContext(ioDispatcher) {
        storeMutex.withLock {
            val metadata = ensureOpenUnderMutex() ?: return@withLock
            try {
                val importHealth = importProcessExitsUnderMutex(metadata, force = true)
                appendQueueUnderMutex(activeMetadata ?: metadata, importHealth)
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            }
        }
    }

    suspend fun refreshProcessExitEvidence(): DiagnosticProcessExitEvidence? = withContext(ioDispatcher) {
        storeMutex.withLock {
            val initialMetadata = ensureOpenUnderMutex() ?: return@withLock null
            try {
                val importHealth = importProcessExitsUnderMutex(initialMetadata, force = true)
                if (importHealth != DiagnosticHealth.HEALTHY) {
                    mutableSummary.value = mutableSummary.value.copy(health = importHealth)
                    return@withLock null
                }
                val durableMetadata = activeMetadata ?: initialMetadata
                if (!appendQueueUnderMutex(durableMetadata, importHealth)) return@withLock null
                val finalMetadata = activeMetadata ?: durableMetadata
                val snapshot = shardStore.snapshot(finalMetadata)
                val evidence = processExitEvidence(finalMetadata, snapshot) ?: return@withLock null
                updateSummary(importHealth, snapshot)
                evidence
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                null
            }
        }
    }

    private suspend fun flushWriter() = withContext(ioDispatcher) {
        storeMutex.withLock {
            val metadata = ensureOpenUnderMutex() ?: return@withLock
            try {
                val importHealth = importProcessExitsUnderMutex(metadata)
                appendQueueUnderMutex(metadata, importHealth)
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            }
        }
    }

    private fun ensureOpenUnderMutex(): DiagnosticMetadata? {
        val now = clock.wallTimeMillis().coerceAtLeast(0)
        val loaded = metadataStore.read()
        val metadata = try {
            when (loaded) {
                is MetadataReadResult.Valid -> {
                    if (loaded.metadata.clearPending) {
                        completePendingClearUnderMutex(loaded.metadata, observeBoundaries = false)
                    } else {
                        publishDurableEpochUnderMutex(loaded.metadata)
                        loaded.metadata
                    }
                }
                MetadataReadResult.Missing,
                MetadataReadResult.Invalid,
                -> {
                    val pending = newMetadata(now, emptyList()).copy(clearPending = true)
                    metadataStore.write(pending)
                    completePendingClearUnderMutex(pending, observeBoundaries = false).also {
                        exitImportComplete = false
                    }
                }
                is MetadataReadResult.Unavailable -> {
                    mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                    return null
                }
            }
        } catch (_: IOException) {
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            return null
        }
        val advanced = if (now > metadata.wallHighWaterMillis) metadata.copy(wallHighWaterMillis = now) else metadata
        return try {
            val snapshot = shardStore.prepare(advanced)
            val rebuilt = advanced.withFingerprints(snapshot.exitFingerprints)
            if (advanced !== metadata || !advanced.hasSameCursor(rebuilt)) {
                metadataStore.write(rebuilt)
            }
            activeMetadata = rebuilt
            exportWriter.cleanup(now)
            updateSummary(DiagnosticHealth.HEALTHY, snapshot)
            rebuilt
        } catch (_: IOException) {
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            null
        }
    }

    @Throws(IOException::class)
    private fun completePendingClearUnderMutex(
        pending: DiagnosticMetadata,
        observeBoundaries: Boolean,
    ): DiagnosticMetadata {
        check(pending.clearPending)
        publishDurableEpochUnderMutex(pending)
        if (observeBoundaries) clearBoundaryObserver.crossed(DiagnosticClearBoundary.REPLACEMENT_EXPOSED)
        shardStore.deleteOtherEpochShards(pending.epochTag)
        if (observeBoundaries) clearBoundaryObserver.crossed(DiagnosticClearBoundary.OLD_SHARDS_DELETED)
        exportWriter.clearAll()
        if (observeBoundaries) clearBoundaryObserver.crossed(DiagnosticClearBoundary.EXPORTS_DELETED)
        val completed = pending.copy(clearPending = false)
        metadataStore.write(completed)
        if (observeBoundaries) clearBoundaryObserver.crossed(DiagnosticClearBoundary.COMPLETION_DURABLE)
        activeMetadata = completed
        exitImportComplete = true
        return completed
    }

    private fun publishDurableEpochUnderMutex(metadata: DiagnosticMetadata) {
        val active = activeMetadata
        if (active == null || !active.epochBytes.contentEquals(metadata.epochBytes)) {
            queue.clearUnderStoreMutex { activeMetadata = metadata }
        } else {
            activeMetadata = metadata
        }
    }

    private suspend fun importProcessExitsUnderMutex(
        initialMetadata: DiagnosticMetadata,
        force: Boolean = false,
    ): DiagnosticHealth {
        if (exitImportComplete && !force) return DiagnosticHealth.HEALTHY
        val seen = initialMetadata.exitFingerprints.mapNotNull(::domainFingerprint).toSet()
        when (val result = processExitSource.newestUnseen(MAX_EXIT_IMPORT, seen)) {
            is Either.Left -> return DiagnosticHealth.DEGRADED
            is Either.Right -> {
                var metadata = initialMetadata
                for (exit in result.value) {
                    val fingerprintBytes = decodeFingerprint(exit.fingerprint)
                        ?: return DiagnosticHealth.DEGRADED
                    val encoded = StoredDiagnosticEncoder.encode(
                        StoredDiagnosticRecord(
                            buildId = buildId,
                            wallTimeMillis = exit.timestampMillis,
                            elapsedRealtimeMillis = clock.elapsedRealtimeMillis().coerceAtLeast(0),
                            event = SanitizedDiagnosticEvent.ProcessExit(exit),
                        ),
                        sessionId,
                    )
                    mirror.accept(encoded)
                    val append = try {
                        shardStore.append(metadata, listOf(encoded))
                    } catch (_: IOException) {
                        queue.notePersistenceLossUnderStoreMutex(SeverityCounts().increment(encoded.severity))
                        return DiagnosticHealth.DEGRADED
                    }
                    if (append.persistedRecordCount != 1) {
                        queue.notePersistenceLossUnderStoreMutex(SeverityCounts().increment(encoded.severity))
                        return DiagnosticHealth.DEGRADED
                    }
                    metadata = metadata.withFingerprint(fingerprintBytes)
                    metadataStore.write(metadata)
                    activeMetadata = metadata
                }
                exitImportComplete = true
                return DiagnosticHealth.HEALTHY
            }
        }
    }

    private fun appendQueueUnderMutex(
        metadata: DiagnosticMetadata,
        successHealth: DiagnosticHealth,
    ): Boolean {
        val drain = queue.drainUnderStoreMutex()
        val dropRecords = dropRecords(drain.drops)
        val allRecords = dropRecords.map(PendingDropRecord::record) + drain.records
        if (allRecords.isEmpty()) {
            updateSummaryFromDisk(metadata, successHealth)
            return true
        }
        val result = try {
            shardStore.append(metadata, allRecords)
        } catch (_: IOException) {
            dropRecords.forEach { queue.restoreUnreportedDropsUnderStoreMutex(it.represented) }
            var lostEvents = SeverityCounts()
            drain.records.forEach { lostEvents = lostEvents.increment(it.severity) }
            queue.notePersistenceLossUnderStoreMutex(lostEvents)
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            return false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            dropRecords.forEach { queue.restoreUnreportedDropsUnderStoreMutex(it.represented) }
            var lostEvents = SeverityCounts()
            drain.records.forEach { lostEvents = lostEvents.increment(it.severity) }
            queue.notePersistenceLossUnderStoreMutex(lostEvents)
            throw error
        }
        if (result.persistedRecordCount < allRecords.size) {
            val persistedDropRecords = minOf(result.persistedRecordCount, dropRecords.size)
            dropRecords.drop(persistedDropRecords).forEach {
                queue.restoreUnreportedDropsUnderStoreMutex(it.represented)
            }
            val persistedEvents = (result.persistedRecordCount - dropRecords.size).coerceAtLeast(0)
            var lostEvents = SeverityCounts()
            drain.records.drop(persistedEvents).forEach { lostEvents = lostEvents.increment(it.severity) }
            queue.notePersistenceLossUnderStoreMutex(lostEvents)
            updateSummaryFromDisk(metadata, successHealth)
            return false
        }
        updateSummaryFromDisk(metadata, successHealth)
        return true
    }

    private fun dropRecords(counts: SeverityCounts): List<PendingDropRecord> {
        val nowWall = clock.wallTimeMillis().coerceAtLeast(0)
        val nowMono = clock.elapsedRealtimeMillis().coerceAtLeast(0)
        return listOf(
            EncodedSeverity.INFO to counts.info,
            EncodedSeverity.WARNING to counts.warning,
            EncodedSeverity.ERROR to counts.error,
        ).mapNotNull { (severity, count) ->
            if (count == 0L) null else PendingDropRecord(
                EncodedDiagnosticRecord.event(
                    severity = severity,
                    code = EncodedEventCode.RECORDS_DROPPED,
                    component = EncodedComponent.DIAGNOSTICS,
                    phase = EncodedPhase.FAILED,
                    buildId = SafeIdentifier.checked(buildId.value),
                    sessionId = sessionId,
                    wallTimeMillis = nowWall,
                    monotonicTimeMillis = nowMono,
                    count = count,
                ),
                SeverityCounts().incrementBy(severity, count),
            )
        }
    }

    private fun updateSummaryFromDisk(metadata: DiagnosticMetadata, health: DiagnosticHealth) {
        try {
            updateSummary(health, shardStore.snapshot(metadata))
        } catch (_: IOException) {
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
        }
    }

    private fun updateSummary(health: DiagnosticHealth, snapshot: DiagnosticStorageSnapshot) {
        val dropped = queue.snapshot().lifetimeDrops
        mutableSummary.value = DiagnosticSummary(
            health = health,
            retainedPeriod = DiagnosticRetentionPeriod(snapshot.oldestWallTimeMillis, snapshot.newestWallTimeMillis),
            retainedBytes = snapshot.bytes,
            persisted = snapshot.severities.domain(),
            dropped = dropped.domain(),
            lastProcessExit = snapshot.lastProcessExit,
        )
    }

    private fun processExitEvidence(
        metadata: DiagnosticMetadata,
        snapshot: DiagnosticStorageSnapshot,
    ): DiagnosticProcessExitEvidence? {
        val durableCursor = metadata.exitFingerprints.map { bytes ->
            domainFingerprint(bytes) ?: return null
        }
        val records = snapshot.processExitRecords.map { record ->
            DiagnosticProcessExitRecord(
                fingerprint = domainFingerprint(record.fingerprint) ?: return null,
                category = record.category,
                timestampMillis = record.timestampMillis,
            )
        }
        return DiagnosticProcessExitEvidence(
            durableCursor = durableCursor,
            records = records,
        )
    }

    private suspend fun newestExitFingerprints(): List<ByteArray>? {
        val result = processExitSource.newestUnseen(
            DiagnosticMetadata.MAX_EXIT_FINGERPRINTS,
            emptySet(),
        )
        return when (result) {
            is Either.Left -> null
            is Either.Right -> {
                val fingerprints = ArrayList<ByteArray>(result.value.size)
                result.value.forEach { exit ->
                    fingerprints += decodeFingerprint(exit.fingerprint) ?: return null
                }
                fingerprints
            }
        }
    }

    private fun newMetadata(now: Long, fingerprints: List<ByteArray>): DiagnosticMetadata {
        val previous = activeMetadata
        var candidate: DiagnosticMetadata
        do {
            candidate = DiagnosticMetadata(
                epochBytes = random.nextBytes(DiagnosticMetadata.EPOCH_BYTES),
                hmacKey = keyMaterialSource.newHmacSha256Key().copyBytes(),
                wallHighWaterMillis = now,
                exitFingerprints = distinctFingerprints(fingerprints).takeLast(DiagnosticMetadata.MAX_EXIT_FINGERPRINTS),
            )
        } while (
            previous != null &&
            (previous.epochBytes.contentEquals(candidate.epochBytes) || previous.tokenEpoch == candidate.tokenEpoch)
        )
        return candidate
    }

    private fun distinctFingerprints(fingerprints: List<ByteArray>): List<ByteArray> {
        val result = ArrayList<ByteArray>(fingerprints.size)
        fingerprints.forEach { fingerprint ->
            if (result.none { it.contentEquals(fingerprint) }) result += fingerprint.copyOf()
        }
        return result
    }

    private fun domainFingerprint(bytes: ByteArray): ProcessExitFingerprint? =
        ProcessExitFingerprint.create(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
            .fold({ null }, { it })

    private fun decodeFingerprint(fingerprint: ProcessExitFingerprint): ByteArray? = try {
        Base64.getUrlDecoder().decode(fingerprint.value).takeIf { bytes ->
            bytes.size == DiagnosticMetadata.EXIT_FINGERPRINT_BYTES &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == fingerprint.value
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun storeFailure(code: DiagnosticStoreFailureCode) =
        DiagnosticStoreFailure.Storage(idGenerator.nextId(), code)

    private fun exportFailure(code: DiagnosticExportFailureCode) =
        DiagnosticExportFailure.Storage(idGenerator.nextId(), code)

    private data class PendingDropRecord(
        val record: EncodedDiagnosticRecord,
        val represented: SeverityCounts,
    )

    private fun SeverityCounts.incrementBy(severity: EncodedSeverity, count: Long): SeverityCounts = when (severity) {
        EncodedSeverity.INFO -> copy(info = count)
        EncodedSeverity.WARNING -> copy(warning = count)
        EncodedSeverity.ERROR -> copy(error = count)
    }

    private fun SeverityCounts.domain() = DiagnosticSeverityCounts(info, warning, error)

    private fun DiagnosticSeverity.encoded(): EncodedSeverity = when (this) {
        DiagnosticSeverity.INFO -> EncodedSeverity.INFO
        DiagnosticSeverity.WARNING -> EncodedSeverity.WARNING
        DiagnosticSeverity.ERROR -> EncodedSeverity.ERROR
    }

    companion object {
        private const val DIAGNOSTIC_DIRECTORY = "diagnostics"
        private const val METADATA_FILE = "metadata.bin"
        internal const val EXPORT_DIRECTORY = "diagnostic-exports"
        private const val MAX_EXIT_IMPORT = 16
        private val NON_IDENTIFIER = Regex("[^A-Za-z0-9_-]")
    }
}

internal suspend fun runDiagnosticWriterLoop(
    wake: ReceiveChannel<Unit>,
    onUnavailable: () -> Unit,
    flush: suspend () -> Unit,
) {
    for (ignored in wake) {
        try {
            flush()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            onUnavailable()
        }
    }
}
