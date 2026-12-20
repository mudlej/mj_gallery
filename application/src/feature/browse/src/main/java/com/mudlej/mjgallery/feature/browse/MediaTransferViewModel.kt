package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class MediaTransferViewModel @Inject constructor(
    private val coordinator: MediaTransferCoordinator,
    private val saved: SavedStateHandle,
) : ViewModel() {
    val transfer = coordinator.observe().stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val observationFailure = coordinator.observationFailure
    private val mutableError = MutableStateFlow<TransferFailure?>(null)
    val error = mutableError.asStateFlow()
    private val mutableSubmitting = MutableStateFlow(false)
    val submitting = mutableSubmitting.asStateFlow()
    private val mutableConsent = MutableStateFlow<TransferConsent?>(null)
    internal val consent = mutableConsent.asStateFlow()
    private var claiming = false
    private var beginning = false
    private var dispatch: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch {
            transfer.collect { op ->
                if (op?.running == true && mutableError.value == TransferFailure.BUSY) mutableError.value = null
            }
        }
    }

    fun begin(kind: TransferKind, items: List<MediaTile>, ready: (String) -> Unit = {}) {
        if (beginning) return
        beginning = true
        mutableError.value = null
        viewModelScope.launch {
            try {
                when (val result = coordinator.begin(kind, items)) {
                    is Either.Left -> mutableError.value = result.value
                    is Either.Right -> ready(result.value)
                }
            } finally { beginning = false }
        }
    }
    fun clearError() { mutableError.value = null }
    private val mutableFolderToOpen = MutableStateFlow<FolderId?>(null)
    val folderToOpen = mutableFolderToOpen.asStateFlow()
    fun proposeFolder(folder: FolderId) {
        val op = transfer.value ?: return
        viewModelScope.launch {
            coordinator.browse(op.id, folder)
            transfer.first { it?.id != op.id || it.browsing == folder }
            if (transfer.value?.id == op.id) mutableFolderToOpen.value = folder
        }
    }
    fun folderOpened() { mutableFolderToOpen.value = null }
    internal fun prepareDestination(folder: FolderId) {
        mutableError.value = null
        saved["transfer.permission.retry"] = false
        saved["transfer.submit.volume"] = folder.volumeName
        saved["transfer.submit.path"] = folder.relativePath
    }
    internal fun submitPrepared() {
        if (submitting.value) return
        val volume = saved.get<String>("transfer.submit.volume") ?: return
        val path = saved.get<String>("transfer.submit.path") ?: return
        val op = transfer.value ?: return
        mutableSubmitting.value = true
        viewModelScope.launch {
            try {
                when (val result = coordinator.submit(op.id, FolderId(volume, path))) {
                    is Either.Left -> mutableError.value = result.value
                    is Either.Right -> { saved.remove<String>("transfer.submit.volume"); saved.remove<String>("transfer.submit.path") }
                }
            } finally { mutableSubmitting.value = false }
        }
    }
    internal fun originalAccessDenied() { mutableError.value = TransferFailure.ORIGINAL_ACCESS }
    internal fun prepareRetryPermission() { saved["transfer.permission.retry"] = true }
    internal fun originalAccessResult(granted: Boolean) {
        if (saved.get<String>("transfer.submit.volume") == null && saved.get<Boolean>("transfer.permission.retry") != true) return
        if (!granted) { originalAccessDenied(); return }
        if (saved.get<Boolean>("transfer.permission.retry") == true) retry() else submitPrepared()
    }
    fun retry(availableOnly: Boolean = false) {
        mutableError.value = null
        if (observationFailure.value != null) { coordinator.retryObservation(); return }
        val op = transfer.value ?: return
        coordinator.retryObservation()
        viewModelScope.launch {
            coordinator.retry(op.id, availableOnly).onLeft { failure ->
                if (failure != TransferFailure.BUSY || transfer.value?.running != true) mutableError.value = failure
            }
        }
    }
    fun cancel() {
        saved.remove<String>("transfer.submit.volume")
        saved.remove<String>("transfer.submit.path")
        saved.remove<Boolean>("transfer.permission.retry")
        transfer.value?.let { viewModelScope.launch { coordinator.cancel(it.id) } }
    }
    fun dismiss(id: String) { viewModelScope.launch { coordinator.dismiss(id) } }

    internal fun requestConsent() {
        val op = transfer.value?.takeIf { it.phase == TransferPhase.CONSENT } ?: return
        if (claiming || consent.value != null) return
        claiming = true
        viewModelScope.launch {
            var claimed: TransferConsent? = null
            var receipt: CompletableDeferred<Boolean>? = null
            try {
                when (val result = coordinator.claimConsent(op.id)) {
                    is Either.Left -> mutableError.value = result.value
                    is Either.Right -> result.value?.let { request ->
                        claimed = request
                        saved["transfer.launch.id"] = request.id
                        saved["transfer.launch.token"] = request.token
                        val acknowledgement = CompletableDeferred<Boolean>()
                        receipt = acknowledgement
                        dispatch = acknowledgement
                        mutableConsent.value = request
                        acknowledgement.await()
                    }
                }
            } finally {
                dispatch = null
                claiming = false
                claimed?.takeIf { receipt?.isCompleted != true }?.let { request ->
                    mutableConsent.value = null
                    saved.remove<String>("transfer.launch.id")
                    saved.remove<String>("transfer.launch.token")
                    withContext(NonCancellable) { coordinator.abandonConsent(request.id, request.token) }
                }
            }
        }
    }

    internal fun takeConsent(): TransferConsent? {
        val ready = consent.value ?: return null
        mutableConsent.value = null
        dispatch?.complete(true)
        return ready
    }
    internal fun consentResult(granted: Boolean) {
        val id = saved.get<String>("transfer.launch.id") ?: return
        val token = saved.get<String>("transfer.launch.token") ?: return
        coordinator.consentResult(id, token, granted)
        saved.remove<String>("transfer.launch.id")
        saved.remove<String>("transfer.launch.token")
    }
}
