package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import com.mudlej.mjgallery.domain.media.MediaKey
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
import com.mudlej.mjgallery.media.privacy.PrivateShareResult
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MediaShareMode { ORIGINAL, PRIVATE }

internal enum class StripVideos { NONE, WITH_PHOTOS, ONLY }

internal data class MediaShareClaim(val items: List<MediaTile>, val mode: MediaShareMode,
    val copies: List<PrivateShareCopy> = emptyList(), val originals: Set<MediaKey> = emptySet()) {
    fun payload(): MediaSharePayload = if (mode == MediaShareMode.PRIVATE) {
        MediaSharePayload.mixed(items, copies.associate { it.source to (Uri.parse(it.uri) to it.mimeType) }, originals)
    } else MediaSharePayload.original(items)
}

internal sealed interface MediaShareState {
    data object Idle : MediaShareState
    data class Review(val items: List<MediaTile>, val offerRemember: Boolean = false, val remember: Boolean = false,
        val unsupported: Int = 0, val stripped: Partial? = null, val videosKeepMetadata: Boolean = false) : MediaShareState
    data class Checking(val id: Long, val mode: MediaShareMode) : MediaShareState
    data class Stripping(val id: Long, val done: Int, val total: Int, val videos: StripVideos = StripVideos.NONE) : MediaShareState
    data class Partial(val result: MediaShareValidation, val mode: MediaShareMode = MediaShareMode.ORIGINAL,
        val copies: List<PrivateShareCopy> = emptyList(), val originals: Set<MediaKey> = emptySet()) : MediaShareState
    data class Ready(val id: Long, val items: List<MediaTile>, val mode: MediaShareMode = MediaShareMode.ORIGINAL,
        val copies: List<PrivateShareCopy> = emptyList(), val originals: Set<MediaKey> = emptySet()) : MediaShareState
    data class LaunchFailed(val items: List<MediaTile>, val reason: MediaShareLaunchFailure,
        val mode: MediaShareMode = MediaShareMode.ORIGINAL, val copies: List<PrivateShareCopy> = emptyList(),
        val originals: Set<MediaKey> = emptySet()) : MediaShareState
}

private class StripRun(val id: Long, val items: List<MediaTile>, val remembered: Boolean, val originals: Set<MediaKey>,
    val videos: List<MediaTile>) {
    var photos: PrivateShareResult? = null
    var videosOriginal = false
}

