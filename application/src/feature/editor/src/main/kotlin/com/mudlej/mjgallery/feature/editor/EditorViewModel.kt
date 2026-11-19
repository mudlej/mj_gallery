package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.media.edit.CropAspect
import com.mudlej.mjgallery.media.edit.CropCorner
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.CropFrame
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.ToneColor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val engine: StillEditEngine,
    private val coordinator: EditCommitCoordinator,
) : ViewModel() {
    private val mutableState = MutableStateFlow(EditorState(
        item = editorItem { saved["$ITEM.$it"] },
        tool = EditorTool.entries.firstOrNull { it.name == saved.get<String>(TOOL) } ?: EditorTool.CROP,
        aspect = EditorAspect.entries.firstOrNull { it.name == saved.get<String>(ASPECT) } ?: EditorAspect.FREE,
    ))
    val state = mutableState.asStateFlow()
    private val mutablePreview = MutableStateFlow<EditorPreview?>(null)
    val preview = mutablePreview.asStateFlow()

    private class RenderRequest(val session: StillEditSession, val tone: ToneColor)

    private val renders = MutableStateFlow<RenderRequest?>(null)
    private var session: StillEditSession? = null
    private val retiring = mutableListOf<StillEditSession>()
    private var history: EditorHistory? = null
    private var viewport: Int? = null
    private var opening: Job? = null
    private var work: Job? = null
    private var exportCancellable = false
    private var dragStart: CropFrame? = null
    private var generation = 0L

    init {
        viewModelScope.launch { renders.filterNotNull().collect(::render) }
        val id = saved.get<String>(COMMIT_ID)?.let { OperationId.create(it).getOrNull() }
        val mode = EditCommitMode.entries.firstOrNull { it.name == saved.get<String>(COMMIT_MODE) }
        if (id != null && mode != null) {
            mutableState.update { it.copy(commit = EditorCommitStage.Committing(mode, id)) }
            work = viewModelScope.launch { observe(mode, id) }
        }
    }

    fun open(item: MediaTile) {
        if (state.value.item == null) {
            item.editorFields().forEach { (name, value) -> saved["$ITEM.$name"] = value }
            mutableState.update { it.copy(item = item) }
        }
        if (session == null) openSession()
    }

    fun setViewport(widthPx: Int, heightPx: Int) {
        if (viewport != null || widthPx <= 0 || heightPx <= 0) return
        viewport = maxOf(widthPx, heightPx).coerceAtMost(MAX_PREVIEW)
        openSession()
    }

    fun locationAccessChanged() {
        if (session != null) openSession()
    }

    private fun openSession() {
        val item = state.value.item ?: return
        val size = viewport ?: return
        if (opening?.isActive == true) return
        if (session == null) mutableState.update { it.copy(load = EditorLoad.Loading) }
        opening = viewModelScope.launch {
            engine.open(item, size, size).fold({ error ->
                if (session == null) mutableState.update { it.copy(load = EditorLoad.Failed(error.failure.toLoad(),
                    error.requiredBytes, error.availableBytes)) }
            }, { opened ->
                val previous = session
                if (previous != null) retire(previous)
                session = opened
                val source = opened.source
                val restored = history ?: restoredHistory(source.width, source.height)
                history = restored
                val recipe = state.value.recipe?.takeIf { previous != null } ?: restored.committed
                mutableState.update { it.copy(load = EditorLoad.Ready, source = source, recipe = recipe,
                    canUndo = restored.canUndo, canRedo = restored.canRedo) }
                renders.value = RenderRequest(opened, recipe.tone)
            })
        }
    }

    private fun restoredHistory(width: Int, height: Int): EditorHistory {
        val full = EditRecipe(EditCrop(0, 0, width, height))
        val recipe = saved.get<IntArray>(RECIPE)?.toRecipe(width, height) ?: return EditorHistory(full)
        val undo = saved.get<IntArray>(UNDO)?.toRecipes(width, height).orEmpty()
        val redo = saved.get<IntArray>(REDO)?.toRecipes(width, height).orEmpty()
        return EditorHistory(recipe, undo, redo)
    }

    private suspend fun render(request: RenderRequest) {
        if (request.session !== session) return
        val bitmap = try {
            request.session.render(request.tone)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            return
        }
        if (request.session !== session) return
        mutablePreview.value = EditorPreview(bitmap, request.session.original, request.tone, ++generation)
    }

    private fun retire(old: StillEditSession) {
        retiring.add(old)
        viewModelScope.launch {
            mutablePreview.first { it != null && it.original !== old.original }
            delay(RETIRE_DELAY_MS)
            if (retiring.remove(old)) old.close()
        }
    }

    fun selectTool(tool: EditorTool) {
        saved[TOOL] = tool.name
        mutableState.update { it.copy(tool = tool) }
    }

    fun setTone(field: ToneField, value: Int) {
        val recipe = state.value.recipe ?: return
        val tone = field.set(recipe.tone, value.coerceIn(-EDIT_ADJUSTMENT_LIMIT, EDIT_ADJUSTMENT_LIMIT))
        if (tone == recipe.tone) return
        live(recipe.copy(tone = tone))
    }

    fun commitTone() = commit()

    fun rotateLeft() = orient(true) { it.rotatedCounterClockwise() }

    fun rotateRight() = orient(true) { it.rotatedClockwise() }

    fun flipHorizontal() = orient(false) { it.flippedHorizontally() }

    fun flipVertical() = orient(false) { it.flippedVertically() }

    private fun orient(turn: Boolean, change: (EditOrientation) -> EditOrientation) {
        val recipe = state.value.recipe ?: return
        if (dragStart != null) return
        if (turn) setAspectChoice(state.value.aspect.rotated)
        live(recipe.copy(orientation = change(recipe.orientation)))
        commit()
    }

    fun setAspect(aspect: EditorAspect) {
        val recipe = state.value.recipe ?: return
        if (dragStart != null) return
        setAspectChoice(aspect)
        val frame = frame(recipe, aspect) ?: return
        live(applyFrame(recipe, frame.constrained()))
        commit()
    }

    private fun setAspectChoice(aspect: EditorAspect) {
        saved[ASPECT] = aspect.name
        mutableState.update { it.copy(aspect = aspect) }
    }

    fun cropEdge(edge: CropEdge, displayValue: Int) {
        val recipe = state.value.recipe ?: return
        val frame = frame(recipe, state.value.aspect) ?: return
        live(applyFrame(recipe, frame.moveEdge(edge, displayValue)))
    }

    fun nudgeEdge(edge: CropEdge, deltaPx: Int) {
        val rect = state.value.displayCrop ?: return
        val value = when (edge) {
            CropEdge.LEFT -> rect.left
            CropEdge.TOP -> rect.top
            CropEdge.RIGHT -> rect.right
            CropEdge.BOTTOM -> rect.bottom
        }
        cropEdge(edge, value + deltaPx)
    }

    fun cropDrag(handle: CropHandle, dx: Float, dy: Float) {
        val recipe = state.value.recipe ?: return
        val start = dragStart ?: frame(recipe, state.value.aspect)?.constrained()?.also { dragStart = it } ?: return
        val x = dx.roundToInt()
        val y = dy.roundToInt()
        val r = start.rect
        val moved = when (handle) {
            CropHandle.MOVE -> start.moveBy(x, y)
            CropHandle.LEFT -> start.moveEdge(CropEdge.LEFT, r.left + x)
            CropHandle.RIGHT -> start.moveEdge(CropEdge.RIGHT, r.right + x)
            CropHandle.TOP -> start.moveEdge(CropEdge.TOP, r.top + y)
            CropHandle.BOTTOM -> start.moveEdge(CropEdge.BOTTOM, r.bottom + y)
            CropHandle.TOP_LEFT -> start.moveCorner(CropCorner.TOP_LEFT, r.left + x, r.top + y)
            CropHandle.TOP_RIGHT -> start.moveCorner(CropCorner.TOP_RIGHT, r.right + x, r.top + y)
            CropHandle.BOTTOM_LEFT -> start.moveCorner(CropCorner.BOTTOM_LEFT, r.left + x, r.bottom + y)
            CropHandle.BOTTOM_RIGHT -> start.moveCorner(CropCorner.BOTTOM_RIGHT, r.right + x, r.bottom + y)
        }
        live(applyFrame(recipe, moved))
    }

    fun commitCrop() {
        dragStart = null
        commit()
    }

    fun undo() = travel { it.undo() }

    fun redo() = travel { it.redo() }

    fun reset() {
        val source = state.value.source ?: return
        val recipe = state.value.recipe ?: return
        dragStart = null
        setAspectChoice(EditorAspect.FREE)
        live(EditRecipe(EditCrop(0, 0, source.width, source.height), version = recipe.version))
        commit()
    }

    private fun travel(step: (EditorHistory) -> EditRecipe?) {
        val history = history ?: return
        dragStart = null
        val recipe = step(history) ?: return
        val aspect = state.value.aspect
        if (aspect != EditorAspect.FREE && frame(recipe, aspect)?.let { it.constrained().rect == it.rect } != true) {
            setAspectChoice(EditorAspect.FREE)
        }
        live(recipe)
        persist()
    }

    private fun live(recipe: EditRecipe) {
        val previous = state.value.recipe
        mutableState.update { it.copy(recipe = recipe) }
        val current = session
        if (current != null && previous?.tone != recipe.tone) renders.value = RenderRequest(current, recipe.tone)
    }

    private fun commit() {
        val history = history ?: return
        val recipe = state.value.recipe ?: return
        if (history.commit(recipe)) persist()
    }

    private fun persist() {
        val history = history ?: return
        saved[RECIPE] = history.committed.toInts()
        saved[UNDO] = history.undoEntries.takeLast(SAVED_HISTORY_LIMIT).toInts()
        saved[REDO] = history.redoEntries.takeLast(SAVED_HISTORY_LIMIT).toInts()
        mutableState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    private fun frame(recipe: EditRecipe, aspect: EditorAspect): CropFrame? {
        val source = state.value.source ?: return null
        val size = EditGeometry.displaySize(source.width, source.height, recipe.orientation)
        val rect = EditGeometry.toDisplay(recipe.crop, source.width, source.height, recipe.orientation)
        val ratio = when (aspect) {
            EditorAspect.FREE -> null
            EditorAspect.ORIGINAL -> reduced(size.width, size.height)
            else -> CropAspect(aspect.width, aspect.height)
        }
        return CropFrame(size.width, size.height, rect, ratio)
    }

    private fun applyFrame(recipe: EditRecipe, frame: CropFrame): EditRecipe {
        val source = checkNotNull(state.value.source)
        return recipe.copy(crop = EditGeometry.toSource(frame.rect, source.width, source.height, recipe.orientation))
    }

    fun requestSave() {
        val current = state.value
        if (!current.changed || current.load != EditorLoad.Ready || current.commit != EditorCommitStage.None) return
        commit()
        mutableState.update { it.copy(commit = EditorCommitStage.Choosing) }
    }

    fun chooseCopy() {
        if (state.value.commit != EditorCommitStage.Choosing) return
        export(EditCommitMode.SAVE_COPY)
    }

    fun chooseReplace() {
        val current = state.value
        val item = current.item ?: return
        if (current.commit != EditorCommitStage.Choosing || current.source?.sameFormat != true) return
        mutableState.update { it.copy(commit = EditorCommitStage.RequestingConsent) }
        work = viewModelScope.launch {
            coordinator.writeConsent(item.key).fold(
                { failure -> fail(EditCommitMode.REPLACE, EditorFailure.Commit(failure)) },
                { sender -> mutableState.update { it.copy(commit = EditorCommitStage.AwaitingConsent(sender)) } },
            )
        }
    }

    fun takeConsent(): IntentSender? {
        val stage = state.value.commit as? EditorCommitStage.AwaitingConsent ?: return null
        if (stage.launched) return null
        mutableState.update { it.copy(commit = EditorCommitStage.AwaitingConsent(stage.sender, launched = true)) }
        return stage.sender
    }

    fun consentResult(approved: Boolean) {
        if (state.value.commit !is EditorCommitStage.AwaitingConsent) return
        if (approved) export(EditCommitMode.REPLACE)
        else mutableState.update { it.copy(commit = EditorCommitStage.None, message = EditorMessage.CONSENT_DENIED) }
    }

    fun consentLaunchFailed() {
        if (state.value.commit !is EditorCommitStage.AwaitingConsent) return
        mutableState.update { it.copy(commit = EditorCommitStage.None, message = EditorMessage.CONSENT_UNAVAILABLE) }
    }

    private fun export(mode: EditCommitMode) {
        val item = state.value.item ?: return
        val recipe = history?.committed ?: return
        mutableState.update { it.copy(commit = EditorCommitStage.Exporting(mode)) }
        exportCancellable = true
        work = viewModelScope.launch {
            var staged: StagedEdit? = null
            var handedOff = false
            try {
                val exported = engine.export(item, recipe).fold({ error ->
                    fail(mode, EditorFailure.Export(error.failure, error.requiredBytes, error.availableBytes))
                    return@launch
                }, { it })
                staged = exported
                currentCoroutineContext().ensureActive()
                exportCancellable = false
                val request = EditCommitRequest(item, mode, exported.file, exported.mimeType, exported.extension,
                    exported.bytes, exported.sha256)
                val id = withContext(NonCancellable) { coordinator.commit(request) }.fold({ failure ->
                    fail(mode, EditorFailure.Commit(failure))
                    return@launch
                }, { it })
                handedOff = true
                saved[COMMIT_ID] = id.value
                saved[COMMIT_MODE] = mode.name
                mutableState.update { it.copy(commit = EditorCommitStage.Committing(mode, id)) }
                observe(mode, id)
            } finally {
                exportCancellable = false
                val leftover = staged
                if (leftover != null && !handedOff) withContext(NonCancellable) { engine.discard(leftover) }
            }
        }
    }

    private suspend fun observe(mode: EditCommitMode, id: OperationId) {
        val commit = coordinator.observe(id).first { it == null || it.terminal || it.phase == EditCommitPhase.NEEDS_RESTORE }
        saved.remove<String>(COMMIT_ID)
        saved.remove<String>(COMMIT_MODE)
        when {
            commit == null -> fail(mode, EditorFailure.Lost)
            commit.phase == EditCommitPhase.DONE -> {
                coordinator.acknowledge(id)
                mutableState.update { it.copy(exit = EditorExit(EditorResult(mode, commit.result))) }
            }
            commit.phase == EditCommitPhase.NEEDS_RESTORE || !commit.originalKept ->
                fail(mode, EditorFailure.Commit(commit.failure ?: EditCommitFailure.INTERRUPTED), originalKept = false)
            else -> {
                coordinator.acknowledge(id)
                fail(mode, EditorFailure.Commit(commit.failure ?: EditCommitFailure.PROVIDER_FAILED))
            }
        }
    }

    private fun fail(mode: EditCommitMode, failure: EditorFailure, originalKept: Boolean = true) {
        mutableState.update { it.copy(commit = EditorCommitStage.Failed(mode, failure, originalKept)) }
    }

    fun cancelExport() {
        if (state.value.commit !is EditorCommitStage.Exporting || !exportCancellable) return
        exportCancellable = false
        work?.cancel()
        mutableState.update { it.copy(commit = EditorCommitStage.None) }
    }

    fun dismissCommit() {
        when (val stage = state.value.commit) {
            EditorCommitStage.Choosing -> mutableState.update { it.copy(commit = EditorCommitStage.None) }
            is EditorCommitStage.Failed -> mutableState.update {
                if (stage.originalKept) it.copy(commit = EditorCommitStage.None) else it.copy(exit = EditorExit(null))
            }
            else -> Unit
        }
    }

    fun messageShown() = mutableState.update { it.copy(message = null) }

    fun back() {
        val current = state.value
        when {
            current.commit is EditorCommitStage.Exporting -> cancelExport()
            current.commit == EditorCommitStage.Choosing || current.commit is EditorCommitStage.Failed -> dismissCommit()
            current.commit != EditorCommitStage.None -> Unit
            current.confirmingDiscard -> keepEditing()
            else -> requestClose()
        }
    }

    fun requestClose() {
        val current = state.value
        if (current.busy || current.commit != EditorCommitStage.None) return
        if (current.changed) mutableState.update { it.copy(confirmingDiscard = true) }
        else mutableState.update { it.copy(exit = EditorExit(null)) }
    }

    fun confirmDiscard() = mutableState.update { it.copy(confirmingDiscard = false, exit = EditorExit(null)) }

    fun keepEditing() = mutableState.update { it.copy(confirmingDiscard = false) }

    override fun onCleared() {
        session?.close()
        retiring.forEach { it.close() }
        session = null
        retiring.clear()
    }

    private companion object {
        const val ITEM = "editor.item"
        const val TOOL = "editor.tool"
        const val ASPECT = "editor.aspect"
        const val RECIPE = "editor.recipe"
        const val UNDO = "editor.undo"
        const val REDO = "editor.redo"
        const val COMMIT_ID = "editor.commit.id"
        const val COMMIT_MODE = "editor.commit.mode"
        const val MAX_PREVIEW = 2048
        const val RETIRE_DELAY_MS = 1_000L
    }
}

private fun EditFailure.toLoad() = when (this) {
    EditFailure.UNSUPPORTED -> EditorLoadFailure.UNSUPPORTED
    EditFailure.NO_MEMORY -> EditorLoadFailure.NO_MEMORY
    else -> EditorLoadFailure.UNREADABLE
}

private fun reduced(width: Int, height: Int): CropAspect {
    var a = width
    var b = height
    while (b != 0) { val t = a % b; a = b; b = t }
    return CropAspect(width / a, height / a)
}
