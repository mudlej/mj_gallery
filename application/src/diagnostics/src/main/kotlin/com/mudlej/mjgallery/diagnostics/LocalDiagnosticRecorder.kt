package com.mudlej.mjgallery.diagnostics

import android.content.Context
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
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

internal enum class DiagnosticClearBoundary {
    REPLACEMENT_DURABLE,
    REPLACEMENT_EXPOSED,
    OLD_SHARDS_DELETED,
    EXPORTS_DELETED,
    COMPLETION_DURABLE,
}

internal open class DiagnosticClearBoundaryObserver {
    @Throws(IOException::class)
    internal open fun crossed(boundary: DiagnosticClearBoundary) = Unit
}

internal class LocalDiagnosticRecorder internal constructor(
    private val context: Context,
    private val processScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: DiagnosticClock,
    private val keyMaterialSource: DiagnosticKeyMaterialSource,
    private val random: DiagnosticRandom,
    private val idGenerator: DiagnosticIdGenerator,
    private val processExitSource: ProcessExitSource,
    private val mediaKeyCodec: MediaKeyCodec,
    private val mirror: DiagnosticEncodedMirror,
    private val applicationFacts: DiagnosticApplicationFacts,
    private val clearBoundaryObserver: DiagnosticClearBoundaryObserver = DiagnosticClearBoundaryObserver(),
    private val createShardStore: (File) -> DiagnosticShardStore = { DiagnosticShardStore(it) },
    private val exportWriterOverride: DiagnosticExportWriter? = null,
) : DiagnosticCapability {
    private val queue = DiagnosticQueue()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val storeMutex = Mutex()
    private val diagnosticDirectory by lazy(LazyThreadSafetyMode.NONE) {
        File(context.noBackupFilesDir, DIAGNOSTIC_STORAGE_DIRECTORY)
    }
    private val metadataStore by lazy(LazyThreadSafetyMode.NONE) {
        DiagnosticMetadataStore(File(diagnosticDirectory, DIAGNOSTIC_METADATA_FILE))
    }
    private val shardStore by lazy(LazyThreadSafetyMode.NONE) {
        createShardStore(diagnosticDirectory)
    }
    private val exportWriter by lazy(LazyThreadSafetyMode.NONE) {
        exportWriterOverride ?: DiagnosticExportWriter(
            exportDirectory = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY),
            revokeReadGrant = { exportFile ->
                DiagnosticShareRequestFactory.revoke(context, exportFile, applicationFacts.applicationId)
            },
        )
    }
    private val buildId = DiagnosticBuildId.create(
        (applicationFacts.versionName + "_" + applicationFacts.buildType).replace(NON_IDENTIFIER, "_"),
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
    private val early = DiagnosticEarlyBuffer()
    private var lastFullOpenWall = -1L

    override val summary: StateFlow<DiagnosticSummary> = mutableSummary.asStateFlow()

    init {
        processScope.launch(CoroutineName("mj-diagnostic-writer")) {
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
        if (activeMetadata == null && early.holdUntilOpen(event) { activeMetadata != null }) { wake.trySend(Unit); return }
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
            var pendingDurable = false
            try {
                metadataStore.write(pending)
                pendingDurable = true
                clearBoundaryObserver.crossed(DiagnosticClearBoundary.REPLACEMENT_DURABLE)
                val completed = completePendingClearUnderMutex(pending, observeBoundaries = true)
                val snapshot = shardStore.prepare(completed)
                updateSummary(DiagnosticHealth.HEALTHY, snapshot)
                Unit.right()
            } catch (_: IOException) {
                if (pendingDurable) abandonDurableClearUnderMutex()
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                storeFailure(DiagnosticStoreFailureCode.WRITE_FAILED).left()
            } catch (_: IllegalArgumentException) {
                if (pendingDurable) abandonDurableClearUnderMutex()
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
                storeFailure(DiagnosticStoreFailureCode.WRITE_FAILED).left()
            }
        }
    }

    override fun prepareExport(): DiagnosticExportRequest {
        val handle = DiagnosticExportHandle.create(idGenerator.nextId().value)
            .fold({ error("Generated export handle violated opaque ID invariant: $it") }, { it })
        return PreparedDiagnosticExportRequest(handle)
    }

    override suspend fun createExport(
        request: DiagnosticExportRequest,
    ): Either<DiagnosticExportFailure, DiagnosticExport> = withContext(ioDispatcher) {
        createExportUnderMutex(request)
    }

    private suspend fun createExportUnderMutex(
        request: DiagnosticExportRequest,
    ): Either<DiagnosticExportFailure, DiagnosticExport> = storeMutex.withLock {
        val prepared = request as? PreparedDiagnosticExportRequest
            ?: error("Diagnostic exports may use only requests issued by this capability")
        check(prepared.claimCreation()) {
            "A diagnostic export request may be created only once"
        }
        val metadata = ensureOpenUnderMutex() ?: return@withLock exportFailure(
            DiagnosticExportFailureCode.STORAGE_UNAVAILABLE,
        ).left()
        early.release(::record)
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
        exportWriter.cleanup(now)
        val exportId = SafeIdentifier.checked(prepared.handle.value)
        when (
            val result = exportWriter.write(
                exportId,
                snapshot,
                AndroidDiagnosticFacts.read(applicationFacts),
                now,
            )
        ) {
            is ExportWriteResult.Success -> {
                try {
                    updateSummary(importHealth, snapshot)
                } catch (_: IllegalArgumentException) {
                    return@withLock exportFailure(DiagnosticExportFailureCode.STORAGE_UNAVAILABLE).left()
                }
                DiagnosticExport(
                    handle = prepared.handle,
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

    override suspend fun discardExport(
        request: DiagnosticExportRequest,
    ): Either<DiagnosticExportFailure, Unit> = withContext(ioDispatcher) {
        val prepared = request as? PreparedDiagnosticExportRequest
            ?: error("Diagnostic exports may discard only requests issued by this capability")
        storeMutex.withLock {
            prepared.retire()
            try {
                exportWriter.discard(SafeIdentifier.checked(prepared.handle.value))
                Unit.right()
            } catch (_: IOException) {
                exportFailure(DiagnosticExportFailureCode.WRITE_FAILED).left()
            }
        }
    }

    override suspend fun refresh() = withContext(ioDispatcher) {
        storeMutex.withLock {
            val metadata = ensureOpenUnderMutex() ?: return@withLock
            early.release(::record)
            try {
                val importHealth = importProcessExitsUnderMutex(metadata, force = true)
                appendQueueUnderMutex(activeMetadata ?: metadata, importHealth)
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            } catch (_: IllegalArgumentException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            }
        }
    }

    private suspend fun flushWriter() = withContext(ioDispatcher) {
        storeMutex.withLock {
            val metadata = ensureOpenUnderMutex() ?: return@withLock
            early.release(::record)
            try {
                val importHealth = importProcessExitsUnderMutex(metadata)
                appendQueueUnderMutex(metadata, importHealth)
            } catch (_: IOException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            } catch (_: IllegalArgumentException) {
                mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            }
        }
    }

    private fun ensureOpenUnderMutex(): DiagnosticMetadata? {
        val now = clock.wallTimeMillis().coerceAtLeast(0)
        val active = activeMetadata
        if (active != null && !active.clearPending && lastFullOpenWall >= 0 && now >= lastFullOpenWall &&
            now - lastFullOpenWall < FULL_OPEN_INTERVAL_MS && now / DAY_MS == lastFullOpenWall / DAY_MS
        ) {
            return (if (now > active.wallHighWaterMillis) active.copy(wallHighWaterMillis = now) else active)
                .also { activeMetadata = it }
        }
        lastFullOpenWall = -1L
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
            lastFullOpenWall = now
            exportWriter.cleanup(now)
            updateSummary(DiagnosticHealth.HEALTHY, snapshot)
            rebuilt
        } catch (_: IOException) {
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            null
        } catch (_: IllegalArgumentException) {
            mutableSummary.value = mutableSummary.value.copy(health = DiagnosticHealth.UNAVAILABLE)
            null
        }
    }

    private fun abandonDurableClearUnderMutex() {
        if (activeMetadata?.clearPending != true) {
            activeMetadata = null
            lastFullOpenWall = -1L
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
            queue.clearUnderStoreMutex {
                if (active != null) early.clear()
                activeMetadata = metadata
            }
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
        } catch (failure: IOException) {
            val committed = (failure as? DiagnosticShardStore.AppendRollbackException)?.committedRecords ?: 0
            dropRecords.drop(minOf(committed, dropRecords.size)).forEach { queue.restoreUnreportedDropsUnderStoreMutex(it.represented) }
            var lostEvents = SeverityCounts()
            drain.records.drop((committed - dropRecords.size).coerceAtLeast(0)).forEach { lostEvents = lostEvents.increment(it.severity) }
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
            updateSummaryFromDisk(metadata, DiagnosticHealth.UNAVAILABLE)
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
        } catch (_: IllegalArgumentException) {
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
        private const val FULL_OPEN_INTERVAL_MS = 60_000L
        private const val DAY_MS = 86_400_000L
        private const val MAX_EXIT_IMPORT = 16
        private val NON_IDENTIFIER = Regex("[^A-Za-z0-9_-]")
    }
}
