package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.ToneColor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val engine: StillEditEngine,
    private val coordinator: EditCommitCoordinator,
    private val mutations: MutationCoordinator,
) : ViewModel(), CropActions, CommitActions {
    private val mutableState = MutableStateFlow(EditorState(
        item = editorItem { saved["$ITEM.$it"] },
        tool = EditorTool.entries.firstOrNull { it.name == saved.get<String>(TOOL) } ?: EditorTool.CROP,
        aspect = EditorAspect.entries.firstOrNull { it.name == saved.get<String>(ASPECT) } ?: EditorAspect.FREE,
        output = StillOutputChoice.entries.firstOrNull { it.name == saved.get<String>(OUTPUT) } ?: StillOutputChoice.PLANNED,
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
    private var generation = 0L
    private val crop = CropControl(1, { state.value.source?.let { PixelSize(it.width, it.height) } }, { state.value.recipe },
        { state.value.aspect }, ::setAspectChoice, ::live, ::commit)
    private val commits = EditCommitFlow(viewModelScope, saved, coordinator, mutations, { state.value.item },
        outputMimeType = { state.value.plan?.mimeType },
        read = { state.value.let { CommitSlice(it.commit, it.message, it.exit, it.replaceLocation, it.metadata, it.replace) } },
        write = { slice -> mutableState.update {
            it.copy(commit = slice.stage, message = slice.message, exit = slice.exit, replaceLocation = slice.location,
                metadata = slice.metadata, replace = slice.replace)
        } },
        export = { metadata, onProgress ->
            val item = state.value.item
            val recipe = history?.committed?.recipe
            if (item == null || recipe == null) EditError(EditFailure.UNREADABLE).left()
            else engine.export(item, recipe, metadata, state.value.output, onProgress)
        },
        discard = engine::discard,
        jpegOffer = { failure -> failure in JPEG_OFFERED && state.value.plan?.mimeType == state.value.source?.outputMimeType &&
            state.value.source?.jpegOnFailure == true },
    )

    init {
        viewModelScope.launch { renders.filterNotNull().collect(::render) }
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

    fun setViewport(widthPx: Int, heightPx: Int) {
        if (viewport != null || widthPx <= 0 || heightPx <= 0) return
        viewport = maxOf(widthPx, heightPx).coerceAtMost(MAX_PREVIEW)
        openSession()
    }

    override fun locationAccessChanged() {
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
                val recipe = state.value.recipe?.takeIf { previous != null } ?: restored.committed.recipe
                mutableState.update { it.copy(load = EditorLoad.Ready, source = source, recipe = recipe,
                    canUndo = restored.canUndo, canRedo = restored.canRedo) }
                renders.value = RenderRequest(opened, recipe.tone)
            })
        }
    }

    private fun restoredHistory(width: Int, height: Int): EditorHistory {
        val full = EditorEntry(EditRecipe(EditCrop(0, 0, width, height)))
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

    override fun rotateLeft() = crop.rotateLeft()

    override fun rotateRight() = crop.rotateRight()

    override fun flipHorizontal() = crop.flipHorizontal()

    override fun flipVertical() = crop.flipVertical()

    override fun setAspect(aspect: EditorAspect) = crop.setAspect(aspect)

    override fun cropEdge(edge: CropEdge, displayValue: Int) = crop.cropEdge(edge, displayValue)

    override fun nudgeEdge(edge: CropEdge, deltaPx: Int) = crop.nudgeEdge(edge, deltaPx)

    override fun cropDrag(handle: CropHandle, dx: Float, dy: Float) = crop.cropDrag(handle, dx, dy)

    override fun commitCrop() = crop.commitCrop()

    private fun setAspectChoice(aspect: EditorAspect) {
        saved[ASPECT] = aspect.name
        mutableState.update { it.copy(aspect = aspect) }
    }

    fun undo() = travel { it.undo() }

    fun redo() = travel { it.redo() }

    fun reset() {
        val source = state.value.source ?: return
        val recipe = state.value.recipe ?: return
        crop.cancelDrag()
        setAspectChoice(EditorAspect.FREE)
        live(EditRecipe(EditCrop(0, 0, source.width, source.height), version = recipe.version))
        commit()
    }

    private fun travel(step: (EditorHistory) -> EditorEntry?) {
        val history = history ?: return
        crop.cancelDrag()
        val entry = step(history) ?: return
        setAspectChoice(entry.aspect)
        live(entry.recipe)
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
        if (history.commit(EditorEntry(recipe, state.value.aspect))) persist()
    }

    private fun persist() {
        val history = history ?: return
        saved[RECIPE] = history.committed.toInts()
        saved[UNDO] = history.undoEntries.takeLast(SAVED_HISTORY_LIMIT).toInts()
        saved[REDO] = history.redoEntries.takeLast(SAVED_HISTORY_LIMIT).toInts()
        mutableState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun requestSave() {
        val current = state.value
        if (!current.changed || current.load != EditorLoad.Ready || current.commit != EditorCommitStage.None) return
        commit()
        commits.choose()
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

    override fun saveAsJpeg() {
        if (!commits.takeJpegOffer()) return
        saved[OUTPUT] = StillOutputChoice.JPEG.name
        mutableState.update { it.copy(output = StillOutputChoice.JPEG) }
        commits.choose()
    }

    override fun dismissCommit() = commits.dismiss()

    fun messageShown() = commits.messageShown()

    fun back() {
        when {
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
        const val OUTPUT = "editor.output"
        const val MAX_PREVIEW = 2048
        const val RETIRE_DELAY_MS = 1_000L
    }
}

private val JPEG_OFFERED = setOf(EditFailure.ENCODE_FAILED, EditFailure.VERIFY_FAILED, EditFailure.NO_MEMORY)

private fun EditFailure.toLoad() = when (this) {
    EditFailure.UNSUPPORTED -> EditorLoadFailure.UNSUPPORTED
    EditFailure.NO_MEMORY -> EditorLoadFailure.NO_MEMORY
    else -> EditorLoadFailure.UNREADABLE
}
