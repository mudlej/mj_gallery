package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationPhase
import com.mudlej.mjgallery.library.MutationReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class OriginalTrash(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val mutations: MutationCoordinator,
    private val original: () -> MediaTile?,
    private val read: () -> EditorCommitStage,
    private val stage: (EditorCommitStage) -> Unit,
    private val exit: (EditorResult) -> Unit,
) {
    private val codec = MediaKeyCodec()

    fun start(converted: MediaKey) {
        saved[RESULT] = codec.encode(converted)
        remove(converted)
    }

    fun found(converted: MediaKey) {
        saved[RESULT] = codec.encode(converted)
        kept(converted, canTrash = true)
    }

    fun restore(): Boolean {
        val converted = converted() ?: return false
        val id = saved.get<String>(TRASH)?.let { OperationId.create(it).getOrNull() }
        if (id == null) {
            kept(converted, canTrash = true)
            return true
        }
        stage(EditorCommitStage.Removing)
        scope.launch {
            mutations.recover()
            val current = mutations.observe(id).first()
            if (current != null && !current.terminal) mutations.cancel(id)
            settle(id, converted)
        }
        return true
    }

    fun again() {
        val current = read() as? EditorCommitStage.Kept ?: return
        if (current.canTrash) current.result.key?.let(::remove)
    }

    fun takeConsent(): IntentSender? {
        val current = read() as? EditorCommitStage.AwaitingTrash ?: return null
        if (current.launched) return null
        stage(EditorCommitStage.AwaitingTrash(current.sender, launched = true))
        return current.sender
    }

    fun consentResult(approved: Boolean) = answer { id, batch, token -> mutations.deliverConsentResult(id, batch, token, approved) }

    fun launchFailed() = answer { id, batch, token -> mutations.deliverLaunchFailure(id, batch, token) }

    fun dismiss() {
        val current = read() as? EditorCommitStage.Kept ?: return
        clear()
        exit(current.result)
    }

    private fun answer(deliver: (OperationId, Int, String) -> Unit) {
        val id = saved.get<String>(TRASH)?.let { OperationId.create(it).getOrNull() } ?: return
        val batch = saved.get<Int>(BATCH) ?: return
        val token = saved.get<String>(TOKEN) ?: return
        deliver(id, batch, token)
        saved.remove<Int>(BATCH)
        saved.remove<String>(TOKEN)
        val converted = converted() ?: return
        if (read() !is EditorCommitStage.AwaitingTrash) return
        stage(EditorCommitStage.Removing)
        scope.launch { settle(id, converted) }
    }

    private fun remove(converted: MediaKey) {
        val source = original() ?: return kept(converted, canTrash = false)
        stage(EditorCommitStage.Removing)
        scope.launch {
            val review = mutations.prepare(MutationAction.TRASH, listOf(source.key)).getOrNull() ?: return@launch kept(converted, true)
            val current = review.items.singleOrNull { it.key == source.key }
            if (current == null || current.storeGeneration != source.storeGeneration || current.size != source.size) {
                return@launch kept(converted, canTrash = false)
            }
            val id = when (val accepted = mutations.accept(review)) {
                is Either.Left -> return@launch kept(converted, canTrash = true)
                is Either.Right -> accepted.value
            }
            saved[TRASH] = id.value
            when (val claimed = mutations.claimConsent(id)) {
                is Either.Left -> {
                    mutations.cancel(id)
                    settle(id, converted)
                }
                is Either.Right -> {
                    val consent = claimed.value ?: return@launch settle(id, converted)
                    saved[BATCH] = consent.batchId
                    saved[TOKEN] = consent.launchToken
                    stage(EditorCommitStage.AwaitingTrash(consent.intentSender))
                }
            }
        }
    }

    private suspend fun settle(id: OperationId, converted: MediaKey) {
        val operation = mutations.observe(id).first { it == null || it.terminal }
        val source = original()?.key
        saved.remove<String>(TRASH)
        if (operation != null) mutations.acknowledge(id)
        val item = operation?.items?.let { items -> items.firstOrNull { it.key == source } ?: items.singleOrNull() }
        when {
            operation == null -> kept(converted, canTrash = true)
            item?.status == MutationItemStatus.CHANGED -> {
                clear()
                exit(EditorResult(EditCommitMode.CONVERT, converted, originalRemoved = true))
            }
            item?.status == MutationItemStatus.UNRESOLVED || operation.phase == MutationPhase.UNRESOLVED ->
                kept(converted, canTrash = false, KeptNotice.UNRESOLVED)
            item?.reason == MutationReason.SOURCE_CHANGED || item?.reason == MutationReason.ITEM_MISSING ->
                kept(converted, canTrash = false, KeptNotice.CHANGED)
            else -> kept(converted, canTrash = true)
        }
    }

    private fun kept(converted: MediaKey, canTrash: Boolean, notice: KeptNotice = if (canTrash) KeptNotice.NOT_MOVED else KeptNotice.CHANGED) =
        stage(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, converted), canTrash, notice))

    private fun converted(): MediaKey? = saved.get<ByteArray>(RESULT)?.let { codec.decode(it).getOrNull() }

    private fun clear() {
        listOf(RESULT, TRASH, BATCH, TOKEN).forEach { saved.remove<Any>(it) }
    }

    private companion object {
        const val RESULT = "editor.convert.result"
        const val TRASH = "editor.convert.trash"
        const val BATCH = "editor.convert.batch"
        const val TOKEN = "editor.convert.token"
    }
}
