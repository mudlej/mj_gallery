package com.mudlej.mjgallery.library

import android.content.IntentSender
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class TransferKind { COPY, MOVE }
enum class TransferPhase { PICKING, CHECKING, RUNNING, CONSENT, PAUSED, ATTENTION, COMPLETE, CANCELLED }
enum class TransferFailure { UNAVAILABLE, CHANGED, BUSY, DESTINATION, ORIGINAL_ACCESS, IO, VERIFY, CONSENT, COPIED_ONLY, CANCELLED }
data class TransferItem(val key: MediaKey, val name: String, val complete: Boolean, val alreadyHere: Boolean,
    val failure: TransferFailure?, val result: MediaKey? = null, val sourceFolder: FolderId? = null)
data class MediaTransfer(val id: String, val kind: TransferKind, val phase: TransferPhase,
    val destination: FolderId?, val browsing: FolderId?, val items: List<TransferItem>, val openPicker: Boolean,
    val needsReview: Boolean = false, val directoryAuthorityVersion: String = "") {
    val finished get() = items.count { it.complete || it.alreadyHere }
    val running get() = phase == TransferPhase.CHECKING || phase == TransferPhase.RUNNING || phase == TransferPhase.CONSENT
}
data class TransferConsent(val id: String, val token: String, val intentSender: IntentSender)

interface MediaTransferCoordinator {
    val observationFailure: StateFlow<MutationFailure?>
    fun retryObservation()
    fun start(scope: CoroutineScope)
    fun setForeground(foreground: Boolean)
    fun observe(): Flow<MediaTransfer?>
    suspend fun begin(kind: TransferKind, items: List<MediaTile>): Either<TransferFailure, String>
    suspend fun browse(id: String, folder: FolderId?)
    suspend fun pickerOpened(id: String)
    suspend fun submit(id: String, destination: FolderId): Either<TransferFailure, Unit>
    suspend fun cancel(id: String)
    suspend fun dismiss(id: String)
    suspend fun retry(id: String, availableOnly: Boolean = false): Either<TransferFailure, Unit>
    suspend fun claimConsent(id: String): Either<TransferFailure, TransferConsent?>
    fun consentResult(id: String, token: String, granted: Boolean)
}

fun validTransferFolderName(name: String): Boolean = name.isNotBlank() && name == name.trim() &&
    name !in setOf(".", "..") && name.toByteArray(Charsets.UTF_8).size <= 180 &&
    name.none { it == '/' || it == '\\' || it == '\u0000' || it.code < 32 || it in ":*?\"<>|" } &&
    !name.startsWith('.') && !name.endsWith('.')

fun validTransferDestination(folder: FolderId, kinds: Set<MediaKind>): Boolean {
    if (folder.relativePath.toByteArray(Charsets.UTF_8).size > 2048 || kinds.isEmpty()) return false
    if (!folder.relativePath.endsWith('/')) return false
    return folder.relativePath.removeSuffix("/").split('/').all {
        it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it && '\\' !in it
    }
}

internal fun numberedTransferName(name: String, number: Int): String {
    require(number >= 0)
    if (number == 0) return name
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return "${name.substring(0, dot)} ($number)${name.substring(dot)}"
}
