package com.mudlej.mjgallery.library

import android.content.IntentSender
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.EditCommitEntity
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal class ProcessDeath : Error("process died")

internal enum class Fault { FAIL, DIE_BEFORE, DIE_AFTER, PARTIAL_FAIL, PARTIAL_DIE, CLOSE_FAIL }

internal class FakeEditJournal : EditJournal {
    val rows = MutableStateFlow<Map<String, EditCommitEntity>>(emptyMap())
    val claims = mutableMapOf<MediaKey, String>()
    override suspend fun get(id: String) = rows.value[id]
    override suspend fun active() = rows.value.values.filter { it.phase != "DONE" && it.phase != "FAILED" }.sortedBy { it.createdAtMillis }
    override suspend fun put(row: EditCommitEntity) { rows.value = rows.value + (row.operationId to row) }
    override suspend fun claimant(key: MediaKey) = claims[key]
    override suspend fun accept(row: EditCommitEntity): Boolean {
        val key = row.sourceKey
        if (key != null) {
            if (claims[key] != null) return false
            claims[key] = row.operationId
        }
        put(row)
        return true
    }
    override suspend fun finish(row: EditCommitEntity) {
        put(row)
        claims.entries.removeAll { it.value == row.operationId }
    }
    override suspend fun purge(before: Long) {
        rows.value = rows.value.filterValues { !(it.acknowledged && it.phase in setOf("DONE", "FAILED") && it.createdAtMillis < before) }
    }
    override fun observe(id: String): Flow<EditCommitEntity?> = rows.map { it[id] }
    override fun interrupted(): Flow<List<EditCommitEntity>> = rows.map { all -> all.values.filter { it.phase in setOf("WRITING", "VERIFYING", "RESTORING", "NEEDS_RESTORE") } }
}

internal class FakeCopy(val id: Long, var name: String, var bytes: ByteArray, var pending: Boolean, val kind: MediaKind = MediaKind.IMAGE,
    val dateTaken: Long? = null)

internal class FakeEditStorage(private val root: File, original: ByteArray) : EditStorage {
    var key = MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!
    var name = "IMG_1.jpg"
    var bytes = original
    var generation = 10L
    var version = "v1"
    var dateTaken: Long? = 1_600_000_000_000L
    var mimeType = "image/jpeg"
    var folder: String? = "DCIM/Camera/"
    var folderWritable = true
    var present = true
    var writeDenied = false
    var unreadable: EditCommitFailure? = null
    var free = Long.MAX_VALUE / 4
    var dead = false
    val copies = mutableListOf<FakeCopy>()
    val projected = mutableListOf<MediaKey>()
    val calls = mutableListOf<String>()
    val faults = mutableMapOf<String, Fault>()
    var onCall: (String) -> Unit = {}
    var holdAt: String? = null
    val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    private var nextId = 100L

    fun tile(generation: Long = this.generation, size: Long = bytes.size.toLong()) =
        MediaTile(key, name, mimeType, 10, 10, 0, 1, 1, generation, size)

    fun pending() = copies.filter { it.pending }
    fun operationDirectories() = File(root, "ops").list()?.toList() ?: emptyList()

    private suspend fun <T> step(name: String, effect: suspend (Fault?) -> Either<EditCommitFailure, T>): Either<EditCommitFailure, T> {
        if (dead) throw ProcessDeath()
        calls += name
        onCall(name)
        if (name == holdAt) release.await()
        val action = faults.remove(name)
        if (action == Fault.DIE_BEFORE) { dead = true; throw ProcessDeath() }
        if (action == Fault.FAIL) return Either.Left(EditCommitFailure.PROVIDER_FAILED)
        val result = effect(action)
        if (action == Fault.DIE_AFTER || action == Fault.PARTIAL_DIE) { dead = true; throw ProcessDeath() }
        if (action == Fault.PARTIAL_FAIL) return Either.Left(EditCommitFailure.PROVIDER_FAILED)
        return result
    }

    override suspend fun source(key: MediaKey) = step("source") {
        if (!present) Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        else Either.Right(EditSource(version, generation, bytes.size.toLong(), dateTaken, mimeType, folder))
    }
    override suspend fun freeBytes(volume: String?): Long = free
    override suspend fun writable(folder: FolderId, kind: MediaKind): Boolean = folderWritable
    override suspend fun adopt(staged: File, id: String) = step("adopt") {
        val target = File(File(root, "ops/$id").also { it.mkdirs() }, "staged")
        check(staged.renameTo(target))
        Either.Right(target.path)
    }
    override suspend fun digest(path: String) = step("digest") {
        val file = File(path)
        if (!file.isFile) Either.Left(EditCommitFailure.VERIFY_FAILED) else Either.Right(digestOf(file.readBytes()))
    }
    override suspend fun operations(): Set<String> = operationDirectories().toSet()
    override suspend fun discard(id: String) { if (dead) throw ProcessDeath(); File(root, "ops/$id").deleteRecursively() }