@HiltViewModel
class MediaShareViewModel @Inject constructor(
    private val validator: MediaShareValidator,
    private val exporter: PrivateShareExporter,
    private val preferences: PreferenceStore,
) : ViewModel() {
    private val stored = preferences.state
        .map { (it as? PreferenceLoadState.Ready)?.preferences }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val mutableState = MutableStateFlow<MediaShareState>(MediaShareState.Idle)
    internal val state = mutableState.asStateFlow()
    private var nextId = 0L
    private var work: Job? = null
    private var run: StripRun? = null
    private var claimingId: Long? = null
    private var unlock: StateFlow<Boolean>? = null
    private var lockWatch: Job? = null

    fun review(items: List<MediaTile>, unlock: StateFlow<Boolean>? = null) {
        if (state.value != MediaShareState.Idle || items.isEmpty() || unlock?.value == false) return
        lockWatch?.cancel()
        this.unlock = unlock
        val distinct = items.distinctBy { it.key }
        val remembered = stored.value?.shareChoice
        when {
            stored.value != null && !cleanVideos() && distinct.all { it.key.kind == MediaKind.VIDEO } ->
                check(distinct, MediaShareMode.ORIGINAL)
            remembered != null -> check(distinct, remembered.mode(), remembered = true)
            else -> mutableState.value = reviewOf(distinct)
        }
        if (unlock != null) lockWatch = viewModelScope.launch { unlock.first { !it }; dismiss() }
    }

    internal fun setRemember(remember: Boolean) {
        mutableState.value = (state.value as? MediaShareState.Review)?.takeIf { it.offerRemember }?.copy(remember = remember) ?: return
    }

    private fun reviewOf(items: List<MediaTile>) = MediaShareState.Review(items, offerRemember = true,
        videosKeepMetadata = !cleanVideos() && items.any { it.key.kind == MediaKind.VIDEO })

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
                current.copies.isNotEmpty() || current.originals.isNotEmpty() ->
                    ready(current.result.readable, current.copies, current.originals)
                else -> check(current.result.readable, current.mode)
            }
            is MediaShareState.LaunchFailed -> if (current.copies.isNotEmpty()) ready(current.items, current.copies, current.originals)
                else check(current.items, current.mode)
            else -> Unit
        }
    }

    internal fun shareVideosAsOriginal() {
        val current = state.value as? MediaShareState.Stripping ?: return
        val run = run?.takeIf { it.id == current.id && current.videos != StripVideos.NONE && !it.videosOriginal } ?: return
        run.videosOriginal = true
        val photos = run.photos
        if (photos == null) {
            mutableState.update {
                if (it is MediaShareState.Stripping && it.id == run.id) it.copy(total = it.total - run.videos.size, videos = StripVideos.NONE)
                else it
            }
            return
        }
        work?.cancel()
        finish(run, photos)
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
        val photos = items.filter { it.key.kind == MediaKind.IMAGE }
        val videos = items.filter { it.key.kind == MediaKind.VIDEO }
        val clean = cleanVideos()
        val run = StripRun(id, items, remembered, if (clean) emptySet() else videos.mapTo(HashSet()) { it.key },
            if (clean) videos else emptyList())
        this.run = run
        mutableState.value = MediaShareState.Stripping(id, 0, photos.size + run.videos.size, when {
            run.videos.isEmpty() -> StripVideos.NONE
            photos.isEmpty() -> StripVideos.ONLY
            else -> StripVideos.WITH_PHOTOS
        })
        val cleaned = export(id, photos, 0)
        if (!stripping(id)) return
        run.photos = cleaned
        if (run.videos.isEmpty() || run.videosOriginal) return finish(run, cleaned)
        val videoResult = export(id, run.videos, photos.size)
        if (!stripping(id) || run.videosOriginal) return
        finish(run, PrivateShareResult(cleaned.copies + videoResult.copies, cleaned.failed + videoResult.failed))
    }

    private suspend fun export(id: Long, items: List<MediaTile>, offset: Int): PrivateShareResult {
        if (items.isEmpty()) return PrivateShareResult(emptyList(), emptyMap())
        return exporter.export(items.map { PrivateShareSource(it.key, it.size) }) { done, _ ->
            mutableState.update {
                if (it is MediaShareState.Stripping && it.id == id && it.done < offset + done) it.copy(done = offset + done) else it
            }
        }
    }

    private fun stripping(id: Long) = (state.value as? MediaShareState.Stripping)?.id == id

    private fun finish(run: StripRun, result: PrivateShareResult) {
        this.run = null
        val originals = if (run.videosOriginal) run.originals + run.videos.map { it.key } else run.originals
        val copied = result.copies.associateBy { it.source }
        val readable = run.items.filter { it.key in copied || it.key in originals }
        val copies = readable.mapNotNull { copied[it.key] }
        if (result.failed.isEmpty()) {
            mutableState.value = readyOf(run.id, readable, copies, originals)
            return
        }
        val partial = MediaShareState.Partial(MediaShareValidation(readable, run.items.filter { it.key in result.failed }
            .map { MediaShareRejected(it, MediaShareFailure.METADATA_NOT_REMOVED) }), MediaShareMode.PRIVATE, copies, originals)
        val unsupported = result.failed.values.count { it == PrivateShareFailure.UNSUPPORTED_FORMAT }
        mutableState.value = if (unsupported > 0 && (run.remembered || copies.isEmpty())) {
            MediaShareState.Review(run.items, unsupported = unsupported, stripped = partial.takeIf { readable.isNotEmpty() },
                videosKeepMetadata = originals.isNotEmpty())
        } else partial
    }

    private fun readyOf(id: Long, items: List<MediaTile>, copies: List<PrivateShareCopy>, originals: Set<MediaKey>) =
        if (copies.isEmpty()) MediaShareState.Ready(id, items)
        else MediaShareState.Ready(id, items, MediaShareMode.PRIVATE, copies, items.mapTo(HashSet()) { it.key }.intersect(originals))

    private fun ready(items: List<MediaTile>, copies: List<PrivateShareCopy>, originals: Set<MediaKey>) {
        val keys = items.mapTo(HashSet()) { it.key }
        val kept = copies.filter { it.source in keys }
        mutableState.value = if (exporter.available(kept)) readyOf(++nextId, items, kept, originals) else reviewOf(items)
    }

    internal suspend fun claim(id: Long): MediaShareClaim? {
        val ready = state.value as? MediaShareState.Ready ?: return null
        if (locked()) return null
        if (ready.id != id || claimingId == id) return null
        val private = ready.mode == MediaShareMode.PRIVATE
        if (private && !exporter.available(ready.copies)) {
            mutableState.value = reviewOf(ready.items)
            return null
        }
        val originals = if (private) ready.items.filter { it.key in ready.originals } else ready.items
        if (originals.isEmpty()) {
            mutableState.value = MediaShareState.Idle
            return MediaShareClaim(ready.items, MediaShareMode.PRIVATE, ready.copies)
        }
        claimingId = id
        try {
            val result = validator.validate(originals)
            if (state.value != ready || locked()) return null
            if (result.rejected.isNotEmpty()) {
                val rejected = result.rejected.mapTo(HashSet()) { it.item.key }
                mutableState.value = if (!private) MediaShareState.Partial(result) else MediaShareState.Partial(
                    MediaShareValidation(ready.items.filterNot { it.key in rejected }, result.rejected),
                    MediaShareMode.PRIVATE, ready.copies, ready.originals)
                return null
            }
            mutableState.value = MediaShareState.Idle
            return if (private) MediaShareClaim(ready.items, MediaShareMode.PRIVATE, ready.copies, ready.originals)
                else MediaShareClaim(result.readable, MediaShareMode.ORIGINAL)
        } finally {
            if (claimingId == id) claimingId = null
        }
    }

    internal fun launchFailed(claim: MediaShareClaim, reason: MediaShareLaunchFailure) {
        mutableState.value = MediaShareState.LaunchFailed(claim.items, reason, claim.mode, claim.copies, claim.originals)
    }

    fun dismiss() {
        val copies = when (val current = state.value) {
            is MediaShareState.Partial -> current.copies
            is MediaShareState.Ready -> current.copies
            is MediaShareState.LaunchFailed -> current.copies
            is MediaShareState.Review -> current.stripped?.copies.orEmpty()
            is MediaShareState.Stripping -> run?.photos?.copies.orEmpty()
            else -> emptyList()
        }
        work?.cancel()
        run = null
        lockWatch?.cancel()
        lockWatch = null
        unlock = null
        mutableState.value = MediaShareState.Idle
        if (copies.isNotEmpty()) viewModelScope.launch {
            withContext(NonCancellable) { exporter.discard(copies) }
        }
    }

    private fun cleanVideos() = stored.value?.cleanSharedVideos == true

    private fun remember(mode: MediaShareMode) {
        val choice = if (mode == MediaShareMode.PRIVATE) ShareChoice.WITHOUT_METADATA else ShareChoice.ORIGINAL
        viewModelScope.launch { withContext(NonCancellable) { preferences.updateShareChoice(choice) } }
    }

    private fun ShareChoice.mode() = if (this == ShareChoice.WITHOUT_METADATA) MediaShareMode.PRIVATE else MediaShareMode.ORIGINAL

    private fun locked(): Boolean = (unlock?.value == false).also { if (it) dismiss() }
}
