package com.mudlej.mjgallery.media.edit

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPartRefusalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun everyUnbuiltFieldIsRefusedWithATypedFailureAndNothingIsStaged() = runBlocking {
        val file = fixtures.clip("refused.mp4")
        val uri = fixtures.uri(file)
        val base = EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(listOf(VideoRange(0, 1_000), VideoRange(2_000, 3_000))))
        val frame = ImageRect(1f, 1f, 9f, 9f)
        listOf(
            base.copy(tone = ToneColor(exposure = 10)),
            base.copy(warp = EditWarp(straighten = 5)),
            base.copy(detail = EditDetail(sharpness = 5)),
            base.copy(finish = EditFinish(vignette = 5)),
            base.copy(hides = listOf(HideArea(1, EditShape.RECTANGLE, frame, HideStyle.REDACT))),
            base.copy(marks = listOf(ShapeMark(1, EditShape.ELLIPSE, frame, 0.01f, -1))),
            base.copy(patches = listOf(ErasePatch(1, EditCrop(0, 0, 4, 4), ContentHash("1".repeat(64))))),
        ).forEach { recipe ->
            assertEquals(recipe.toString(), EditFailure.UNSUPPORTED, core.planSave(uri, uri, recipe).leftOrNull()?.failure)
            assertEquals(recipe.toString(), EditFailure.UNSUPPORTED, core.export(uri, uri, recipe).leftOrNull()?.failure)
            assertEquals(emptyList<java.io.File>(), fixtures.stagedFiles())
        }
        assertTrue(core.planSave(uri, uri, base).isRight())
        assertTrue(core.planSave(uri, uri, base.copy(video = checkNotNull(base.video).copy(speed = VideoSpeed(200)))).isRight())
        assertTrue(core.planSave(uri, uri, base.copy(video = VideoEdit(listOf(VideoRange(500, 3_000)), speed = VideoSpeed(50)))).isRight())
    }
}
