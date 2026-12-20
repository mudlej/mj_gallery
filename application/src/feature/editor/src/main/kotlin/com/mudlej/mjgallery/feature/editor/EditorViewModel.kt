package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.MutationCoordinator
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditContents
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.PictureFailure
import com.mudlej.mjgallery.media.edit.PictureImport
import com.mudlej.mjgallery.media.edit.PicturePolicy
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.stillPreviewKey
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ConcurrentHashMap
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
    sessions: EditSessionStore? = null,
    private val pictures: PictureImport? = null,
) : ViewModel(), CropActions, CommitActions {
    private val mutableState = MutableStateFlow(EditorState(
        item = editorItem { saved["$ITEM.$it"] },
        tool = saved.get<String>(TOOL)?.let { EditorTool(restoredToolId(it)).also { tool -> saved[TOOL] = tool.id } } ?: EditorTool.CROP,
        aspect = EditorAspect.entries.firstOrNull { it.name == saved.get<String>(ASPECT) } ?: EditorAspect.FREE,
        output = StillOutputChoice.entries.firstOrNull { it.name == saved.get<String>(OUTPUT) } ?: StillOutputChoice.PLANNED,
    ))
    val state = mutableState.asStateFlow()
    private val mutablePreview = MutableStateFlow<EditorPreview?>(null)
    val preview = mutablePreview.asStateFlow()

    private class RenderRequest(val session: StillEditSession, val recipe: EditRecipe, val finish: Boolean, val area: EditorAreaRequest?,
        val draft: Boolean) {
        val key: Any = listOf(stillPreviewKey(recipe, finish), draft)
    }

    private val mutablePlaced = MutableStateFlow<Long?>(null)

    val placed = mutablePlaced.asStateFlow()

    private val renders = MutableStateFlow<RenderRequest?>(null)
    private val renderedSession = MutableStateFlow<StillEditSession?>(null)
    private var session: StillEditSession? = null
    private val retiring = mutableListOf<StillEditSession>()
    private val edits = PhotoEditSession(saved, sessions)
    private val kept = ConcurrentHashMap<ContentHash, ByteArray>()

    val contents = EditContents { hash -> kept[hash] ?: edits.content(hash)?.also { kept[hash] = it } }
    private var viewport: Int? = null
    private var opening: Job? = null
    private var generation = 0L
    private var area: EditorAreaRequest? = null
    private var cropMoving = false
    private var warpDrawn: EditWarp? = null
    private var drafting = false
    private var holdsArea = false
    private var requested: Any? = null
    internal val lookThumbnails = LookThumbnails(viewModelScope) { session }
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
            val recipe = edits.history?.committed?.recipe
            if (item == null || recipe == null) EditError(EditFailure.UNREADABLE).left()
            else engine.export(item, recipe, contents, metadata, state.value.output, onProgress)
        },
        discard = engine::discard,
        jpegOffer = { failure -> failure in JPEG_OFFERED && state.value.plan?.mimeType == state.value.source?.outputMimeType &&
            state.value.source?.jpegOnFailure == true },
        awaitReady = { state.first { it.load != EditorLoad.Loading } },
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
                opened.useContents(contents)
                val source = opened.source
                val kept = edits.open(source.width, source.height)
                if (!kept) setAspectChoice(EditorAspect.FREE)
                val restored = checkNotNull(edits.history)
                val recipe = state.value.recipe?.takeIf { previous != null } ?: crop.inside(restored.committed.recipe, source.width, source.height)
                mutableState.update { it.copy(load = EditorLoad.Ready, source = source, recipe = recipe,
                    canUndo = restored.canUndo, canRedo = restored.canRedo,
                    message = if (kept) it.message else EditorMessage.EDITS_NOT_RESTORED) }
                request(force = true)
            })
        }
    }

    private suspend fun render(request: RenderRequest) {
        val current = request.session
        if (current !== session) return
        val shown = mutablePreview.value?.takeIf { it.original === current.original && it.key == request.key }
        val view = try {
            val bitmap = shown?.bitmap ?: if (request.draft) current.renderDraft(request.recipe, request.finish)
                else current.render(request.recipe, request.finish)
            val zoomed = request.area?.takeIf { !request.draft }?.let {
                holdsArea = true
                current.renderArea(request.recipe, it.area, it.width, it.height, request.finish)
            }
            if (request.area == null && !request.draft && holdsArea) {
                holdsArea = false
                current.leaveArea()
            }
            bitmap to zoomed
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            return
        } catch (failure: Throwable) {
            if (holdsArea) {
                holdsArea = false
                runCatching { current.leaveArea() }
            }
            mutableState.update { it.copy(message = EditorMessage.PREVIEW_FAILED) }
            if (current === session) {
                if (mutablePreview.value?.original !== current.original) mutablePreview.value = null
                renderedSession.value = current
            }
            return
        }
        if (current !== session) return
        mutablePreview.value = EditorPreview(view.first, current.original, request.recipe, request.key, ++generation, view.second)
        renderedSession.value = current
    }

    private fun request(force: Boolean = false) {
        val current = session ?: return
        val recipe = state.value.recipe?.let { shown -> warpDrawn?.let { shown.copy(warp = it) } ?: shown } ?: return
        val next = RenderRequest(current, recipe, finishShown(), area, drafting)
        val key = listOf(next.key, area)
        if (!force && key == requested) return
        requested = key
        renders.value = next
    }

    private fun finishShown(): Boolean = !(cropMoving && state.value.tool == EditorTool.CROP)

    fun viewArea(area: EditCrop?, width: Int, height: Int) {
        val next = area?.let { EditorAreaRequest(it, width.coerceAtLeast(1), height.coerceAtLeast(1)) }
        if (next == this.area) return
        this.area = next
        request()
    }

    private fun retire(old: StillEditSession) {
        retiring.add(old)
        viewModelScope.launch {
            renderedSession.first { it != null && it !== old }
            delay(RETIRE_DELAY_MS)
            if (retiring.remove(old)) old.close()
        }
    }

    fun selectTool(tool: EditorTool) {
        saved[TOOL] = tool.id
        mutableState.update { it.copy(tool = tool) }
        request()
    }

    fun setTone(field: ToneField, value: Int) {
        val recipe = state.value.recipe ?: return
        val tone = field.set(recipe.tone, value.coerceIn(-EDIT_ADJUSTMENT_LIMIT, EDIT_ADJUSTMENT_LIMIT))
        if (tone == recipe.tone) return
        live(recipe.copy(tone = tone))
    }

    fun commitTone() = commit()

    fun change(transform: (EditRecipe) -> EditRecipe) {
        val recipe = state.value.recipe ?: return
        val changed = transform(recipe)
        if (changed != recipe) live(changed)
    }

    fun finishChange() {
        commit()
        if (drafting) {
            drafting = false
            request()
        }
    }

    fun draftChange(transform: (EditRecipe) -> EditRecipe) {
        drafting = true
        change(transform)
    }

    fun keepContent(bytes: ByteArray, onKept: (ContentHash?) -> Unit) {
        viewModelScope.launch {
            val hash = edits.keep(bytes)
            if (hash == null) mutableState.update { it.copy(message = EditorMessage.MARK_NOT_KEPT) } else kept[hash] = bytes
            onKept(hash)
        }
    }

    fun addPicture(uri: Uri) {
        val reader = pictures ?: return
        viewModelScope.launch {
            val opened = state.first { it.recipe != null || it.load is EditorLoad.Failed }.recipe ?: return@launch
            val stored = reader.read(uri, PicturePolicy.TOTAL_PIXELS - PicturePolicy.used(opened)).fold({ failure ->
                mutableState.update { it.copy(message = when (failure) {
                    PictureFailure.UNREADABLE -> EditorMessage.PICTURE_UNREADABLE
                    PictureFailure.NO_MEMORY -> EditorMessage.PICTURE_NO_MEMORY
                    PictureFailure.NO_ROOM -> EditorMessage.PICTURE_NO_ROOM
                }) }
                return@launch
            }, { it })
            val hash = edits.keep(stored.bytes)
            if (hash == null) {
                mutableState.update { it.copy(message = EditorMessage.MARK_NOT_KEPT) }
                return@launch
            }
            kept[hash] = stored.bytes
            val recipe = state.value.recipe ?: return@launch
            val source = state.value.source ?: return@launch
            val view = MarkView(PixelSize(source.width, source.height), recipe.orientation, recipe.warp)
            val mark = MarkupEdits.picture(MarkupEdits.nextId(recipe), hash, stored.size, recipe, view)
            live(MarkupEdits.added(recipe, mark))
            commit()
            mutablePlaced.value = mark.id
        }
    }

    fun placedShown() {
        mutablePlaced.value = null
    }

    override fun rotateLeft() = crop.rotateLeft()

    override fun rotateRight() = crop.rotateRight()

    override fun flipHorizontal() = crop.flipHorizontal()

    override fun flipVertical() = crop.flipVertical()

    override fun setAspect(aspect: EditorAspect) = crop.setAspect(aspect)

    override fun cropEdge(edge: CropEdge, displayValue: Int) = moving { crop.cropEdge(edge, displayValue) }

    override fun nudgeEdge(edge: CropEdge, deltaPx: Int) = moving { crop.nudgeEdge(edge, deltaPx) }

    override fun cropDrag(handle: CropHandle, dx: Float, dy: Float) = moving { crop.cropDrag(handle, dx, dy) }

    override fun commitCrop() {
        cropMoving = false
        crop.commitCrop()
        request()
    }

    fun setWarp(shown: EditWarp) = moving {
        if (warpDrawn == null) warpDrawn = mutablePreview.value?.recipe?.warp ?: state.value.recipe?.warp
        crop.setWarp(shown)
    }

    fun commitWarp() {
        cropMoving = false
        warpDrawn = null
        commit()
        request()
    }

    private fun moving(change: () -> Unit) {
        cropMoving = true
        change()
    }

    private fun setAspectChoice(aspect: EditorAspect) {
        saved[ASPECT] = aspect.name
        mutableState.update { it.copy(aspect = aspect) }
    }

    fun undo() = travel(edits::undo)

    fun redo() = travel(edits::redo)

    fun reset() {
        val source = state.value.source ?: return
        val recipe = state.value.recipe ?: return
        crop.cancelDrag()
        cropMoving = false
        warpDrawn = null
        drafting = false
        setAspectChoice(EditorAspect.FREE)
        live(EditRecipe(EditCrop(0, 0, source.width, source.height), version = recipe.version))
        commit()
    }

    private fun travel(step: () -> EditorEntry?) {
        if (edits.history == null) return
        crop.cancelDrag()
        cropMoving = false
        warpDrawn = null
        drafting = false
        val entry = step() ?: return
        setAspectChoice(entry.aspect)
        live(entry.recipe)
        publishHistory()
    }

    private fun live(recipe: EditRecipe) {
        mutableState.update { it.copy(recipe = recipe) }
        request()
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
        val current = state.value
        if (!current.changed || current.load != EditorLoad.Ready || current.commit != EditorCommitStage.None) return
        commit()
        viewArea(null, 0, 0)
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
        val metadata = state.value.metadata
        if (!commits.takeJpegOffer()) return
        saved[OUTPUT] = StillOutputChoice.JPEG.name
        mutableState.update { it.copy(output = StillOutputChoice.JPEG) }
        commits.choose(metadata)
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
        edits.close(discard = state.value.exit != null)
        session?.close()
        retiring.forEach { it.close() }
        session = null
        retiring.clear()
    }

    private companion object {
        const val ITEM = "editor.item"
        const val TOOL = "editor.tool"
        const val ASPECT = "editor.aspect"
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
