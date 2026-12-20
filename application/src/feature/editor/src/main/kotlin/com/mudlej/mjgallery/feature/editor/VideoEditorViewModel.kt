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
import com.mudlej.mjgallery.media.edit.ConstantRateFrames
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import com.mudlej.mjgallery.media.edit.VideoEditSession
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.ToneColor
import com.mudlej.mjgallery.media.edit.VideoSpeed
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.tonedCopies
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
class VideoEditorViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val engine: VideoEditEngine,
    private val coordinator: EditCommitCoordinator,
    private val mutations: MutationCoordinator,
    store: EditSessionStore? = null,
) : ViewModel(), CropActions, CommitActions, TrimActions, PartActions {
    private val mutableState = MutableStateFlow(VideoEditorState(
        item = editorItem { saved["$ITEM.$it"] },
        tool = saved.get<String>(TOOL)?.let { VideoEditorTool(restoredToolId(it)).also { tool -> saved[TOOL] = tool.id } } ?: VideoEditorTool.TRIM,
        aspect = EditorAspect.entries.firstOrNull { it.name == saved.get<String>(ASPECT) } ?: EditorAspect.FREE,
        part = saved.get<Int>(PART) ?: 0,
        parted = saved.get<Boolean>(PARTED) ?: false,
    ))
    val state = mutableState.asStateFlow()
    private val sessions = MutableStateFlow<VideoEditSession?>(null)
    internal val frameSession: StateFlow<VideoEditSession?> = sessions.asStateFlow()
    val playback: StateFlow<PreviewPlayback> = sessions.flatMapLatest { it?.playback ?: flowOf(PreviewPlayback()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PreviewPlayback())

    private val session: VideoEditSession? get() = sessions.value
    private val edits = EditSession(saved, store, VideoEntryFormat::encode, EditorEntry::sameAs)
    private var opening: Job? = null
    private var warningsLoad: Job? = null
    private var suspended = false
    private var planned: EditRecipe? = null
    private val locked: Boolean get() = state.value.let { it.preparingSave || it.commit.busy }
    private val crop = CropControl(2, { state.value.source?.let { PixelSize(it.width, it.height) } }, { state.value.recipe },
        { state.value.aspect }, ::setAspectChoice, ::live, ::commit)
    private val frames = { state.value.source?.let { ConstantRateFrames(it.frameDurationMs, it.durationMs) } }
    private val minimumMs = { state.value.let { it.source?.minimumLengthMs(it.trim?.speed ?: VideoSpeed.NORMAL) ?: 0L } }
    private val trimming = TrimControl(viewModelScope, { session }, frames = frames, minimumMs = minimumMs,
        span = { state.value.chosen }, locked = { locked }, live = ::liveTrim, commit = ::commit,
        limits = { state.value.let { s -> s.parts?.let { TrimParts.limits(it, s.part, s.source?.durationMs ?: 0L) } } })
    private val cutting = PartsControl({ session }, frames, minimumMs, parts = { state.value.parts }, chosen = { state.value.part },
        locked = { locked }, apply = ::liveParts, choose = ::choosePart, commit = ::commit)
    val thumbnails: StateFlow<List<Bitmap>?> = trimming.thumbnails
    private val lookFrames = MutableStateFlow<List<Bitmap>?>(null)
    val lookThumbnails: StateFlow<List<Bitmap>?> = lookFrames.asStateFlow()
    private var lookLoad: Job? = null
    private val commits = EditCommitFlow(viewModelScope, saved, coordinator, mutations, { state.value.item },
        outputMimeType = { state.value.output?.mimeType },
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
        awaitReady = { state.first { it.load != EditorLoad.Loading } },
    )

    private val frameSaves = VideoFrameFlow(viewModelScope, saved, engine, coordinator, { state.value.item }, { state.value.recipe },
        { session }) { saving, message ->
        mutableState.update { it.copy(frameSaving = saving, message = message ?: it.message) }
    }

    init {
        commits.restore()
        frameSaves.restore()
    }

    fun saveFrame() {
        if (state.value.canSaveFrame) frameSaves.save()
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
                sessions.value = opened
                val kept = edits.open(EditorEntry(source.fullRecipe())) { VideoEntryFormat.decode(it, source) }
                val restored = checkNotNull(edits.history)
                val recipe = restored.committed.recipe
                val parts = checkNotNull(recipe.video).parts
                if (!kept) forgetScreen()
                planned = recipe
                mutableState.update { it.copy(load = EditorLoad.Ready, source = source, recipe = recipe,
                    canUndo = restored.canUndo, canRedo = restored.canRedo, part = it.part.coerceIn(0, parts.lastIndex),
                    message = if (kept) it.message else EditorMessage.EDITS_NOT_RESTORED) }
                sync(null, recipe)
                val video = checkNotNull(recipe.video)
                if (video.trimStartMs > 0) opened.seekTo(video.trimStartMs)
            })
        }
    }

    private fun forgetScreen() {
        setAspectChoice(EditorAspect.FREE)
        choosePart(0)
        markParted(false)
    }

    override fun loadThumbnails(count: Int, heightPx: Int) = trimming.loadThumbnails(count, heightPx)

    fun hostStopped() {
        session?.pause()
    }

    fun selectTool(tool: VideoEditorTool) {
        saved[TOOL] = tool.id
        mutableState.update { it.copy(tool = tool) }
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

    override fun split() = cutting.split()

    override fun removePart() = cutting.removePart()

    override fun previousPart() = cutting.previousPart()

    override fun nextPart() = cutting.nextPart()

    override fun choosePartAt(ms: Long) = cutting.choosePartAt(ms)

    override fun canSplitAt(positionMs: Long) = cutting.canSplitAt(positionMs)

    private fun liveTrim(span: TrimSpan) {
        val parts = state.value.parts ?: return
        liveParts(TrimParts.replace(parts, state.value.part.coerceIn(0, parts.lastIndex), span), state.value.part)
    }

    private fun liveParts(parts: List<TrimSpan>, chosen: Int) {
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        choosePart(chosen)
        if (parts.size > 1 && !state.value.parted) markParted(true)
        live(recipe.copy(video = video.copy(parts = parts.map { VideoRange(it.startMs, it.endMs) })))
    }

    private fun markParted(parted: Boolean) {
        saved[PARTED] = parted
        mutableState.update { it.copy(parted = parted) }
    }

    private fun choosePart(index: Int) {
        saved[PART] = index
        mutableState.update { it.copy(part = index) }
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

    fun setSpeed(speed: VideoSpeed) {
        val recipe = state.value.recipe ?: return
        val video = recipe.video ?: return
        if (video.speed == speed || locked || !state.value.allows(speed)) return
        live(recipe.copy(video = video.copy(speed = speed)))
        commit()
    }

    fun setTone(field: ToneField, value: Int) = unlocked { state.value.recipe?.let { recipe -> toned(recipe, field, value)?.let(::live) } }

    fun commitTone() = commit()

    fun loadLookThumbnails(heightPx: Int) {
        val current = session ?: return
        if (lookLoad != null) return
        lookLoad = viewModelScope.launch {
            try {
                val frame = current.thumbnails(listOf(current.playback.value.positionMs * 1000), heightPx).firstOrNull()
                if (frame == null) lookLoad = null
                else lookFrames.value = try {
                    tonedCopies(frame, Looks.all.map { it.tone(Looks.FULL) })
                } finally {
                    frame.recycle()
                }
            } catch (cancelled: CancellationException) {
                lookLoad = null
                throw cancelled
            } catch (_: Throwable) {
                lookLoad = null
            }
        }
    }

    fun setWholeTone(tone: ToneColor) = unlocked { state.value.recipe?.takeIf { it.tone != tone }?.let { live(it.copy(tone = tone)) } }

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

    fun undo() = travel(edits::undo)

    fun redo() = travel(edits::redo)

    fun reset() {
        val source = state.value.source ?: return
        if (locked) return
        crop.cancelDrag()
        setAspectChoice(EditorAspect.FREE)
        choosePart(0)
        markParted(false)
        live(source.fullRecipe())
        commit()
    }

    private fun travel(step: () -> EditorEntry?) {
        if (edits.history == null || locked) return
        crop.cancelDrag()
        val before = state.value.parts.orEmpty()
        val entry = step() ?: return
        setAspectChoice(entry.aspect)
        val after = checkNotNull(entry.recipe.video).parts.map { TrimSpan(it.startMs, it.endMs) }
        choosePart(TrimParts.chosenAfter(before, after, state.value.part))
        live(entry.recipe)
        publishHistory()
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
        if (before?.kept != video.kept) current.setParts(video.kept)
        if (before?.muted != video.muted || before.volume != video.volume) current.setAudio(video.muted, video.volume)
        if (before?.speed != video.speed) current.setSpeed(video.speed)
        if (previous?.tone != recipe.tone) current.setTone(recipe.tone)
    }

    private fun commit() {
        val recipe = state.value.recipe ?: return
        if (edits.commit(EditorEntry(recipe, state.value.aspect))) publishHistory()
    }

    private fun publishHistory() {
        val history = edits.history ?: return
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
        val recipe = if (open) edits.history?.committed?.recipe else planned
        if (item == null || recipe == null) {
            mutableState.update { it.copy(preparingSave = false) }
            return
        }
        val result = engine.planSave(item, recipe)
        mutableState.update { it.copy(preparingSave = false) }
        result.fold({ error ->
            if (open) commits.failBeforeChoice(EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes))
        }, { output ->
            planned = recipe
            mutableState.update { it.copy(warnings = output.warnings, output = output) }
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
            state.value.frameSaving && frameSaves.cancel() -> Unit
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
        lookLoad?.cancel()
        lookFrames.value = null
        edits.close(discard = state.value.exit != null)
        val current = session
        sessions.value = null
        current?.close()
    }

    private companion object {
        const val ITEM = "editor.item"
        const val TOOL = "video.tool"
        const val ASPECT = "video.aspect"
        const val PART = "video.part"
        const val PARTED = "video.parted"
    }
}

private fun EditFailure.toVideoLoad() = when (this) {
    EditFailure.UNSUPPORTED -> EditorLoadFailure.UNSUPPORTED
    EditFailure.UNDECODABLE -> EditorLoadFailure.UNDECODABLE
    EditFailure.NO_MEMORY -> EditorLoadFailure.NO_MEMORY
    else -> EditorLoadFailure.UNREADABLE
}
