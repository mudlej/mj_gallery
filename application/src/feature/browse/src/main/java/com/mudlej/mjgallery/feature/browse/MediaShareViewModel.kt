package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareFailure
import com.mudlej.mjgallery.library.MediaShareLaunchFailure
import com.mudlej.mjgallery.library.MediaSharePayload
import com.mudlej.mjgallery.library.MediaShareRejected
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class MediaShareMode { ORIGINAL, PRIVATE }

internal data class MediaShareClaim(val items: List<MediaTile>, val mode: MediaShareMode, val copies: List<PrivateShareCopy> = emptyList()) {
    fun payload(): MediaSharePayload = if (mode == MediaShareMode.PRIVATE) {
        MediaSharePayload(copies.map { Uri.parse(it.uri) }, copies.map { it.mimeType })
    } else MediaSharePayload.original(items)
}

internal sealed interface MediaShareState {
    data object Idle : MediaShareState
    data class Review(val items: List<MediaTile>) : MediaShareState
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
) : ViewModel() {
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
        mutableState.value = MediaShareState.Review(items.distinctBy { it.key })
        if (unlock != null) lockWatch = viewModelScope.launch { unlock.first { !it }; dismiss() }
    }

    internal fun confirm(mode: MediaShareMode = MediaShareMode.ORIGINAL) {
        when (val current = state.value) {
            is MediaShareState.Review -> check(current.items, mode)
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

    private fun check(items: List<MediaTile>, mode: MediaShareMode) {
        if (items.isEmpty()) return
        val id = ++nextId
        mutableState.value = MediaShareState.Checking(id, mode)
        work = viewModelScope.launch {
            val result = validator.validate(items)
            if (state.value != MediaShareState.Checking(id, mode)) return@launch
            when {
                result.rejected.isNotEmpty() -> mutableState.value = MediaShareState.Partial(result, mode)
                mode == MediaShareMode.ORIGINAL -> mutableState.value = MediaShareState.Ready(id, result.readable)
                else -> strip(id, result.readable)
            }
        }
    }

    private suspend fun strip(id: Long, items: List<MediaTile>) {
        mutableState.value = MediaShareState.Stripping(id, 0, items.size)
        val result = exporter.export(items.map { PrivateShareSource(it.key, it.size) }) { done, total ->
            mutableState.compareAndSet(MediaShareState.Stripping(id, done - 1, total), MediaShareState.Stripping(id, done, total))
        }
        if ((state.value as? MediaShareState.Stripping)?.id != id) return
        val copied = result.copies.associateBy { it.source }
        val readable = items.filter { it.key in copied }
        val copies = readable.map { copied.getValue(it.key) }
        mutableState.value = if (result.failed.isEmpty()) MediaShareState.Ready(id, readable, MediaShareMode.PRIVATE, copies)
            else MediaShareState.Partial(MediaShareValidation(readable, items.filter { it.key in result.failed }
                .map { MediaShareRejected(it, MediaShareFailure.METADATA_NOT_REMOVED) }), MediaShareMode.PRIVATE, copies)
    }

    private fun ready(items: List<MediaTile>, copies: List<PrivateShareCopy>) {
        mutableState.value = if (exporter.available(copies)) MediaShareState.Ready(++nextId, items, MediaShareMode.PRIVATE, copies)
            else MediaShareState.Review(items)
    }

    internal suspend fun claim(id: Long): MediaShareClaim? {
        val ready = state.value as? MediaShareState.Ready ?: return null
        if (locked()) return null
        if (ready.id != id || claimingId == id) return null
        if (ready.mode == MediaShareMode.PRIVATE) {
            if (!exporter.available(ready.copies)) {
                mutableState.value = MediaShareState.Review(ready.items)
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

    private fun locked(): Boolean = (unlock?.value == false).also { if (it) dismiss() }
}
