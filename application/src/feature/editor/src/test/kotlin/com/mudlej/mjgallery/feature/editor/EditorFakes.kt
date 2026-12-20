package com.mudlej.mjgallery.feature.editor

import android.content.IntentSender
import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.EditCommitRequest
import com.mudlej.mjgallery.library.editReplaceMode
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StillEditEngine
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.StillAreaView
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.StillSource
import com.mudlej.mjgallery.media.edit.ToneColor
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

@Suppress("UNCHECKED_CAST")
internal fun <T> placeholder(type: Class<T>): T {
    val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
    val unsafe = field.get(null)
    return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, type) as T
}

internal val SENDER: IntentSender by lazy { placeholder(IntentSender::class.java) }

internal fun tile(id: Long = 7, mime: String = "image/jpeg", kind: MediaKind = MediaKind.IMAGE) = MediaTile(
    MediaKey.create("external_primary", kind, id).getOrNull()!!, "IMG_$id.jpg", mime, 400, 300, 0, 10, 10, 3, 2048)

internal fun operation(value: String = "op-1") = OperationId.create(value).getOrNull()!!

internal fun source(width: Int = 400, height: Int = 300, sameFormat: Boolean = true, warnings: Set<EditWarning> = emptySet()) =
    StillSource(width, height, "image/jpeg", if (sameFormat) "image/jpeg" else "image/png", if (sameFormat) "jpg" else "png", warnings)

internal class FakeSession(override val source: StillSource) : StillEditSession {
    override val original: Bitmap = placeholder(Bitmap::class.java)
    val rendered: Bitmap = placeholder(Bitmap::class.java)
    val recipes = mutableListOf<Pair<EditRecipe, Boolean>>()
    val tones: List<ToneColor> get() = recipes.map { it.first.tone }
    val areas = mutableListOf<EditCrop>()
    var area: StillAreaView? = null
    var left = 0
    var gate: CompletableDeferred<Unit>? = null
    var renderFailure: Throwable? = null
    var closed = false

    override suspend fun render(recipe: EditRecipe, finish: Boolean): Bitmap {
        recipes += recipe to finish
        gate?.await()
        renderFailure?.let { throw it }
        return rendered
    }

    val drafts = mutableListOf<EditRecipe>()

    override suspend fun renderDraft(recipe: EditRecipe, finish: Boolean): Bitmap {
        drafts += recipe
        return rendered
    }

    override suspend fun renderArea(recipe: EditRecipe, area: EditCrop, width: Int, height: Int, finish: Boolean): StillAreaView? {
        areas += area
        return this.area
    }

    override fun leaveArea() {
        left++
    }

    val looks = mutableListOf<Pair<EditRecipe, List<EditRecipe>>>()
    var looksFailure: Throwable? = null
    var lookCount: Int? = null

    override suspend fun renderLooks(recipe: EditRecipe, looks: List<EditRecipe>, side: Int): List<Bitmap> {
        this.looks += recipe to looks
        looksFailure?.let { throw it }
        return looks.map { rendered }.let { drawn -> lookCount?.let { drawn.take(it) } ?: drawn }
    }

    override fun close() { closed = true }
}

internal class FakeEngine : StillEditEngine {
    var source = source()
    var openFailure: EditError? = null
    val sessions = mutableListOf<FakeSession>()
    val opened = mutableListOf<Pair<Int, Int>>()
    var renderFailure: Throwable? = null
    var exportResult: Either<EditError, StagedEdit> = staged().right()
    val outputs = mutableListOf<StillOutputChoice>()
    var exportGate: CompletableDeferred<Unit>? = null
    var exportIgnoresCancel = false
    var exportCancelledOutside = false
    val exports = mutableListOf<EditRecipe>()
    val policies = mutableListOf<EditMetadataPolicy>()
    val discarded = mutableListOf<StagedEdit>()
    var progressBeforeGate: List<Int?> = emptyList()

    override fun supports(mimeType: String) = true

    val subjects = mutableListOf<EditSubject>()

