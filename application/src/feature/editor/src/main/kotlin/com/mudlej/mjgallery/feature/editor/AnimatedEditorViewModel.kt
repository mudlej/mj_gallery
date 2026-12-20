package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class AnimatedEditorViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val engine: AnimatedEditEngine,
    private val coordinator: EditCommitCoordinator,
    private val mutations: MutationCoordinator,
    store: EditSessionStore? = null,
) : ViewModel(), CommitActions, TrimActions {
    private val mutableState = MutableStateFlow(AnimatedEditorState(item = editorItem { saved["$ITEM.$it"] }))
    val state = mutableState.asStateFlow()
    private val sessions = MutableStateFlow<AnimatedEditSession?>(null)
    internal val frameSession: StateFlow<AnimatedEditSession?> = sessions.asStateFlow()
    val playback: StateFlow<PreviewPlayback> = sessions.flatMapLatest { it?.playback ?: flowOf(PreviewPlayback()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PreviewPlayback())

    private val session: AnimatedEditSession? get() = sessions.value
    private val edits = EditSession<EditRecipe>(saved, store, { EditStateFormat.encode(it) })
    private var opening: Job? = null
    private var warningsLoad: Job? = null
    private var planned: IntRange? = null
    private val locked: Boolean get() = state.value.busy
    private val trimming = TrimControl(viewModelScope, { session }, frames = { state.value.frames }, minimumMs = { 0L },
        span = { state.value.trim }, locked = { locked }, live = ::live, commit = ::commit, minimumSteps = ANIMATED_MINIMUM_STEPS)
    val thumbnails: StateFlow<List<Bitmap>?> = trimming.thumbnails
    private val commits = EditCommitFlow(viewModelScope, saved, coordinator, mutations, { state.value.item },
        outputMimeType = { state.value.source?.mimeType },
        read = { state.value.let { CommitSlice(it.commit, it.message, it.exit, it.replaceLocation, it.metadata, it.replace) } },
        write = { slice -> mutableState.update {
            it.copy(commit = slice.stage, message = slice.message, exit = slice.exit, replaceLocation = slice.location,
                metadata = slice.metadata, replace = slice.replace)
        } },
        export = { metadata, _ ->
            val item = state.value.item
            val kept = planned
            if (item == null || kept == null) EditError(EditFailure.UNREADABLE).left()
            else {
                session?.pause()
                engine.export(item, kept, metadata)
            }
        },
        discard = engine::discard,
        awaitReady = { state.first { it.load != AnimatedLoad.Loading } },
    )

    init {
        commits.restore()
    }

    fun open(item: MediaTile) = open(EditSubject.Library(item))

    fun open(item: EditSubject) {
        if (state.value.item == null) {
            item.editorFields().forEach { (name, value) -> saved["$ITEM.$name"] = value }
            mutableState.update { it.copy(item = item) }
        }
        if (session == null) openSession()
    }

    private fun openSession() {
        val item = state.value.item ?: return
        if (opening?.isActive == true) return
        mutableState.update { it.copy(load = AnimatedLoad.Loading) }
        opening = viewModelScope.launch {
            engine.open(item).fold({ failure ->
                mutableState.update { it.copy(load = AnimatedLoad.Failed(failure)) }
            }, { opened ->
                val frames = opened.frames
                val source = opened.source
                sessions.value = opened
                val kept = edits.open(AnimatedEntryFormat.recipe(frames.wholeSpan(), source)) {
                    AnimatedEntryFormat.decode(it, source, frames)
                }
                val restored = checkNotNull(edits.history)
                val span = AnimatedEntryFormat.span(restored.committed)
                planned = frames.keptFrames(span.startMs, span.endMs).let { it.first.toInt()..it.last.toInt() }
                mutableState.update { it.copy(load = AnimatedLoad.Ready, source = source, frames = frames, trim = span,
                    canUndo = restored.canUndo, canRedo = restored.canRedo,
                    message = if (kept) it.message else EditorMessage.EDITS_NOT_RESTORED) }
                opened.setRange(span.startMs, span.endMs)
                if (span.startMs > 0) opened.seekTo(frames.startPreview(span.startMs))
            })
        }
    }

    override fun loadThumbnails(count: Int, heightPx: Int) = trimming.loadThumbnails(count, heightPx)

    fun hostStopped() {
        session?.pause()
    }

    override fun togglePlay() = trimming.togglePlay()

    override fun scrub(ms: Long) = trimming.scrub(ms)

    override fun setStart(ms: Long) = trimming.setStart(ms)

    override fun setEnd(ms: Long) = trimming.setEnd(ms)

    override fun stepStart(frames: Int) = trimming.stepStart(frames)

    override fun stepEnd(frames: Int) = trimming.stepEnd(frames)

    override fun startAtPlayhead() = trimming.startAtPlayhead()

    override fun endAtPlayhead() = trimming.endAtPlayhead()

    override fun commitTrim() = trimming.commitTrim()

    private fun live(span: TrimSpan) {
        mutableState.update { it.copy(trim = span) }
        session?.setRange(span.startMs, span.endMs)
    }

    fun undo() = travel(edits::undo)

    fun redo() = travel(edits::redo)

    fun reset() {
        val frames = state.value.frames ?: return
        if (locked) return
        live(frames.wholeSpan())
        commit()
    }

    private fun travel(step: () -> EditRecipe?) {
        if (edits.history == null || locked) return
        val recipe = step() ?: return
        live(AnimatedEntryFormat.span(recipe))
        publishHistory()
    }

    private fun commit() {
        val span = state.value.trim ?: return
        val source = state.value.source ?: return
        if (edits.commit(AnimatedEntryFormat.recipe(span, source))) publishHistory()
    }

    private fun publishHistory() {
        val history = edits.history ?: return
        mutableState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun requestSave() {
        if (!state.value.canSave) return
        commit()
        mutableState.update { it.copy(preparingSave = true) }
        warningsLoad = viewModelScope.launch { loadWarnings() }
    }

    private suspend fun loadWarnings() {
        val item = state.value.item
        val kept = state.value.kept
        if (item == null || kept == null) {
            mutableState.update { it.copy(preparingSave = false) }
            return
        }
        val result = engine.warnings(item, kept)
        mutableState.update { it.copy(preparingSave = false) }
        result.fold({ error ->
            commits.failBeforeChoice(EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes))
        }, { warnings ->
            planned = kept
            mutableState.update { it.copy(warnings = warnings) }
            commits.choose()
        })
    }

    override fun locationAccessChanged() = Unit

    override fun chooseCopy() = commits.chooseCopy()

    override fun chooseReplace(locationGranted: Boolean) = commits.chooseReplace(locationGranted)

    override fun setMetadata(policy: EditMetadataPolicy) = commits.setMetadata(policy)

    override fun takeTrashConsent(): IntentSender? = commits.takeTrashConsent()

    override fun trashResult(approved: Boolean) = commits.trashResult(approved)

    override fun trashLaunchFailed() = commits.trashLaunchFailed()

    override fun trashOriginal() = commits.trashOriginal()

    override fun takeLocationRequest(): Boolean = commits.takeLocationRequest()

    override fun locationResult(granted: Boolean) = commits.locationResult(granted)

    override fun takeConsent(): IntentSender? = commits.takeConsent()

    override fun consentResult(approved: Boolean) = commits.consentResult(approved)

    override fun consentLaunchFailed() = commits.consentLaunchFailed()

    override fun cancelExport() = commits.cancelExport()

    override fun dismissCommit() = commits.dismiss()

    fun messageShown() = commits.messageShown()

    fun back() {
        when {
            state.value.preparingSave -> {
                warningsLoad?.cancel()
                mutableState.update { it.copy(preparingSave = false) }
            }
            commits.back() -> Unit
            state.value.confirmingDiscard -> keepEditing()
            else -> requestClose()
        }
    }

    fun requestClose() {
        val current = state.value
        if (current.busy || current.commit != EditorCommitStage.None) return
        if (current.changed) mutableState.update { it.copy(confirmingDiscard = true) }
        else commits.close()
    }

    override fun confirmDiscard() {
        mutableState.update { it.copy(confirmingDiscard = false) }
        commits.close()
    }

    override fun keepEditing() = mutableState.update { it.copy(confirmingDiscard = false) }

    override fun onCleared() {
        edits.close(discard = state.value.exit != null)
        val current = session
        sessions.value = null
        current?.close()
    }

    private companion object {
        const val ITEM = "editor.item"
    }
}
