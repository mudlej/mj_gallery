package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditDetail
import com.mudlej.mjgallery.media.edit.EditFinish
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorStagesTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val models = Models()

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(): EditorViewModel = models.editor(engine, FakeCoordinator(), SavedStateHandle()).apply {
        open(tile())
        setViewport(1080, 900)
        idle()
    }

    private fun EditorViewModel.finish(change: (EditFinish) -> EditFinish) {
        change { it.copy(finish = change(it.finish)) }
        finishChange()
        idle()
    }

    @Test fun `vignette renders with the frame, and the Crop tab leaves vignette and grain out while the frame moves`() {
        val model = opened()
        val session = engine.sessions.single()
        model.selectTool(EditorTool("detail"))
        model.finish { it.copy(vignette = 40, grain = 20, grainSeed = 5) }
        assertEquals(EditFinish(40, 20, 5) to true, session.recipes.last().first.finish to session.recipes.last().second)
        val count = session.recipes.size
        model.rotateRight()
        idle()
        assertEquals(count, session.recipes.size)
        model.selectTool(EditorTool.CROP)
        idle()
        assertEquals(count, session.recipes.size)
        model.cropEdge(CropEdge.LEFT, 40)
        idle()
        model.cropEdge(CropEdge.LEFT, 60)
        idle()
        assertEquals(count + 1, session.recipes.size)
        assertEquals(false, session.recipes.last().second)
        model.commitCrop()
        idle()
        assertEquals(count + 2, session.recipes.size)
        assertEquals(true, session.recipes.last().second)
        assertNotEquals(EditCrop(0, 0, 400, 300), session.recipes.last().first.crop)
        assertEquals(session.recipes.last().first.crop, model.state.value.recipe?.crop)
    }

    @Test fun `a crop with no vignette or grain renders nothing new and grain keeps its first seed`() {
        val model = opened()
        val session = engine.sessions.single()
        model.cropEdge(CropEdge.TOP, 30)
        model.commitCrop()
        idle()
        assertEquals(1, session.recipes.size)
        val seed = { checkNotNull(model.state.value.recipe).finish.grainSeed }
        model.change { DetailField.GRAIN.set(it, 30, ::newGrainSeed) }
        model.finishChange()
        val first = seed()
        assertNotEquals(0L, first)
        model.change { DetailField.GRAIN.set(it, 0, ::newGrainSeed) }
        model.change { DetailField.GRAIN.set(it, 70, ::newGrainSeed) }
        model.finishChange()
        assertEquals(first, seed())
        model.reset()
        assertEquals(0L, seed())
    }

    @Test fun `a detail slider draws drafts while it moves, then one sharp render with the zoomed area`() {
        val model = opened()
        val session = engine.sessions.single()
        model.selectTool(EditorTool("detail"))
        model.viewArea(EditCrop(10, 10, 110, 90), 400, 320)
        idle()
        val renders = session.recipes.size
        val areas = session.areas.size
        for (value in listOf(10, 20, 30)) {
            model.draftChange { DetailField.SHARPNESS.set(it, value, ::newGrainSeed) }
            idle()
        }
        assertEquals(listOf(10, 20, 30), session.drafts.map { it.detail.sharpness })
        assertEquals(renders to areas, session.recipes.size to session.areas.size)
        model.finishChange()
        idle()
        assertEquals(30, session.recipes.last().first.detail.sharpness)
        assertEquals(areas + 1, session.areas.size)
        assertEquals(0, session.left)
        model.change { DetailField.VIGNETTE.set(it, 20, ::newGrainSeed) }
        idle()
        assertEquals(3, session.drafts.size)
        assertEquals(EditDetail(sharpness = 30), model.state.value.recipe?.detail)
        assertTrue(model.state.value.canUndo)
        model.undo()
        idle()
        assertEquals(EditDetail.NONE, model.state.value.recipe?.detail)
    }

    @Test fun `a zoomed view asks the session for its area once and lets it go at the fit`() {
        val model = opened()
        val session = engine.sessions.single()
        model.viewArea(EditCrop(10, 10, 110, 90), 400, 320)
        idle()
        model.viewArea(EditCrop(10, 10, 110, 90), 400, 320)
        idle()
        assertEquals(listOf(EditCrop(10, 10, 110, 90)), session.areas)
        assertEquals(1, session.recipes.size)
        model.change { it.copy(finish = EditFinish(vignette = 10)) }
        idle()
        assertEquals(2, session.areas.size)
        model.viewArea(null, 0, 0)
        idle()
        assertEquals(1, session.left)
        assertNull(model.preview.value?.area)
    }

    @Test fun `the zoom keeps the point under the fingers, stays in the picture and is limited`() {
        val fit = PreviewFit(0.25f, 10f, 20f)
        val region = EditCrop(0, 0, 4000, 3000)
        val window = androidx.compose.ui.geometry.Rect(10f, 20f, 1010f, 770f)
        val view = ZoomView(PreviewZoom.FIT, PixelSize(4000, 3000), EditOrientation())
        val zoomed = view.transformed(fit, fit, region, window, androidx.compose.ui.geometry.Offset(260f, 207.5f), androidx.compose.ui.geometry.Offset.Zero, 2f)
        assertEquals(2f, zoomed.factor)
        val after = zoomedFit(fit, region, window, ZoomView(zoomed, view.source, view.orientation))
        assertEquals(1000f, (260f - after.originX) / after.scale, 0.5f)
        assertEquals(750f, (207.5f - after.originY) / after.scale, 0.5f)
        assertEquals(16f, largestZoom(fit))
        assertEquals(16f, zoomed.stepped(true, 16f).stepped(true, 16f).stepped(true, 16f).stepped(true, 16f).factor)
        assertEquals(PreviewZoom.FIT, zoomed.stepped(false, 16f))
        val corner = zoomedFit(fit, region, window, ZoomView(PreviewZoom(4f, 0f, 0f), view.source, view.orientation))
        assertEquals(window.left, corner.originX, 0.01f)
        assertEquals(window.top, corner.originY, 0.01f)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val orientation = EditOrientation(turns, mirrored)
            val point = sourcePoint(displayPoint(123f, 456f, view.source, orientation).x, displayPoint(123f, 456f, view.source, orientation).y,
                view.source, orientation)
            assertEquals(123f, point.x, 0.001f)
            assertEquals(456f, point.y, 0.001f)
        }
        val area = visibleArea(after, window, region, view.source, EditOrientation(), 0.5f)
        assertNull(area)
        val sharp = checkNotNull(visibleArea(zoomedFit(fit, region, window, ZoomView(PreviewZoom(8f, 1000f, 750f), view.source,
            view.orientation)), window, region, view.source, EditOrientation(), 0.5f))
        assertTrue(sharp.area.left in 0..1000 && sharp.area.right in 1000..4000, "${sharp.area}")
        assertEquals((sharp.area.width * 2f).toInt().toFloat(), sharp.width.toFloat(), 1f)
    }
}
