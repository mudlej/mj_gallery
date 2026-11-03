package com.mudlej.mjgallery.library

import android.content.IntentSender
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.TransferItemEntity

internal data class TransferOutput(val key: MediaKey, val uri: String, val version: String)
internal data class TransferDigest(val bytes: Long, val hash: String)
internal interface TransferStorage {
    suspend fun source(key: MediaKey): Either<TransferFailure, MutationSource>
    suspend fun volumes(): Set<String>
    suspend fun writable(folder: FolderId, kinds: Set<MediaKind>): Boolean
    suspend fun create(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, TransferOutput>
    suspend fun findStaging(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, TransferOutput?>
    suspend fun copy(item: TransferItemEntity, output: TransferOutput, stop: suspend () -> Boolean): Either<TransferFailure, TransferDigest>
    suspend fun readOutput(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia?>
    suspend fun checkOutput(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia>
    suspend fun publish(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia>
    suspend fun move(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia>
    suspend fun checkMoved(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, StagedMedia>
    suspend fun removeSource(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, Unit>
    suspend fun verifyRemoval(item: TransferItemEntity, folder: FolderId): Either<TransferFailure, Long>
    suspend fun checkRemoved(item: TransferItemEntity): Either<TransferFailure, Unit>
    suspend fun discardPending(item: TransferItemEntity): Either<TransferFailure, Unit>
    suspend fun consent(items: List<TransferItemEntity>): Either<TransferFailure, IntentSender>
}

internal fun TransferItemEntity.key() = MediaKey.create(sourceVolume, MediaKind.valueOf(kind), sourceId).getOrNull()!!
internal fun TransferItemEntity.sameSource(source: MutationSource) = source.version == sourceVersion &&
    sameIdentity(source.row) && source.row.relativePath == sourcePath
internal fun TransferItemEntity.sameIdentity(row: StagedMedia) = row.matches(key()) &&
    row.dateAdded == sourceDateAdded && row.generationAdded == sourceGenerationAdded
internal fun TransferItemEntity.stagingName(): String =
    stagingPrefix() + (sourceName.substringAfterLast('.', "").takeIf { it.length in 1..16 && it.all(Char::isLetterOrDigit) }
        ?: android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        ?: if (kind == MediaKind.VIDEO.name) "mp4" else "jpg")
internal fun TransferItemEntity.stagingPrefix() = "mj-transfer-$operationId-$ordinal."
