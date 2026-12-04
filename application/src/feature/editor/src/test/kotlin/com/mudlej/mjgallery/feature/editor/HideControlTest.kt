package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.StrokePoints
import com.mudlej.mjgallery.media.edit.contentReferences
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

    @Test fun `a new area sits in the middle of the frame, follows a straightened picture and is blurred`() {
        val recipe = EditRecipe(EditCrop(100, 60, 340, 240))
        val added = HideAreas.added(recipe, source, EditShape.ELLIPSE, 1).hides.single()
        assertEquals(ImageRect(190f, 120f, 250f, 180f), added.frame)
        assertEquals(HideStyle.BLUR to EditShape.ELLIPSE, added.style to added.shape)
        assertEquals(EditShape.RECTANGLE, HideAreas.added(recipe, source, EditShape.STROKE, 1).hides.single().shape)
        assertEquals(listOf(HideStyle.BLUR, HideStyle.PIXELATE, HideStyle.REDACT), HIDE_STYLES)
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

    @Test fun `a drawn area spans its two corners in any direction, stays inside and keeps a least size`() {
        val bounds = PixelSize(400, 300)
        assertEquals(EditCrop(40, 30, 120, 90), HideAreas.spanned(120.2, 90.0, 40.0, 29.6, bounds))
        assertEquals(EditCrop(350, 250, 400, 300), HideAreas.spanned(350.0, 250.0, 900.0, 700.0, bounds))
        val dot = HideAreas.spanned(399.0, 299.0, 399.0, 299.0, bounds)
        assertEquals(HideAreas.MIN_SIZE to HideAreas.MIN_SIZE, dot.width to dot.height)
        assertEquals(400 to 300, dot.right to dot.bottom)
        val first = HideArea(1, EditShape.RECTANGLE, ImageRect(0f, 0f, 10f, 10f), HideStyle.BLUR, 20)
        val once = HideAreas.drawn(EditRecipe(EditCrop(0, 0, 400, 300)), first)
        val again = HideAreas.drawn(once, first.copy(frame = ImageRect(0f, 0f, 50f, 40f)))
        assertEquals(listOf(ImageRect(0f, 0f, 50f, 40f)), again.hides.map { it.frame })
    }

    private val path = listOf(ImagePoint(100.4f, 80f), ImagePoint(160f, 80f), ImagePoint(160f, 139.2f))
    private val radius = HideAreas.BRUSH * 300 / 2

    @Test fun `a brushed area is its path, half a brush wide, and its box holds all of it`() {
        val (area, bytes) = checkNotNull(HideAreas.brushed(3, path, HideStyle.BLUR, 20, HideColor.BLACK.argb))
        assertEquals(listOf(EditShape.STROKE, HideStyle.BLUR, 20, HideAreas.BRUSH), listOf(area.shape, area.style, area.strength, area.width))
        assertEquals(ImageRect(100f, 80f, 160f, 140f), area.frame)
        assertEquals(ImageRect(100f - radius, 80f - radius, 160f + radius, 140f + radius), HideAreas.box(area, source))
        val fractions = checkNotNull(StrokePoints.decode(bytes))
        assertEquals(160.0, 100 + fractions[2] * 60.0, 0.01)
        assertTrue(HideAreas.hit(area, 130.0, 80.0 + radius - 0.5, source, fractions))
        assertFalse(HideAreas.hit(area, 130.0, 80.0 + radius + 0.5, source, fractions))
        assertTrue(HideAreas.hit(area, 160.0 + radius * 0.7 - 0.5, 80.0 - radius * 0.7 + 0.5, source, fractions), "a round corner")
        assertFalse(HideAreas.hit(area, 160.0 + radius - 0.5, 80.0 - radius + 0.5, source, fractions))
        assertFalse(HideAreas.hit(area, 110.0, 130.0, source, fractions), "inside the box, off the path")
        assertTrue(HideAreas.hit(area, 110.0, 130.0, source, null), "an unread path answers for its box")
        assertFalse(HideAreas.hit(area, 100.0 - radius - 1, 80.0, source, null))
        val (dot, one) = checkNotNull(HideAreas.brushed(4, listOf(ImagePoint(50f, 60f)), HideStyle.REDACT, 0, -1))
        assertEquals(ImageRect(49.5f, 59.5f, 50.5f, 60.5f), dot.frame)
        assertTrue(HideAreas.hit(dot, 50.0 + radius - 0.5, 60.0, source, StrokePoints.decode(one)))
        assertEquals(null, HideAreas.brushed(5, emptyList(), HideStyle.BLUR, 0, 0))
        val many = List(200) { ImagePoint(it * 0.1f, 0f) }
        val thinned = HideAreas.thinned(many, 1f)
        assertEquals(many.first() to many.last(), thinned.first() to thinned.last())
        assertTrue(thinned.size in 20..22, "${thinned.size}")
    }

    @Test fun `a brushed area moves and resizes by its box, which may reach half a brush outside the picture`() {
        val (area, _) = checkNotNull(HideAreas.brushed(3, path, HideStyle.BLUR, 20, HideColor.BLACK.argb))
        val recipe = EditRecipe(EditCrop(0, 0, 400, 300))
        val bounds = PixelSize(400, 300)
        val limits = HideAreas.Limits.of(area, source, bounds)
        val box = HideAreas.display(area, source, recipe)
        assertEquals(EditCrop(91, 71, 169, 149), box)
        assertEquals(area.frame, HideAreas.placed(area, box, source, recipe).frame)
        val moved = HideAreas.placed(area, HideAreas.dragged(box, CropHandle.MOVE, 30, -20, limits), source, recipe)
        assertEquals(ImageRect(130f, 60f, 190f, 120f), moved.frame)
        val edge = HideAreas.placed(area, HideAreas.dragged(box, CropHandle.MOVE, -500, -500, limits), source, recipe)
        assertEquals(ImageRect(0f, 0f, 60f, 60f), edge.frame)
        val grown = HideAreas.placed(area, HideAreas.dragged(box, CropHandle.BOTTOM_RIGHT, 40, 20, limits), source, recipe)
        assertEquals(ImageRect(100f, 80f, 200f, 160f), grown.frame)
        val least = HideAreas.placed(area, HideAreas.dragged(box, CropHandle.LEFT, 500, 0, limits), source, recipe)
        assertEquals(1f, least.frame.width)
        assertEquals(160f, least.frame.right)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val turned = EditRecipe(EditCrop(0, 0, 400, 300), EditOrientation(turns, mirrored))
            assertEquals(area.frame, HideAreas.placed(area, HideAreas.display(area, source, turned), source, turned).frame, "$turns $mirrored")
        }
    }

    @Test fun `a brushed stroke is one undo step, keeps its points and never becomes a rectangle`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        val actions = HideActions(model)
        var done = 0
        actions.brush(checkNotNull(actions.nextId()), path, 0.5f, HideChoice(HideStyle.BLUR, EditShape.STROKE, HideColor.BLACK, 35)) { done++ }
        idle()
        val area = model.recipe.hides.single()
        assertEquals(1, done)
        assertEquals(listOf(EditShape.STROKE, HideStyle.BLUR, 35, HideAreas.BRUSH), listOf(area.shape, area.style, area.strength, area.width))
        assertEquals(setOf(checkNotNull(area.points)), model.recipe.contentReferences)
        assertTrue(actions.paths.containsKey(area.points))
        actions.shape(area.id, EditShape.RECTANGLE)
        actions.style(area.id, HideStyle.REDACT)
        actions.drag(area.id, CropHandle.MOVE, 10f, 5f)
        actions.done()
        idle()
        val moved = model.recipe.hides.single()
        assertEquals(listOf(EditShape.STROKE, HideStyle.REDACT, area.points), listOf(moved.shape, moved.style, moved.points))
        assertEquals(ImageRect(110f, 85f, 170f, 145f), moved.frame)
        assertEquals(model.recipe, opened(saved.copied()).recipe)
    }

    @Test fun `a brushed stroke lands once, as one undo step`() {
        val model = opened(SavedStateHandle())
        val actions = HideActions(model)
        val choice = HideChoice(HideStyle.BLUR, EditShape.STROKE, HideColor.BLACK, 0)
        val id = checkNotNull(actions.nextId())
        actions.brush(id, path, 0.5f, choice)
        idle()
        val area = model.recipe.hides.single()
        assertEquals(id, area.id)
        assertEquals(setOf(checkNotNull(area.points)), model.recipe.contentReferences)
        assertEquals(HideAreas.thinned(path, 0.5f).size * 2, checkNotNull(actions.paths[area.points]).size)
        model.undo()
        idle()
        assertTrue(model.recipe.hides.isEmpty())
    }

    @Test fun `strokes and areas started while an earlier stroke is still being saved all stay`() {
        val model = opened(SavedStateHandle())
        val actions = HideActions(model)
        val choice = HideChoice(HideStyle.BLUR, EditShape.STROKE, HideColor.BLACK, 25)
        val first = checkNotNull(actions.reserveId())
        val during = checkNotNull(actions.add(choice.copy(shape = EditShape.ELLIPSE)))
        actions.brush(first, path, 0.5f, choice)
        val second = checkNotNull(actions.reserveId())
        actions.brush(second, listOf(ImagePoint(50f, 50f), ImagePoint(90f, 200f), ImagePoint(300f, 210f)), 0.5f, choice)
        val box = checkNotNull(actions.add(choice.copy(shape = EditShape.RECTANGLE)))
        idle()
        assertEquals(4, setOf(first, during, second, box).size)
        assertEquals(setOf(first, during, second, box), model.recipe.hides.map { it.id }.toSet())
        val dropped = checkNotNull(actions.reserveId())
        actions.release(dropped)
        assertEquals(dropped, actions.nextId())
        assertEquals(2, model.recipe.hides.mapNotNull { it.points }.toSet().size)
    }

    @Test fun `a stroke is brushed at the chosen size and its size can be changed after`() {
        val model = opened(SavedStateHandle())
        val actions = HideActions(model)
        val id = checkNotNull(actions.nextId())
        actions.brush(id, path, 0.5f, HideChoice(HideStyle.BLUR, EditShape.STROKE, HideColor.BLACK, 25, BrushSize.THICKEST))
        idle()
        assertEquals(BrushSize.THICKEST.width, model.recipe.hides.single().width)
        actions.brush(id, BrushSize.THIN)
        idle()
        assertEquals(BrushSize.THIN.width, model.recipe.hides.single().width)
        model.undo()
        idle()
        assertEquals(BrushSize.THICKEST.width, model.recipe.hides.single().width)
    }

    @Test fun `a drag that draws an area is one undo step in the chosen style`() {
        val model = opened(SavedStateHandle())
        val actions = HideActions(model)
        val id = checkNotNull(actions.nextId())
        val choice = HideChoice(HideStyle.BLUR, EditShape.ELLIPSE, HideColor.BLACK, 35)
        actions.draw(id, choice, 20.0, 20.0, 30.0, 30.0)
        actions.draw(id, choice, 20.0, 20.0, 90.0, 70.0)
        actions.done()
        idle()
        val area = model.recipe.hides.single()
        assertEquals(listOf(HideStyle.BLUR, EditShape.ELLIPSE, 35), listOf(area.style, area.shape, area.strength))
        model.undo()
        idle()
        assertTrue(model.recipe.hides.isEmpty())
    }

    @Test fun `every action is one undo step and the areas survive process death`() {
        val saved = SavedStateHandle()
        val model = opened(saved)
        val actions = HideActions(model)
        val id = checkNotNull(actions.add(HideChoice(HideStyle.REDACT, EditShape.RECTANGLE, HideColor.BLACK, 0)))
        actions.style(id, HideStyle.PIXELATE)
        repeat(3) { actions.strength(id, model.recipe.hides.single().strength + 10) }
        actions.done()
        actions.nudge(id, CropEdge.RIGHT, 5)
        actions.done()
        actions.drag(id, CropHandle.MOVE, 3f, 4f)
        actions.drag(id, CropHandle.MOVE, 7f, -2f)
        actions.done()
        val second = checkNotNull(actions.add(HideChoice(HideStyle.REDACT, EditShape.ELLIPSE, HideColor.BLACK, 0)))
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
