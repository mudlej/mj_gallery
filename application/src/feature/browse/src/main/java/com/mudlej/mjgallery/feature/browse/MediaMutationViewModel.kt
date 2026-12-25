package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationConsent
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.library.MutationFailure
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationPhase
import com.mudlej.mjgallery.library.MutationReview
import com.mudlej.mjgallery.library.Pins
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal sealed interface MediaMutationState {
    data object Idle : MediaMutationState
    data object History : MediaMutationState
    data class Checking(val action: MutationAction) : MediaMutationState
    data class Review(
        val review: MutationReview,
        val sequence: Long,
        val names: Map<MediaKey, String> = emptyMap(),
        val offersOptOut: Boolean = false,
        val dontAskAgain: Boolean = false,
        val pinned: Int = 0,
        val unpin: Boolean = false,
    ) : MediaMutationState
    data class Failure(val action: MutationAction, val keys: List<MediaKey>, val reason: MutationFailure) : MediaMutationState
    data class Operation(val operation: MutationOperation) : MediaMutationState
}

data class MutationChangedItems(val operation: OperationId, val keys: List<MediaKey>)

@HiltViewModel
class MediaMutationViewModel @Inject constructor(
    private val coordinator: MutationCoordinator,
    private val savedState: SavedStateHandle,
    private val preferences: PreferenceStore,
    private val pins: Pins,
) : ViewModel() {
    private val mutableState = MutableStateFlow<MediaMutationState>(MediaMutationState.Idle)
    internal val state = mutableState.asStateFlow()
    private val mutableCompletion = MutableStateFlow<MutationOperation?>(null)
    internal val completion = mutableCompletion.asStateFlow()
    internal val observationFailure = coordinator.observationFailure
    internal val pending = coordinator.pending().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val mutableConsent = MutableStateFlow<MutationConsent?>(null)
    internal val consent = mutableConsent.asStateFlow()
    private val mutableUnpin = MutableStateFlow<MutationChangedItems?>(null)
    val unpinRequest = mutableUnpin.asStateFlow()
    private val unpinOffered = HashMap<OperationId, HashSet<MediaKey>>()
    private val unpinLatest = LinkedHashMap<OperationId, MutationOperation>()
    private var work: Job? = null
    private var observing: Job? = null
    private var sequence = 0L
    private var knownNames: Map<MediaKey, String> = emptyMap()
    private var allowConsent = false
    private var claiming = false
    private var dispatchReceipt: CompletableDeferred<Boolean>? = null
    private val confirmTrash = preferences.state
        .mapNotNull { (it as? PreferenceLoadState.Ready)?.preferences?.confirmTrash }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    init {
        savedState.get<String>(OPERATION)?.let { OperationId.create(it).getOrNull() }?.let { observe(it, false) }
    }

    fun review(action: MutationAction, items: List<MediaTile>) {
        if (state.value != MediaMutationState.Idle || completion.value != null || items.isEmpty()) return
        knownNames = items.associate { it.key to it.displayName }
        prepare(action, items.map { it.key }.distinct())
    }

    private fun prepare(action: MutationAction, keys: List<MediaKey>, requireReview: Boolean = false) {
        work?.cancel()
        observing?.cancel()
        allowConsent = false
        val request = ++sequence
        mutableState.value = MediaMutationState.Checking(action)
        work = viewModelScope.launch {
            when (val result = coordinator.prepare(action, keys)) {
                is Either.Left -> if (sequence == request) {
                    mutableState.value = MediaMutationState.Failure(action, keys, result.value)
                }
                is Either.Right -> {
                    val review = result.value
                    val pinned = if (action == MutationAction.TRASH) pinnedCount(review.items.map { it.key }) else 0
                    if (sequence != request) return@launch
                    val asks = confirmTrash.value
                    mutableState.value = MediaMutationState.Review(review, request, knownNames,
                        offersOptOut = asks && pinned == 0 && mutationOffersOptOut(action, review.items.size, review.rejected.size),
                        pinned = pinned ?: 0, unpin = pinned != 0)
                    if (!requireReview && pinned == 0 && !mutationNeedsReview(action, review.items.size, review.rejected.size, asks)) confirm()
                }
            }
        }
    }

    private suspend fun pinnedCount(keys: List<MediaKey>): Int? = try {
        pins.pinnedAmong(keys).size
    } catch (_: SQLiteException) {
        null
    }

    internal fun setDontAskAgain(checked: Boolean) {
        val current = state.value as? MediaMutationState.Review ?: return
        if (current.offersOptOut) mutableState.value = current.copy(dontAskAgain = checked)
    }

    internal fun confirm() {
        val current = state.value as? MediaMutationState.Review ?: return
        if (current.review.items.isEmpty()) return
        if (current.offersOptOut && current.dontAskAgain) viewModelScope.launch {
            withContext(NonCancellable) { preferences.updateConfirmTrash(false) }
        }
        mutableState.value = MediaMutationState.Checking(current.review.action)
        val request = sequence
        viewModelScope.launch {
            when (val result = coordinator.accept(current.review)) {
                is Either.Left -> if (sequence == request) mutableState.value = MediaMutationState.Failure(
                    current.review.action, current.review.items.map { it.key }, result.value,
                )
                is Either.Right -> if (sequence == request) {
                    if (current.unpin) {
                        savedState[UNPIN_OPERATIONS] = ArrayList(unpinOperations() + result.value.value)
                        unpinOffered.remove(result.value)
                    }
                    observe(result.value, true)
                } else coordinator.cancel(result.value)
            }
        }
    }

    private fun observe(id: OperationId, canLaunch: Boolean) {
        observing?.cancel()
        savedState[OPERATION] = id.value
        allowConsent = canLaunch
        observing = viewModelScope.launch {
            coordinator.observe(id).collect { operation ->
                if (operation != null) {
                    offerUnpin(operation)
                    if (operation.terminal && operation.items.isNotEmpty() && operation.changed == operation.items.size) {
                        mutableCompletion.value = operation
                        mutableState.value = MediaMutationState.Idle
                    } else mutableState.value = MediaMutationState.Operation(operation)
                }
            }
        }
    }

    private fun unpinOperations(): List<String> = savedState.get<ArrayList<String>>(UNPIN_OPERATIONS).orEmpty()

    private fun offerUnpin(operation: MutationOperation) {
        if (!operation.terminal || operation.id.value !in unpinOperations()) return
        unpinLatest[operation.id] = operation
        if (mutableUnpin.value != null) return
        val offered = unpinOffered.getOrPut(operation.id) { HashSet() }
        val changed = operation.items.filter { it.status == MutationItemStatus.CHANGED && it.key !in offered }.map { it.key }
        if (changed.isNotEmpty()) {
            offered += changed
            mutableUnpin.value = MutationChangedItems(operation.id, changed)
        } else if (operation.unresolved == 0) {
            savedState[UNPIN_OPERATIONS] = ArrayList(unpinOperations() - operation.id.value)
            unpinLatest.remove(operation.id)
            unpinOffered.remove(operation.id)
        }
    }

    fun unpinHandled(request: MutationChangedItems) {
        if (mutableUnpin.value != request) return
        mutableUnpin.value = null
        for (operation in unpinLatest.values.toList()) {
            if (mutableUnpin.value != null) break
            offerUnpin(operation)
        }
    }

    internal fun completionHandled(id: OperationId) {
        if (completion.value?.id != id) return
        observing?.cancel()
        observing = null
        allowConsent = false
        savedState.remove<String>(OPERATION)
        mutableCompletion.value = null
        viewModelScope.launch { coordinator.acknowledge(id) }
    }

    internal fun requestConsent() {
        val operation = (state.value as? MediaMutationState.Operation)?.operation ?: return
        if (!allowConsent || claiming || mutableConsent.value != null || operation.phase != MutationPhase.WAITING_CONSENT) return
        claiming = true
        viewModelScope.launch {
            try {
                when (val result = coordinator.claimConsent(operation.id)) {
                    is Either.Left -> {
                        allowConsent = false
                        coordinator.cancel(operation.id)
                    }
                    is Either.Right -> result.value?.let {
                        if (!allowConsent) {
                            coordinator.launchFailed(it.operationId, it.batchId, it.launchToken)
                            return@let
                        }
                        savedState[LAUNCH_OPERATION] = it.operationId.value
                        savedState[LAUNCH_BATCH] = it.batchId
                        savedState[LAUNCH_TOKEN] = it.launchToken
                        val receipt = CompletableDeferred<Boolean>()
                        dispatchReceipt = receipt
                        mutableConsent.value = it
                        var dispatched = false
                        try { dispatched = receipt.await() }
                        finally {
                            dispatchReceipt = null
                            if (!dispatched) withContext(NonCancellable) {
                                coordinator.launchFailed(it.operationId, it.batchId, it.launchToken)
                            }
                        }
                    }
                }
            } finally { claiming = false }
        }
    }

    internal fun takeConsent(token: String): MutationConsent? {
        val current = mutableConsent.value?.takeIf { it.launchToken == token } ?: return null
        mutableConsent.value = null
        dispatchReceipt?.complete(allowConsent)
        return current.takeIf { allowConsent }
    }

    internal fun consentResult(approved: Boolean) {
        val id = savedState.get<String>(LAUNCH_OPERATION)?.let { OperationId.create(it).getOrNull() } ?: return
        val batch = savedState.get<Int>(LAUNCH_BATCH) ?: return
        val token = savedState.get<String>(LAUNCH_TOKEN) ?: return
        coordinator.deliverConsentResult(id, batch, token, approved)
        clearLaunch()
        if (!approved) allowConsent = false
    }

    internal fun launchFailed(consent: MutationConsent) {
        coordinator.deliverLaunchFailure(consent.operationId, consent.batchId, consent.launchToken)
        clearLaunch()
        allowConsent = false
    }

    internal fun retryObservation() = coordinator.retryObservation()

    internal fun showHistory() { if (state.value == MediaMutationState.Idle) mutableState.value = MediaMutationState.History }
    internal fun showOperation(operation: MutationOperation) {
        observe(operation.id, false)
    }

    internal fun retry() {
        when (val current = state.value) {
            is MediaMutationState.Failure -> prepare(current.action, current.keys, requireReview = true)
            is MediaMutationState.Operation -> {
                val failed = current.operation.items.filter {
                    it.status == MutationItemStatus.UNCHANGED || it.status == MutationItemStatus.NOT_ATTEMPTED
                }.map { it.key }
                if (failed.isNotEmpty()) {
                    knownNames = current.operation.items.associate { it.key to it.displayName }
                    prepare(current.operation.action, failed, requireReview = true)
                }
            }
            else -> Unit
        }
    }

    internal fun checkAgain() {
        val operation = (state.value as? MediaMutationState.Operation)?.operation ?: return
        viewModelScope.launch { coordinator.checkAgain(operation.id) }
    }

    fun dismiss() {
        sequence++
        work?.cancel()
        work = null
        observing?.cancel()
        observing = null
        allowConsent = false
        mutableConsent.value = null
        dispatchReceipt?.complete(false)
        val operation = (state.value as? MediaMutationState.Operation)?.operation
        if (operation != null) viewModelScope.launch {
            if (operation.terminal) coordinator.acknowledge(operation.id)
            else {
                coordinator.cancel(operation.id)
                if (operation.id.value in unpinOperations()) {
                    coordinator.observe(operation.id).first { it == null || it.terminal }?.let(::offerUnpin)
                }
            }
        }
        savedState.remove<String>(OPERATION)
        mutableState.value = MediaMutationState.Idle
    }

    override fun onCleared() {
        sequence++
        allowConsent = false
        super.onCleared()
    }

    private fun clearLaunch() {
        savedState.remove<String>(LAUNCH_OPERATION)
        savedState.remove<Int>(LAUNCH_BATCH)
        savedState.remove<String>(LAUNCH_TOKEN)
    }

    private companion object {
        const val OPERATION = "mutation.operation"
        const val UNPIN_OPERATIONS = "mutation.unpin.operations"
        const val LAUNCH_OPERATION = "mutation.launch.operation"
        const val LAUNCH_BATCH = "mutation.launch.batch"
        const val LAUNCH_TOKEN = "mutation.launch.token"
    }
}

internal fun permanentDeleteDelayMillis(count: Int): Long {
    require(count > 0)
    return if (count <= 10) 2_000L else 6_000L
}

internal fun permanentDeleteRemainingSeconds(count: Int, startedAtMillis: Long, nowMillis: Long): Int =
    ((permanentDeleteDelayMillis(count) - (nowMillis - startedAtMillis).coerceAtLeast(0)).coerceAtLeast(0) + 999L)
        .div(1_000L).toInt()

internal fun mutationNeedsReview(action: MutationAction, availableCount: Int, rejectedCount: Int, confirmTrash: Boolean): Boolean =
    rejectedCount != 0 || availableCount == 0 || action != MutationAction.TRASH || confirmTrash

internal fun mutationOffersOptOut(action: MutationAction, availableCount: Int, rejectedCount: Int): Boolean =
    action == MutationAction.TRASH && availableCount > 0 && rejectedCount == 0
