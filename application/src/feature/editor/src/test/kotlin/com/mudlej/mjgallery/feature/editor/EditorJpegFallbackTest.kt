package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.StillOutputChoice
import com.mudlej.mjgallery.media.edit.StillSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorJpegFallbackTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val coordinator = FakeCoordinator()
    private val models = Models()
    private val item = tile(mime = "image/heic")
    private val heic = StillSource(400, 300, "image/heic", "image/heic", "heic", emptySet(), jpegOnFailure = true)

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun edited(saved: SavedStateHandle = SavedStateHandle()) = models.editor(engine, coordinator, saved).apply {
        open(item)
        setViewport(800, 600)
        idle()
        rotateRight()
    }

    @Test fun `a HEIC edit replaces in place, and a failed encode offers JPEG that the sheet then names`() {
        engine.source = heic
        val model = edited()
        model.requestSave()
        idle()
        assertEquals(ReplaceOffer.Available(EditCommitMode.REPLACE), model.state.value.replace)
        assertEquals(emptySet<EditWarning>(), model.state.value.plan?.warnings)
        engine.exportResult = EditError(EditFailure.ENCODE_FAILED).left()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.ENCODE_FAILED, jpeg = true)),
            model.state.value.commit)
        assertTrue(coordinator.requests.isEmpty())
        engine.exportResult = staged().right()
        model.saveAsJpeg()
        idle()
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        assertEquals(StillOutputChoice.JPEG, model.state.value.output)
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION), model.state.value.plan?.warnings)
        assertEquals(ReplaceOffer.Available(EditCommitMode.CONVERT), model.state.value.replace)
        model.chooseCopy()
        idle()
        assertEquals(listOf(StillOutputChoice.PLANNED, StillOutputChoice.JPEG), engine.outputs)
        assertEquals(EditCommitMode.SAVE_COPY, coordinator.requests.single().mode)
    }

    @Test fun `the JPEG offer survives process death and closing it forgets it`() {
        engine.source = heic
        engine.exportResult = EditError(EditFailure.VERIFY_FAILED).left()
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.requestSave(); first.chooseCopy(); idle()
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.editor(engine, coordinator, restored)
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.VERIFY_FAILED, jpeg = true)),
            second.state.value.commit)
        second.dismissCommit()
        assertEquals(EditorCommitStage.None, second.state.value.commit)
        assertNull(restored.get<String>("editor.commit.jpegOffer"))
        val again = SavedStateHandle(restored.keys().associateWith { restored.get<Any>(it) })
        assertEquals(EditorCommitStage.None, models.editor(engine, coordinator, again).state.value.commit)
    }

    @Test fun `the JPEG fallback keeps Remove metadata`() {
        engine.source = heic
        val model = edited()
        model.requestSave()
        model.setMetadata(EditMetadataPolicy.REMOVE)
        engine.exportResult = EditError(EditFailure.ENCODE_FAILED).left()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.ENCODE_FAILED, jpeg = true)),
            model.state.value.commit)
        engine.exportResult = staged().right()
        model.saveAsJpeg()
        idle()
        assertEquals(EditorCommitStage.Choosing, model.state.value.commit)
        assertEquals(EditMetadataPolicy.REMOVE, model.state.value.metadata)
        model.chooseCopy()
        idle()
        assertEquals(EditMetadataPolicy.REMOVE, coordinator.requests.single().metadata)
        assertEquals(listOf(EditMetadataPolicy.REMOVE, EditMetadataPolicy.REMOVE), engine.policies)
    }

    @Test fun `the JPEG offer's metadata choice survives process death`() {
        engine.source = heic
        engine.exportResult = EditError(EditFailure.VERIFY_FAILED).left()
        val saved = SavedStateHandle()
        val first = edited(saved)
        first.requestSave()
        first.setMetadata(EditMetadataPolicy.REMOVE)
        first.chooseCopy()
        idle()
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val second = models.editor(engine, coordinator, restored)
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.VERIFY_FAILED, jpeg = true)),
            second.state.value.commit)
        assertEquals(EditMetadataPolicy.REMOVE, second.state.value.metadata)
        second.open(item)
        second.setViewport(800, 600)
        idle()
        engine.exportResult = staged().right()
        second.saveAsJpeg()
        idle()
        assertEquals(EditorCommitStage.Choosing, second.state.value.commit)
        assertEquals(EditMetadataPolicy.REMOVE, second.state.value.metadata)
        second.chooseCopy()
        idle()
        assertEquals(EditMetadataPolicy.REMOVE, coordinator.requests.single().metadata)
    }

    @Test fun `a format that is not written by a HEIF encoder offers no JPEG`() {
        engine.exportResult = EditError(EditFailure.ENCODE_FAILED).left()
        val model = edited()
        model.requestSave(); model.chooseCopy(); idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.ENCODE_FAILED)), model.state.value.commit)
        model.saveAsJpeg()
        assertEquals(StillOutputChoice.PLANNED, model.state.value.output)
    }

    @Test fun `an odd result on a device that cannot write odd sizes is named as JPEG before saving`() {
        engine.source = heic.copy(oddSizes = false)
        val model = edited()
        model.nudgeEdge(CropEdge.RIGHT, -1)
        model.commitCrop()
        model.requestSave()
        idle()
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION), model.state.value.plan?.warnings)
        assertEquals("image/jpeg", model.state.value.plan?.mimeType)
        assertEquals(ReplaceOffer.Available(EditCommitMode.CONVERT), model.state.value.replace)
        engine.exportResult = EditError(EditFailure.ENCODE_FAILED).left()
        model.chooseCopy()
        idle()
        assertEquals(EditorCommitStage.Failed(EditCommitMode.SAVE_COPY, EditorFailure.Export(EditFailure.ENCODE_FAILED)), model.state.value.commit)
    }
}
