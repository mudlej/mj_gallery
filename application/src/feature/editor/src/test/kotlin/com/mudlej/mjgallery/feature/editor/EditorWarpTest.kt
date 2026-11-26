package com.mudlej.mjgallery.feature.editor

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.PictureWarp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorWarpTest {
    private val dispatcher = StandardTestDispatcher()
    private val engine = FakeEngine()
    private val models = Models()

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

    private fun EditorViewModel.inside(): Boolean = PictureWarp.of(recipe.warp, 400, 300)?.contains(recipe.crop) ?: true

    @Test fun `straightening shrinks the frame about its centre and turning back restores it`() {
        val model = opened()
        for (tenths in listOf(10, 123, 300, 450, -450, -77)) {
            model.setWarp(EditWarp(tenths, 0, 0))
            assertEquals(EditWarp(tenths, 0, 0), model.recipe.warp)
            assertTrue(model.inside(), "$tenths ${model.recipe.crop}")
            val crop = model.recipe.crop
            assertTrue(kotlin.math.abs(crop.left + crop.right - 400) <= 1 && kotlin.math.abs(crop.top + crop.bottom - 300) <= 1, "$crop")
        }
        model.setWarp(EditWarp.NONE)
        model.commitWarp()
        assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), model.recipe)
    }

    @Test fun `perspective keeps the frame inside and a frame edit starts a new anchor`() {
        val model = opened()
        model.setWarp(EditWarp(0, 100, 0))
        model.commitWarp()
        assertTrue(model.inside())
        model.cropEdge(CropEdge.LEFT, 0)
        model.commitCrop()
        assertTrue(model.inside(), "edge ${model.recipe.crop}")
        val framed = model.recipe.crop
        model.setWarp(EditWarp(0, 100, -100))
        assertTrue(model.inside())
        model.setWarp(EditWarp(0, 100, 0))
        model.commitWarp()
        assertEquals(framed, model.recipe.crop)
    }

    @Test fun `the sliders show the warp as the turned picture shows it`() {
        val model = opened()
        model.flipHorizontal()
        model.setWarp(EditWarp(50, 0, 0))
        assertEquals(EditWarp(-50, 0, 0), model.recipe.warp)
        assertEquals(EditWarp(50, 0, 0), PictureWarp.shown(model.recipe.warp, model.recipe.orientation))
        model.commitWarp()
        model.rotateRight()
        model.setWarp(PictureWarp.shown(model.recipe.warp, model.recipe.orientation).copy(vertical = 40))
        assertEquals(EditOrientation(1, true), model.recipe.orientation)
        assertEquals(40, PictureWarp.shown(model.recipe.warp, model.recipe.orientation).vertical)
        assertEquals(0, model.recipe.warp.vertical)
        assertTrue(model.inside())
    }

    @Test fun `a warped edit survives the session store and is not shown as restored wrongly`() {
        val saved = SavedStateHandle()
        val first = opened(saved)
        first.setWarp(EditWarp(123, 20, 0))
        first.commitWarp()
        idle()
        val kept = first.recipe
        val second = opened(saved)
        assertEquals(kept, second.recipe)
        assertEquals(null, second.state.value.message)
    }
}