    override suspend fun open(item: EditSubject, maxPreviewWidth: Int, maxPreviewHeight: Int): Either<EditError, StillEditSession> {
        subjects += item
        opened += maxPreviewWidth to maxPreviewHeight
        openFailure?.let { return it.left() }
        return FakeSession(source).also { it.renderFailure = renderFailure; sessions += it }.right()
    }

    override suspend fun export(item: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy, output: StillOutputChoice,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        subjects += item
        exports += recipe
        policies += metadata
        outputs += output
        progressBeforeGate.forEach(onProgress)
        exportGate?.let { gate ->
            if (exportIgnoresCancel) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            else gate.await()
        }
        if (exportCancelledOutside) throw kotlin.coroutines.cancellation.CancellationException("cancelled outside")
        return exportResult.map { it.copy(metadata = metadata) }
    }

    override suspend fun discard(staged: StagedEdit) { discarded += staged }
}

internal fun staged(metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP) =
    StagedEdit(File("staged.jpg"), "image/jpeg", "jpg", 300, 300, 1234, "abc", metadata)

internal class FakeCoordinator : EditCommitCoordinator {
    var consent: Either<EditCommitFailure, IntentSender> = SENDER.right()
    var commitResult: Either<EditCommitFailure, OperationId> = operation().right()
    var restoreResult: Either<EditCommitFailure, Unit> = Unit.right()
    var offer: Either<EditCommitFailure, EditCommitMode>? = null
    var commitGate: CompletableDeferred<Unit>? = null
    val requests = mutableListOf<EditCommitRequest>()
    val consents = mutableListOf<MediaKey>()
    val restores = mutableListOf<OperationId>()
    val acknowledged = mutableListOf<OperationId>()
    val commits = mutableMapOf<OperationId, MutableStateFlow<EditCommit?>>()
    val interruptedEntries = MutableStateFlow<List<EditCommit>>(emptyList())

    fun progress(id: OperationId) = commits.getOrPut(id) { MutableStateFlow(null) }

    override fun start(scope: CoroutineScope) = Unit

    override suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender> {
        consents += source
        return consent
    }

    val offers = mutableListOf<MediaTile>()

    override suspend fun replaceMode(source: MediaTile, outputMimeType: String): Either<EditCommitFailure, EditCommitMode> {
        offers += source
        return offer ?: editReplaceMode(source.mimeType, outputMimeType).right()
    }

    override suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId> {
        requests += request
        commitGate?.await()
        commitResult.onRight { id ->
            progress(id).value = EditCommit(id, request.mode, EditCommitPhase.ACCEPTED, (request.source as? EditSubject.Library)?.tile?.key, request.source.displayName)
        }
        return commitResult
    }

    override fun observe(id: OperationId): Flow<EditCommit?> = progress(id)

    override fun interrupted(): Flow<List<EditCommit>> = interruptedEntries

    override suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit> {
        restores += id
        return restoreResult
    }

    override suspend fun acknowledge(id: OperationId) { acknowledged += id }
}

internal class Models {
    private val stores = mutableListOf<ViewModelStore>()
    val sessionRoot: File by lazy { Files.createTempDirectory("edit-session").toFile().apply { deleteOnExit() } }

    fun sessions(): EditSessionStore = FileEditSessionStore(sessionRoot, Dispatchers.Main)

    fun <T : ViewModel> create(type: Class<T>, build: () -> T): T {
        val store = ViewModelStore().also { stores += it }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: Class<V>): V = build() as V
        }
        return ViewModelProvider(store, factory)[type]
    }

    fun editor(engine: FakeEngine, coordinator: FakeCoordinator, saved: SavedStateHandle = SavedStateHandle(),
        mutations: FakeMutations = FakeMutations(), sessions: EditSessionStore = sessions()) =
        create(EditorViewModel::class.java) { EditorViewModel(saved, engine, coordinator, mutations, sessions) }

    fun clear() = stores.forEach { it.clear() }
}
