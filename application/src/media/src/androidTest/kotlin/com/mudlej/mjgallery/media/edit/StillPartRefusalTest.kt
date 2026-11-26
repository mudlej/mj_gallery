package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillPartRefusalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun everyUnbuiltPartIsRefusedWithATypedFailureAndNothingIsStaged() = runBlocking {
        val file = fixtures.write("plain.png", 48, 32, fixtures.noise(48, 32, 3), Bitmap.CompressFormat.PNG)
        val base = EditRecipe(EditCrop(0, 0, 48, 32), tone = ToneColor(contrast = 20))
        val hash = ContentHash("1".repeat(64))
        val frame = ImageRect(1f, 1f, 9f, 9f)
        listOf(
            base.copy(patches = listOf(ErasePatch(1, EditCrop(0, 0, 4, 4), hash))),
        ).forEach { recipe ->
            val result = core.export(fixtures.uri(file), fixtures.uri(file), recipe)
            assertEquals(recipe.parts.toString(), EditFailure.UNSUPPORTED, result.leftOrNull()?.failure)
            assertTrue(fixtures.staging.listFiles().orEmpty().none { it.name.startsWith("edit-") })
        }
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base).isRight())
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base.copy(finish = EditFinish(vignette = 5, grain = 3, grainSeed = 9))).isRight())
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base.copy(crop = EditCrop(2, 2, 46, 30), warp = EditWarp(straighten = 5))).isRight())
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base.copy(detail = EditDetail(5, -7, 9))).isRight())
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base.copy(marks = listOf(ShapeMark(1, EditShape.ELLIPSE, frame, 0.01f, -1)))).isRight())
        val unread = base.copy(marks = listOf(StrokeMark(2, false, hash, frame, 0.01f, -1)))
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(file), fixtures.uri(file), unread).leftOrNull()?.failure)
        assertTrue(core.export(fixtures.uri(file), fixtures.uri(file), base.copy(hides = listOf(HideArea(1, EditShape.RECTANGLE, frame,
            HideStyle.REDACT)))).isRight())
    }
}
