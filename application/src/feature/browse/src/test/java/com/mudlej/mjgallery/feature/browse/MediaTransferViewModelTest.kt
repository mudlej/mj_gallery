package com.mudlej.mjgallery.feature.browse

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MediaTransferViewModelTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    @Test fun `clearing the host before dispatch voids consent in an active cleanup context`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaTransferViewModel(coordinator, saved)
        val owner = ViewModelStore().also { it.put("transfer", model) }
        model.requestConsent()
        assertEquals("token", model.consent.value?.token)
        owner.clear()
        assertEquals(listOf("operation" to "token"), coordinator.abandoned)
        assertTrue(coordinator.cleanupActive)
        assertNull(model.consent.value)
        assertNull(saved.get<String>("transfer.launch.id"))
        assertNull(saved.get<String>("transfer.launch.token"))
        assertTrue(coordinator.results.isEmpty())
    }

    @Test fun `a dispatched consent survives host clearing and its callback is consumed once`() {
        val coordinator = Coordinator()
        val saved = SavedStateHandle()
        val model = MediaTransferViewModel(coordinator, saved)
        val owner = ViewModelStore().also { it.put("transfer", model) }
        model.requestConsent()
        assertEquals("token", model.takeConsent()?.token)
        assertNull(model.takeConsent())
        owner.clear()
        assertTrue(coordinator.abandoned.isEmpty())
        model.consentResult(true)
        model.consentResult(false)
        assertEquals(listOf(Triple("operation", "token", true)), coordinator.results)
        assertNull(saved.get<String>("transfer.launch.token"))
    }

    @Test fun `cleanup keeps a claimed token until its cancellation cleanup completes`() {
        val coordinator = Coordinator().apply { cleanupBarrier = CompletableDeferred() }
        val model = MediaTransferViewModel(coordinator, SavedStateHandle())
        val owner = ViewModelStore().also { it.put("transfer", model) }
        model.requestConsent()
        owner.clear()
        assertTrue(coordinator.abandoned.isEmpty())
        coordinator.cleanupBarrier!!.complete(Unit)
        assertEquals(listOf("operation" to "token"), coordinator.abandoned)
    }

    @Test fun `a retry that finds the transfer running busy leaves no error`() = runBlocking {
        val coordinator = Coordinator().apply {
            operation.value = operation.value!!.copy(phase = TransferPhase.RUNNING)
            retryResult = TransferFailure.BUSY
        }
        val model = MediaTransferViewModel(coordinator, SavedStateHandle())
        model.transfer.first { it != null }
        model.retry()
        assertNull(model.error.value)
    }

    @Test fun `a busy error left before progress resumes clears when the transfer runs`() = runBlocking {
        val coordinator = Coordinator().apply {
            operation.value = operation.value!!.copy(phase = TransferPhase.PAUSED)
            retryResult = TransferFailure.BUSY
        }
        val model = MediaTransferViewModel(coordinator, SavedStateHandle())
        model.transfer.first { it != null }
        model.retry()
        assertEquals(TransferFailure.BUSY, model.error.value)
        coordinator.operation.value = coordinator.operation.value!!.copy(phase = TransferPhase.RUNNING)
        model.transfer.first { it?.running == true }
        assertNull(model.error.value)
    }

    private class Coordinator : MediaTransferCoordinator {
        val operation = MutableStateFlow<MediaTransfer?>(MediaTransfer("operation", TransferKind.MOVE,
            TransferPhase.CONSENT, FolderId("card", "Pictures/"), null, emptyList(), false))
        var retryResult: TransferFailure? = null
        val abandoned = mutableListOf<Pair<String, String>>()
        val results = mutableListOf<Triple<String, String, Boolean>>()
        var cleanupActive = false
        var cleanupBarrier: CompletableDeferred<Unit>? = null
        override val observationFailure = MutableStateFlow<MutationFailure?>(null)
        override fun retryObservation() = Unit
        override fun start(scope: CoroutineScope) = Unit
        override fun setForeground(foreground: Boolean) = Unit
        override fun observe() = operation
        override suspend fun begin(kind: TransferKind, items: List<MediaTile>): Nothing = error("Unexpected begin")
        override suspend fun browse(id: String, folder: FolderId?) = Unit
        override suspend fun pickerOpened(id: String) = Unit
        override suspend fun submit(id: String, destination: FolderId): Nothing = error("Unexpected submit")
        override suspend fun cancel(id: String) = Unit
        override suspend fun dismiss(id: String) = Unit
        override suspend fun retry(id: String, availableOnly: Boolean): Either<TransferFailure, Unit> =
            retryResult?.let { Either.Left(it) } ?: error("Unexpected retry")
        override suspend fun claimConsent(id: String): Either<TransferFailure, TransferConsent?> {
            val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }
            val sender = unsafe.allocateInstance(IntentSender::class.java) as IntentSender
            return Either.Right(TransferConsent(id, "token", sender))
        }
        override suspend fun abandonConsent(id: String, token: String) {
            cleanupBarrier?.await()
            cleanupActive = currentCoroutineContext().isActive
            abandoned += id to token
        }
        override fun consentResult(id: String, token: String, granted: Boolean) { results += Triple(id, token, granted) }
    }
}
