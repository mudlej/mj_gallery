package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import com.mudlej.mjgallery.media.edit.VIDEO_OUTPUT_MIME_TYPE
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import com.mudlej.mjgallery.media.edit.VideoEditSession
import com.mudlej.mjgallery.media.edit.VideoPlayback
import com.mudlej.mjgallery.media.edit.VideoSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class VideoEditorViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val engine: VideoEditEngine,
    private val coordinator: EditCommitCoordinator,
    private val mutations: MutationCoordinator,
) : ViewModel(), CropActions, CommitActions {
    private val mutableState = MutableStateFlow(VideoEditorState(
        item = editorItem { saved["$ITEM.$it"] },
        tool = VideoEditorTool.entries.firstOrNull { it.name == saved.get<String>(TOOL) } ?: VideoEditorTool.TRIM,
        aspect = EditorAspect.entries.firstOrNull { it.name == saved.get<String>(ASPECT) } ?: EditorAspect.FREE,
    ))
    val state = mutableState.asStateFlow()
    private val sessions = MutableStateFlow<VideoEditSession?>(null)
    internal val frameSession: StateFlow<VideoEditSession?> = sessions.asStateFlow()
    val playback: StateFlow<VideoPlayback> = sessions.flatMapLatest { it?.playback ?: flowOf(VideoPlayback()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, VideoPlayback())
    private val mutableThumbnails = MutableStateFlow<List<Bitmap>?>(null)
    val thumbnails = mutableThumbnails.asStateFlow()

    private val session: VideoEditSession? get() = sessions.value
    private var history: EditorHistory? = null
    private var opening: Job? = null
    private var thumbnailLoad: Job? = null
    private var warningsLoad: Job? = null
    private var suspended = false
    private var planned: EditRecipe? = null
    private val locked: Boolean get() = state.value.busy
    private val crop = CropControl(2, { state.value.source?.let { PixelSize(it.width, it.height) } }, { state.value.recipe },
        { state.value.aspect }, ::setAspectChoice, ::live, ::commit)
    private val commits = EditCommitFlow(viewModelScope, saved, coordinator, mutations, { state.value.item },
        outputMimeType = { VIDEO_OUTPUT_MIME_TYPE },
        read = { state.value.let { CommitSlice(it.commit, it.message, it.exit, it.replaceLocation, it.metadata, it.replace) } },
        write = { slice -> mutableState.update {
            it.copy(commit = slice.stage, message = slice.message, exit = slice.exit, replaceLocation = slice.location,
                metadata = slice.metadata, replace = slice.replace)
        } },
        export = { metadata, onProgress ->
            val item = state.value.item
            val recipe = planned
            val current = session
            if (item == null || recipe == null || current == null) EditError(EditFailure.UNREADABLE).left()
            else {
                suspended = true
                current.suspendForExport()
                engine.export(item, recipe, metadata, onProgress)
            }
        },
        discard = engine::discard,
        afterExport = ::resumePreview,
    )

    init {
        commits.restore()
    }

    fun open(item: MediaTile) {
        if (state.value.item == null) {
            item.editorFields().forEach { (name, value) -> saved["$ITEM.$name"] = value }
            mutableState.update { it.copy(item = item) }
        }
        if (session == null) openSession()
    }

    private fun openSession() {
        val item = state.value.item ?: return
        if (opening?.isActive == true) return
        mutableState.update { it.copy(load = EditorLoad.Loading) }
        opening = viewModelScope.launch {
            engine.open(item).fold({ error ->
                mutableState.update { it.copy(load = EditorLoad.Failed(error.failure.toVideoLoad(), error.requiredBytes,
                    error.availableBytes)) }
            }, { opened ->
                val source = opened.source
                if (source.durationMs <= 0 || source.width < 2 || source.height < 2 || !(source.frameDurationMs > 0)) {
                    opened.close()
                    mutableState.update { it.copy(load = EditorLoad.Failed(EditorLoadFailure.UNREADABLE)) }
                    return@fold
                }
                val restored = history ?: restoredHistory(source)
                history = restored
                val recipe = restored.committed.recipe
                sessions.value = opened
                mutableState.update { it.copy(load = EditorLoad.Ready, source = source, recipe = recipe,
                    canUndo = restored.canUndo, canRedo = restored.canRedo) }
                sync(null, recipe)
                val video = checkNotNull(recipe.video)
                if (video.trimStartMs > 0) opened.seekTo(video.trimStartMs)
            })
        }
    }

    private fun restoredHistory(source: VideoSource): EditorHistory {
        val recipe = saved.get<LongArray>(RECIPE)?.toVideoRecipe(source) ?: return EditorHistory(EditorEntry(source.fullRecipe()))
        val undo = saved.get<LongArray>(UNDO)?.toVideoRecipes(source).orEmpty()
        val redo = saved.get<LongArray>(REDO)?.toVideoRecipes(source).orEmpty()
        return EditorHistory(recipe, undo, redo)
    }

    fun loadThumbnails(count: Int, heightPx: Int) {
        val current = session ?: return
        if (thumbnailLoad != null || count <= 0 || heightPx <= 0) return
        thumbnailLoad = viewModelScope.launch { mutableThumbnails.value = current.thumbnails(count, heightPx) }
    }

    fun hostStopped() {
        session?.pause()
    }

    fun selectTool(tool: VideoEditorTool) {
        saved[TOOL] = tool.name
        mutableState.update { it.copy(tool = tool) }
    }

    fun togglePlay() {
        val current = session ?: return
        if (current.playback.value.playing) current.pause() else current.play()
    }

    fun scrub(ms: Long) {
        val source = state.value.source ?: return
        session?.seekTo(ms.coerceIn(0, source.durationMs))
    }

    fun setStart(ms: Long) = moveStart(ms)

    fun setEnd(ms: Long) = moveEnd(ms)

    fun stepStart(frames: Int) {
        val steps = frames() ?: return
        val video = state.value.trim ?: return
        moveStart(steps.stepStart(video.trimStartMs, frames))
    }

    fun stepEnd(frames: Int) {
        val steps = frames() ?: return
        val video = state.value.trim ?: return
        moveEnd(steps.stepEnd(video.trimEndMs, frames))
    }

    fun startAtPlayhead() {
        val current = session ?: return
        if (locked) return
        current.pause()
        moveStart(current.playback.value.positionMs)
        commit()
    }

    fun endAtPlayhead() {
        val current = session ?: return
        if (locked) return
        current.pause()
        moveEnd(current.playback.value.positionMs)
        commit()
    }

    private fun frames(): TrimFrames? = state.value.source?.let { TrimFrames(it.frameDurationMs, it.durationMs) }

    fun commitTrim() = commit()

    private fun moveStart(ms: Long) {
        val source = state.value.source ?: return
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        val steps = frames() ?: return
        if (locked) return
        val start = ms.coerceIn(0L, (video.trimEndMs - source.minimumLengthMs()).coerceAtLeast(0L))
        if (start == video.trimStartMs) return
        live(recipe.copy(video = video.copy(trimStartMs = start)))
        session?.seekTo(steps.startPreview(start))
    }

    private fun moveEnd(ms: Long) {
        val source = state.value.source ?: return
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        val steps = frames() ?: return
        if (locked) return
        val end = ms.coerceIn((video.trimStartMs + source.minimumLengthMs()).coerceAtMost(source.durationMs), source.durationMs)
        if (end == video.trimEndMs) return
        live(recipe.copy(video = video.copy(trimEndMs = end)))
        session?.seekTo(steps.endPreview(video.trimStartMs, end))
    }

    fun setMuted(muted: Boolean) {
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        if (video.muted == muted || locked) return
        live(recipe.copy(video = video.copy(muted = muted)))
        commit()
    }

    fun setVolume(volume: Int) {
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        val value = volume.coerceIn(0, VIDEO_MAX_VOLUME)
        if (video.muted || video.volume == value || locked) return
        live(recipe.copy(video = video.copy(volume = value)))
    }

    fun commitVolume() = commit()

    override fun rotateLeft() = unlocked { crop.rotateLeft() }

    override fun rotateRight() = unlocked { crop.rotateRight() }

    override fun flipHorizontal() = unlocked { crop.flipHorizontal() }

    override fun flipVertical() = unlocked { crop.flipVertical() }

    override fun setAspect(aspect: EditorAspect) = unlocked { crop.setAspect(aspect) }

    override fun cropEdge(edge: CropEdge, displayValue: Int) = unlocked { crop.cropEdge(edge, displayValue) }

    override fun nudgeEdge(edge: CropEdge, deltaPx: Int) = unlocked { crop.nudgeEdge(edge, deltaPx) }

    override fun cropDrag(handle: CropHandle, dx: Float, dy: Float) = unlocked { crop.cropDrag(handle, dx, dy) }

    override fun commitCrop() = crop.commitCrop()

    private inline fun unlocked(action: () -> Unit) {
        if (!locked) action()
    }

    private fun setAspectChoice(aspect: EditorAspect) {
        saved[ASPECT] = aspect.name
        mutableState.update { it.copy(aspect = aspect) }
    }

    fun undo() = travel { it.undo() }

    fun redo() = travel { it.redo() }

    fun reset() {
        val source = state.value.source ?: return
        if (locked) return
        crop.cancelDrag()
        setAspectChoice(EditorAspect.FREE)
        live(source.fullRecipe())
        commit()
    }

    private fun travel(step: (EditorHistory) -> EditorEntry?) {
        val history = history ?: return
        if (locked) return
        crop.cancelDrag()
        val entry = step(history) ?: return
        setAspectChoice(entry.aspect)
        live(entry.recipe)
        persist()
    }

    private fun live(recipe: EditRecipe) {
        val previous = state.value.recipe
        mutableState.update { it.copy(recipe = recipe) }
        sync(previous, recipe)
    }

    private fun sync(previous: EditRecipe?, recipe: EditRecipe) {
        val current = session ?: return
        val video = recipe.video ?: return
        val before = previous?.video
        if (before?.trimStartMs != video.trimStartMs || before.trimEndMs != video.trimEndMs) {
            current.setRange(video.trimStartMs, video.trimEndMs)
        }
        if (before?.muted != video.muted || before.volume != video.volume) current.setAudio(video.muted, video.volume)
    }

    private fun commit() {
        val history = history ?: return
        val recipe = state.value.recipe ?: return
        if (history.commit(EditorEntry(recipe, state.value.aspect))) persist()
    }

    private fun persist() {
        val history = history ?: return
        saved[RECIPE] = history.committed.toVideoLongs()
        saved[UNDO] = history.undoEntries.takeLast(SAVED_HISTORY_LIMIT).toVideoLongs()
        saved[REDO] = history.redoEntries.takeLast(SAVED_HISTORY_LIMIT).toVideoLongs()
        mutableState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun requestSave() {
        if (!state.value.canSave) return
        commit()
        mutableState.update { it.copy(preparingSave = true) }
        warningsLoad = viewModelScope.launch { loadWarnings(open = true) }
    }

    override fun locationAccessChanged() {
        if (state.value.commit != EditorCommitStage.Choosing || warningsLoad?.isActive == true) return
        warningsLoad = viewModelScope.launch { loadWarnings(open = false) }
    }

    private suspend fun loadWarnings(open: Boolean) {
        val item = state.value.item
        val recipe = if (open) history?.committed?.recipe else planned
        val source = state.value.source
        if (item == null || recipe == null || source == null) {
            mutableState.update { it.copy(preparingSave = false) }
            return
        }
        val result = engine.warnings(item, recipe)
        mutableState.update { it.copy(preparingSave = false) }
        result.fold({ error ->
            if (open) commits.failBeforeChoice(EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes))
        }, { warnings ->
            planned = recipe
            mutableState.update { it.copy(warnings = source.warnings + warnings) }
            if (open) commits.choose()
        })
    }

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

    private fun resumePreview() {
        if (!suspended) return
        suspended = false
        session?.resumeAfterExport()
    }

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
        val current = session
        sessions.value = null
        current?.close()
    }

    private companion object {
        const val ITEM = "editor.item"
        const val TOOL = "video.tool"
        const val ASPECT = "video.aspect"
        const val RECIPE = "video.recipe"
        const val UNDO = "video.undo"
        const val REDO = "video.redo"
    }
}

private fun EditFailure.toVideoLoad() = when (this) {
    EditFailure.UNSUPPORTED -> EditorLoadFailure.UNSUPPORTED
    EditFailure.NO_MEMORY -> EditorLoadFailure.NO_MEMORY
    else -> EditorLoadFailure.UNREADABLE
}
