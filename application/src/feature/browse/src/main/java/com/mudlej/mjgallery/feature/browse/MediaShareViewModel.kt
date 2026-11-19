package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareFailure
import com.mudlej.mjgallery.library.MediaShareLaunchFailure
import com.mudlej.mjgallery.library.MediaSharePayload
import com.mudlej.mjgallery.library.MediaShareRejected
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareFailure
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.ShareChoice
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MediaShareMode { ORIGINAL, PRIVATE }

internal const val REMEMBERED_SHARE_VIDEO_LIMIT = 5L * 1024 * 1024

internal fun shareChoiceApplies(items: List<MediaTile>): Boolean =
    items.isNotEmpty() && items.all { it.key.kind == MediaKind.IMAGE || it.size in 1 until REMEMBERED_SHARE_VIDEO_LIMIT }

internal data class MediaShareClaim(val items: List<MediaTile>, val mode: MediaShareMode, val copies: List<PrivateShareCopy> = emptyList()) {
    fun payload(): MediaSharePayload = if (mode == MediaShareMode.PRIVATE) {
        MediaSharePayload(copies.map { Uri.parse(it.uri) }, copies.map { it.mimeType })
    } else MediaSharePayload.original(items)
}

internal sealed interface MediaShareState {
    data object Idle : MediaShareState
    data class Review(val items: List<MediaTile>, val offerRemember: Boolean = false, val remember: Boolean = false,
        val unsupported: Int = 0, val stripped: Partial? = null) : MediaShareState
    data class Checking(val id: Long, val mode: MediaShareMode) : MediaShareState
    data class Stripping(val id: Long, val done: Int, val total: Int) : MediaShareState
    data class Partial(val result: MediaShareValidation, val mode: MediaShareMode = MediaShareMode.ORIGINAL,
        val copies: List<PrivateShareCopy> = emptyList()) : MediaShareState
    data class Ready(val id: Long, val items: List<MediaTile>, val mode: MediaShareMode = MediaShareMode.ORIGINAL,
        val copies: List<PrivateShareCopy> = emptyList()) : MediaShareState
    data class LaunchFailed(val items: List<MediaTile>, val reason: MediaShareLaunchFailure,
        val mode: MediaShareMode = MediaShareMode.ORIGINAL, val copies: List<PrivateShareCopy> = emptyList()) : MediaShareState
}