    override suspend fun createCopy(row: EditCommitEntity) = step("createCopy") {
        val copy = FakeCopy(nextId++, row.stagingPrefix() + row.extension, ByteArray(0), true, row.outputMediaKind,
            row.sourceDateTaken.takeIf { row.policy == EditMetadataPolicy.KEEP })
        copies += copy
        Either.Right(EditOutput("content://media/external_primary/images/media/${copy.id}", copy.id))
    }
    override suspend fun findCopy(row: EditCommitEntity) = step("findCopy") {
        Either.Right(copies.firstOrNull { it.pending && it.name.startsWith(row.stagingPrefix()) }?.let {
            EditOutput("content://media/external_primary/images/media/${it.id}", it.id)
        })
    }
    override suspend fun writeCopy(row: EditCommitEntity) = step("writeCopy") { action ->
        val copy = copies.first { it.id == row.outputId }
        val staged = File(row.stagedPath).readBytes()
        copy.bytes = if (action == Fault.PARTIAL_DIE || action == Fault.PARTIAL_FAIL) staged.copyOf(staged.size / 2) else staged
        if (digestOf(copy.bytes) == row.staged) Either.Right(Unit) else Either.Left(EditCommitFailure.VERIFY_FAILED)
    }
    override suspend fun publishCopy(row: EditCommitEntity) = step("publishCopy") {
        val copy = copies.first { it.id == row.outputId }
        val base = row.copyName()
        val taken = copies.filter { !it.pending }.map { it.name }.toSet()
        copy.name = (0..100).map { numberedTransferName(base, it) }.first { it !in taken }
        copy.pending = false
        val output = MediaKey.create("external_primary", copy.kind, copy.id).getOrNull()!!
        projected += output
        Either.Right(output)
    }
    override suspend fun publishedCopy(row: EditCommitEntity) = step("publishedCopy") {
        val copy = copies.firstOrNull { it.id == row.outputId && !it.pending && digestOf(it.bytes) == row.staged }
        Either.Right(copy?.let { MediaKey.create("external_primary", it.kind, it.id).getOrNull()!! })
    }
    override suspend fun discardCopy(row: EditCommitEntity) = step("discardCopy") {
        copies.removeAll { it.id == row.outputId }
        Either.Right(Unit)
    }

    override suspend fun backup(row: EditCommitEntity) = step("backup") {
        val target = File(root, "ops/${row.operationId}/backup")
        target.writeBytes(bytes)
        Either.Right(target.path to digestOf(bytes))
    }
    override suspend fun peek(key: MediaKey, version: String) = step("peek") {
        Either.Right(if (present) EditRow(generation, bytes.size.toLong()) else null)
    }
    override suspend fun prepareWrite(row: EditCommitEntity, guard: EditGuard?) = step("prepare") {
        when {
            !present -> Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
            guard != null && (generation != guard.generation || guard.size != null && bytes.size.toLong() != guard.size) ->
                Either.Left(EditCommitFailure.SOURCE_CHANGED)
            else -> Either.Right(generation)
        }
    }
    override suspend fun write(row: EditCommitEntity, path: String, since: Long): Either<EditWriteFailure, EditDigest> {
        val name = if (path == row.stagedPath) "write" else "restore"
        if (dead) throw ProcessDeath()
        calls += name
        onCall(name)
        if (name == holdAt) release.await()
        val action = faults.remove(name)
        if (action == Fault.DIE_BEFORE) { dead = true; throw ProcessDeath() }
        if (action == Fault.FAIL) return Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, false))
        when {
            !present -> return Either.Left(EditWriteFailure(EditCommitFailure.SOURCE_UNAVAILABLE, false))
            generation != since -> return Either.Left(EditWriteFailure(EditCommitFailure.SOURCE_CHANGED, false))
            writeDenied -> return Either.Left(EditWriteFailure(EditCommitFailure.WRITE_DENIED, false))
        }
        val written = File(path).readBytes()
        val partial = action == Fault.PARTIAL_DIE || action == Fault.PARTIAL_FAIL
        bytes = if (partial) written.copyOf(written.size / 2) else written
        generation++
        if (action == Fault.DIE_AFTER || action == Fault.PARTIAL_DIE) { dead = true; throw ProcessDeath() }
        if (action == Fault.PARTIAL_FAIL || action == Fault.CLOSE_FAIL) return Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, true))
        return Either.Right(digestOf(written))
    }
    override suspend fun generation(row: EditCommitEntity, after: Long?) = step("generation") {
        unreadable?.let { return@step Either.Left(it) }
        Either.Right(if (present) generation else null)
    }
    override suspend fun providerState(row: EditCommitEntity, after: Long?) = step("providerState") {
        unreadable?.let { return@step Either.Left(it) }
        Either.Right(if (present) EditProviderState(digestOf(bytes), generation) else null)
    }
    override suspend fun verify(row: EditCommitEntity, expected: EditDigest, after: Long?) = step("verify") {
        if (after != null && generation <= after) return@step Either.Left(EditCommitFailure.VERIFY_FAILED)
        if (!present) return@step Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        if (digestOf(bytes) != expected) return@step Either.Left(EditCommitFailure.VERIFY_FAILED)
        projected += key
        Either.Right(Unit)
    }
    fun externalWrite(value: ByteArray) { bytes = value; generation++ }
    override suspend fun writeConsent(key: MediaKey): Either<EditCommitFailure, IntentSender> = Either.Left(EditCommitFailure.WRITE_DENIED)
}

internal fun digestOf(bytes: ByteArray) = EditDigest(bytes.size.toLong(),
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) })
