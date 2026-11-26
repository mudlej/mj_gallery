package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HideControlTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val models = Models()
    private val source = PixelSize(400, 300)

    @BeforeEach fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    private fun opened(saved: SavedStateHandle = SavedStateHandle()): EditorViewModel =
        models.editor(engine, FakeCoordinator(), saved).apply {
            open(tile())
            setViewport(1080, 900)
            idle()
        }

    private val EditorViewModel.recipe get() = checkNotNull(state.value.recipe)

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) }).also { models.clear() }

    @Test fun `a new area sits in the middle of the frame, follows a straightened picture and is redacted in black`() {
        val recipe = EditRecipe(EditCrop(100, 60, 340, 240))
        val added = HideAreas.added(recipe, source, EditShape.ELLIPSE, 1).hides.single()
        assertEquals(ImageRect(190f, 120f, 250f, 180f), added.frame)
        assertEquals(HideStyle.REDACT to EditShape.ELLIPSE, added.style to added.shape)
        assertEquals(HideColor.BLACK.argb, added.color)
        val warped = HideAreas.added(recipe.copy(warp = EditWarp(150, 0, 0)), source, EditShape.RECTANGLE, 2).hides.single().frame
        assertTrue(warped.left >= 0 && warped.right <= 400 && warped.width == 60f, "$warped")
        val tiny = HideAreas.added(EditRecipe(EditCrop(0, 0, 6, 5)), PixelSize(6, 5), EditShape.RECTANGLE, 1).hides.single().frame
        assertTrue(tiny.left >= 0f && tiny.right <= 6f && tiny.bottom <= 5f, "$tiny")
    }

    @Test fun `edges, nudges and drags stay inside the picture and keep the smallest size, in every orientation`() {
        val bounds = PixelSize(400, 300)
        val rect = EditCrop(50, 40, 150, 120)
        assertEquals(EditCrop(0, 40, 150, 120), HideAreas.edge(rect, CropEdge.LEFT, -30, bounds))
        assertEquals(EditCrop(142, 40, 150, 120), HideAreas.edge(rect, CropEdge.LEFT, 149, bounds))
        assertEquals(EditCrop(50, 40, 150, 300), HideAreas.edge(rect, CropEdge.BOTTOM, 999, bounds))
        assertEquals(EditCrop(300, 220, 400, 300), HideAreas.dragged(rect, CropHandle.MOVE, 500, 500, bounds))
        assertEquals(EditCrop(40, 30, 150, 120), HideAreas.dragged(rect, CropHandle.TOP_LEFT, -10, -10, bounds))
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val recipe = EditRecipe(EditCrop(0, 0, 400, 300), EditOrientation(turns, mirrored))
            val area = HideAreas.added(recipe, source, EditShape.RECTANGLE, 1).hides.single().copy(frame = ImageRect(10f, 20f, 110f, 70f))
            val display = HideAreas.display(area, source, recipe)
            assertEquals(area.frame, HideAreas.fromDisplay(display, source, recipe), "$turns $mirrored")
        }
    }

    @Test fun `order moves an area up or down the drawing order`() {
        var recipe = EditRecipe(EditCrop(0, 0, 400, 300))
        for (id in 1L..3L) recipe = HideAreas.added(recipe, source, EditShape.RECTANGLE, id)
        assertEquals(listOf(2L, 1L, 3L), HideAreas.moved(recipe, 1, 1).hides.map { it.id })
        assertEquals(listOf(1L, 2L, 3L), HideAreas.moved(recipe, 1, -1).hides.map { it.id })
        assertEquals(listOf(3L, 1L, 2L), HideAreas.moved(recipe, 3, -5).hides.map { it.id })
        assertEquals(listOf(1L, 3L), HideAreas.removed(recipe, 2).hides.map { it.id })
        assertEquals(4L, HideAreas.nextId(recipe))
    }

    @Test fun `every action is one undo step and the areas survive process death`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        val actions = HideActions(model)
        val id = checkNotNull(actions.add(EditShape.RECTANGLE))
        actions.style(id, HideStyle.PIXELATE)
        repeat(3) { actions.strength(id, model.recipe.hides.single().strength + 10) }
        actions.done()
        actions.nudge(id, CropEdge.RIGHT, 5)
        actions.done()
        actions.drag(id, CropHandle.MOVE, 3f, 4f)
        actions.drag(id, CropHandle.MOVE, 7f, -2f)
        actions.done()
        val second = checkNotNull(actions.add(EditShape.ELLIPSE))
        actions.color(second, HideColor.WHITE)
        actions.move(second, -1)
        idle()
        val area = model.recipe.hides.last()
        assertEquals(listOf(second, id), model.recipe.hides.map { it.id })
        assertEquals(30, area.strength)
        assertEquals(ImageRect(157f, 98f, 262f, 198f), area.frame)
        val restored = opened(saved.copied())
        assertEquals(model.recipe, restored.recipe)
        val steps = listOf(true, true, true, true, true, true, true, true)
        steps.forEach { _ -> assertTrue(restored.state.value.canUndo); restored.undo() }
        assertTrue(restored.recipe.hides.isEmpty())
        assertFalse(restored.state.value.canUndo)
    }
}