@HiltViewModel
class MediaShareViewModel @Inject constructor(
    private val validator: MediaShareValidator,
    private val exporter: PrivateShareExporter,
    private val preferences: PreferenceStore,
) : ViewModel() {
    private val storedChoice = preferences.state
        .map { (it as? PreferenceLoadState.Ready)?.preferences?.shareChoice }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val mutableState = MutableStateFlow<MediaShareState>(MediaShareState.Idle)
    internal val state = mutableState.asStateFlow()
    private var nextId = 0L
    private var work: Job? = null
    private var claimingId: Long? = null
    private var unlock: StateFlow<Boolean>? = null
    private var lockWatch: Job? = null

    fun review(items: List<MediaTile>, unlock: StateFlow<Boolean>? = null) {
        if (state.value != MediaShareState.Idle || items.isEmpty() || unlock?.value == false) return
        lockWatch?.cancel()
        this.unlock = unlock
        val distinct = items.distinctBy { it.key }
        val remembered = storedChoice.value?.takeIf { shareChoiceApplies(distinct) }
        if (remembered == null) mutableState.value = reviewOf(distinct) else check(distinct, remembered.mode(), remembered = true)
        if (unlock != null) lockWatch = viewModelScope.launch { unlock.first { !it }; dismiss() }
    }

    internal fun setRemember(remember: Boolean) {
        mutableState.value = (state.value as? MediaShareState.Review)?.takeIf { it.offerRemember }?.copy(remember = remember) ?: return
    }

    private fun reviewOf(items: List<MediaTile>) = MediaShareState.Review(items, offerRemember = shareChoiceApplies(items))

    internal fun confirm(mode: MediaShareMode? = null) {
        when (val current = state.value) {
            is MediaShareState.Review -> {
                val picked = mode ?: return
                if (current.offerRemember && current.remember) remember(picked)
                when {
                    picked == MediaShareMode.ORIGINAL || current.unsupported == 0 -> check(current.items, picked)
                    current.stripped != null -> mutableState.value = current.stripped
                }
            }
            is MediaShareState.Partial -> when {
                current.result.readable.isEmpty() -> Unit
                current.copies.isNotEmpty() -> ready(current.result.readable, current.copies)
                else -> check(current.result.readable, current.mode)
            }
            is MediaShareState.LaunchFailed -> if (current.copies.isNotEmpty()) ready(current.items, current.copies)
                else check(current.items, current.mode)
            else -> Unit
        }
    }

    private fun check(items: List<MediaTile>, mode: MediaShareMode, remembered: Boolean = false) {
        if (items.isEmpty()) return
        val id = ++nextId
        mutableState.value = MediaShareState.Checking(id, mode)
        work = viewModelScope.launch {
            val result = validator.validate(items)
            if (state.value != MediaShareState.Checking(id, mode)) return@launch
            when {
                result.rejected.isNotEmpty() -> mutableState.value = MediaShareState.Partial(result, mode)
                mode == MediaShareMode.ORIGINAL -> mutableState.value = MediaShareState.Ready(id, result.readable)
                else -> strip(id, result.readable, remembered)
            }
        }
    }

    private suspend fun strip(id: Long, items: List<MediaTile>, remembered: Boolean) {
        mutableState.value = MediaShareState.Stripping(id, 0, items.size)
        val result = exporter.export(items.map { PrivateShareSource(it.key, it.size) }) { done, total ->
            mutableState.compareAndSet(MediaShareState.Stripping(id, done - 1, total), MediaShareState.Stripping(id, done, total))
        }
        if ((state.value as? MediaShareState.Stripping)?.id != id) return
        val copied = result.copies.associateBy { it.source }
        val readable = items.filter { it.key in copied }
        val copies = readable.map { copied.getValue(it.key) }
        if (result.failed.isEmpty()) {
            mutableState.value = MediaShareState.Ready(id, readable, MediaShareMode.PRIVATE, copies)
            return
        }
        val partial = MediaShareState.Partial(MediaShareValidation(readable, items.filter { it.key in result.failed }
            .map { MediaShareRejected(it, MediaShareFailure.METADATA_NOT_REMOVED) }), MediaShareMode.PRIVATE, copies)
        val unsupported = result.failed.values.count { it == PrivateShareFailure.UNSUPPORTED_FORMAT }
        mutableState.value = if (unsupported > 0 && (remembered || readable.isEmpty())) {
            MediaShareState.Review(items, unsupported = unsupported, stripped = partial.takeIf { readable.isNotEmpty() })
        } else partial
    }

    private fun ready(items: List<MediaTile>, copies: List<PrivateShareCopy>) {
        mutableState.value = if (exporter.available(copies)) MediaShareState.Ready(++nextId, items, MediaShareMode.PRIVATE, copies)
            else reviewOf(items)
    }

    internal suspend fun claim(id: Long): MediaShareClaim? {
        val ready = state.value as? MediaShareState.Ready ?: return null
        if (locked()) return null
        if (ready.id != id || claimingId == id) return null
        if (ready.mode == MediaShareMode.PRIVATE) {
            if (!exporter.available(ready.copies)) {
                mutableState.value = reviewOf(ready.items)
                return null
            }
            mutableState.value = MediaShareState.Idle
            return MediaShareClaim(ready.items, MediaShareMode.PRIVATE, ready.copies)
        }
        claimingId = id
        try {
            val result = validator.validate(ready.items)
            if (state.value != ready || locked()) return null
            if (result.rejected.isNotEmpty()) {
                mutableState.value = MediaShareState.Partial(result)
                return null
            }
            mutableState.value = MediaShareState.Idle
            return MediaShareClaim(result.readable, MediaShareMode.ORIGINAL)
        } finally {
            if (claimingId == id) claimingId = null
        }
    }

    internal fun launchFailed(claim: MediaShareClaim, reason: MediaShareLaunchFailure) {
        mutableState.value = MediaShareState.LaunchFailed(claim.items, reason, claim.mode, claim.copies)
    }

    fun dismiss() {
        work?.cancel()
        lockWatch?.cancel()
        lockWatch = null
        unlock = null
        mutableState.value = MediaShareState.Idle
    }

    private fun remember(mode: MediaShareMode) {
        val choice = if (mode == MediaShareMode.PRIVATE) ShareChoice.WITHOUT_METADATA else ShareChoice.ORIGINAL
        viewModelScope.launch { withContext(NonCancellable) { preferences.updateShareChoice(choice) } }
    }

    private fun ShareChoice.mode() = if (this == ShareChoice.WITHOUT_METADATA) MediaShareMode.PRIVATE else MediaShareMode.ORIGINAL

    private fun locked(): Boolean = (unlock?.value == false).also { if (it) dismiss() }
}
