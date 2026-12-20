package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.library.EditCommitPhase
import com.mudlej.mjgallery.library.MutationFailure
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditConversionFlowTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine().apply { source = source(sameFormat = false) }
    private val coordinator = FakeCoordinator()
    private val mutations = FakeMutations()
    private val models = Models()
    private val item = tile()
    private val id = operation()
    private val result = tile(99).key

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun edited(saved: SavedStateHandle = SavedStateHandle()) = models.editor(engine, coordinator, saved, mutations).apply {
        open(item)
        setViewport(800, 600)
        idle()
        rotateRight()
    }

    private fun done(mode: EditCommitMode = EditCommitMode.CONVERT) =
        EditCommit(id, mode, EditCommitPhase.DONE, item.key, item.displayName, result)

    private fun converted(saved: SavedStateHandle = SavedStateHandle()) = edited(saved).apply {
        requestSave()
        chooseReplace()
        idle()
        coordinator.progress(id).value = done()
        idle()
    }

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) }).also { models.clear() }

    @Test fun `a verified conversion moves the original to Trash once and reports the new item`() {
        val model = converted()
        assertEquals(listOf(listOf(item.key)), mutations.prepared)
        assertTrue(model.state.value.commit is EditorCommitStage.AwaitingTrash)
        assertTrue(model.state.value.busy)
        assertSame(SENDER, model.takeTrashConsent())
        assertNull(model.takeTrashConsent())
        assertNull(model.state.value.exit)
        model.trashResult(true)
        idle()
        assertEquals(listOf(true), mutations.delivered)
        assertEquals(EditorExit(EditorResult(EditCommitMode.CONVERT, result, originalRemoved = true)), model.state.value.exit)
        assertEquals(listOf(id), coordinator.acknowledged)
        assertEquals(listOf(mutations.trashId), mutations.acknowledged)
        assertTrue(coordinator.consents.isEmpty())
    }

    @Test fun `a denied Trash request keeps both items and offers one explicit retry`() {
        val model = converted()
        model.takeTrashConsent()
        model.trashResult(false)
        idle()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), model.state.value.commit)
        assertNull(model.state.value.exit)
        assertEquals(1, mutations.prepared.size)
        model.trashOriginal()
        idle()
        assertEquals(2, mutations.prepared.size)
        model.takeTrashConsent()
        model.trashResult(true)
        idle()
        assertEquals(EditorExit(EditorResult(EditCommitMode.CONVERT, result, originalRemoved = true)), model.state.value.exit)
    }

    @Test fun `a Trash request that cannot be launched or is busy keeps the original, and OK leaves with the copy`() {
        val model = converted()
        model.takeTrashConsent()
        model.trashLaunchFailed()
        idle()
        assertEquals(listOf(mutations.trashId), mutations.launchFailures)
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), model.state.value.commit)
        mutations.acceptFailure = MutationFailure.BUSY
        model.trashOriginal()
        idle()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), model.state.value.commit)
        mutations.acceptFailure = null
        mutations.claim = MutationFailure.BUSY.left()
        model.trashOriginal()
        idle()
        assertEquals(listOf(mutations.trashId), mutations.cancelled)
        assertTrue(model.state.value.commit is EditorCommitStage.Kept)
        model.dismissCommit()
        assertEquals(EditorExit(EditorResult(EditCommitMode.CONVERT, result)), model.state.value.exit)
    }

    @Test fun `an unresolved Trash result keeps the copy without offering Trash again`() {
        mutations.deliveredStatus = MutationItemStatus.UNRESOLVED
        mutations.deliveredReason = MutationReason.VOLUME_UNAVAILABLE
        val model = converted()
        model.takeTrashConsent()
        model.trashResult(true)
        idle()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = false,
            notice = KeptNotice.UNRESOLVED), model.state.value.commit)
        assertNull(model.state.value.exit)
    }

    @Test fun `an unresolved Trash result left after process death is settled without offering Trash again`() {
        val saved = SavedStateHandle()
        converted(saved).takeTrashConsent()
        mutations.finish(MutationItemStatus.UNRESOLVED, MutationReason.PROVIDER_UNAVAILABLE)
        val restored = models.editor(engine, coordinator, saved.copied(), mutations)
        idle()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = false,
            notice = KeptNotice.UNRESOLVED), restored.state.value.commit)
        assertNull(restored.state.value.exit)
    }

    @Test fun `a finished Trash whose source changed or is missing is reported as changed and not offered again`() {
        listOf(MutationReason.SOURCE_CHANGED, MutationReason.ITEM_MISSING).forEach { reason ->
            models.clear()
            coordinator.progress(id).value = null
            val local = FakeMutations().apply {
                deliveredStatus = MutationItemStatus.UNCHANGED
                deliveredReason = reason
            }
            val model = models.editor(engine, coordinator, SavedStateHandle(), local).apply {
                open(item)
                setViewport(800, 600)
                idle()
                rotateRight()
                requestSave()
                chooseReplace()
                idle()
                coordinator.progress(id).value = done()
                idle()
            }
            model.takeTrashConsent()
            model.trashResult(true)
            idle()
            assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = false,
                notice = KeptNotice.CHANGED), model.state.value.commit, reason.name)
            assertNull(model.state.value.exit)
        }
    }

    @Test fun `an original that changed since the editor opened is never moved to Trash`() {
        mutations.current = item.copy(generationModified = item.generationModified + 1, storeGeneration = item.storeGeneration + 1)
        val model = converted()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = false), model.state.value.commit)
        model.trashOriginal()
        idle()
        assertEquals(1, mutations.prepared.size)
        assertNull(mutations.operation.value)
        mutations.current = null
        val gone = converted()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = false), gone.state.value.commit)
    }

    @Test fun `a conversion found done after process death asks nothing by itself`() {
        val saved = SavedStateHandle()
        edited(saved).apply { requestSave(); chooseReplace(); idle() }
        val restored = saved.copied()
        val second = models.editor(engine, coordinator, restored, mutations)
        assertEquals(EditorCommitStage.Committing(EditCommitMode.CONVERT, id), second.state.value.commit)
        coordinator.progress(id).value = done()
        idle()
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), second.state.value.commit)
        assertTrue(mutations.prepared.isEmpty())
        assertNull(restored.get<String>("editor.commit.id"))
        val third = models.editor(engine, coordinator, restored.copied(), mutations)
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), third.state.value.commit)
        third.trashOriginal()
        idle()
        assertEquals(1, mutations.prepared.size)
    }

    @Test fun `death while Android's Trash request shows is settled from the journal, never launched again`() {
        val saved = SavedStateHandle()
        converted(saved).takeTrashConsent()
        val restored = saved.copied()
        val second = models.editor(engine, coordinator, restored, mutations)
        assertEquals(EditorCommitStage.Removing, second.state.value.commit)
        idle()
        assertEquals(1, mutations.recovered)
        assertEquals(listOf(mutations.trashId), mutations.cancelled)
        assertEquals(EditorCommitStage.Kept(EditorResult(EditCommitMode.CONVERT, result), canTrash = true), second.state.value.commit)
        second.trashResult(true)
        idle()
        assertEquals(1, mutations.prepared.size)
        assertTrue(second.state.value.commit is EditorCommitStage.Kept)
    }

    @Test fun `the chosen mode and metadata policy survive process death during the write consent`() {
        engine.source = source()
        val saved = SavedStateHandle()
        edited(saved).apply {
            requestSave()
            setMetadata(EditMetadataPolicy.REMOVE)
            chooseReplace()
            idle()
            takeConsent()
        }
        val second = models.editor(engine, coordinator, saved.copied(), mutations).apply { open(item); setViewport(800, 600) }
        idle()
        assertEquals(EditorCommitStage.ConsentPending, second.state.value.commit)
        assertEquals(EditMetadataPolicy.REMOVE, second.state.value.metadata)
        second.consentResult(true)
        idle()
        val request = coordinator.requests.single()
        assertEquals(EditCommitMode.REPLACE to EditMetadataPolicy.REMOVE, request.mode to request.metadata)
        assertEquals(listOf(EditMetadataPolicy.REMOVE), engine.policies)
        val third = models.editor(engine, coordinator, saved.copied(), mutations)
        assertEquals(EditMetadataPolicy.REMOVE, third.state.value.metadata)
    }

    @Test fun `metadata is kept unless switched for this save and the switch is never remembered`() {
        engine.source = source()
        val model = edited()
        model.requestSave()
        assertEquals(EditMetadataPolicy.KEEP, model.state.value.metadata)
        model.setMetadata(EditMetadataPolicy.REMOVE)
        model.dismissCommit()
        model.requestSave()
        assertEquals(EditMetadataPolicy.KEEP, model.state.value.metadata)
        model.setMetadata(EditMetadataPolicy.REMOVE)
        model.chooseCopy()
        idle()
        assertEquals(EditMetadataPolicy.REMOVE, coordinator.requests.single().metadata)
        model.setMetadata(EditMetadataPolicy.KEEP)
        assertEquals(EditMetadataPolicy.REMOVE, model.state.value.metadata)
    }
}
