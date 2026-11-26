package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillGoldenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun exportAndPreviewEqualTheGoldenValues() = runBlocking {
        val golden = instrumentation.context.assets.open("still-golden.txt").bufferedReader().readLines().filter { it.isNotBlank() }
        val actual = GoldenCases.all.flatMap { case ->
            val file = fixtures.write("${case.name}.png", case.width, case.height, fixtures.photo(case.width, case.height, case.seed),
                Bitmap.CompressFormat.PNG)
            val uri = fixtures.uri(file)
            val staged = core.export(uri, null, case.recipe, contents = GoldenCases.contents).value()
            val exported = fixtures.read(staged.file)
            core.discard(staged.file)
            val preview = core.open(uri, null, 4096, 4096).value().use {
                it.useContents(GoldenCases.contents)
                fixtures.pixels(it.render(case.recipe))
            }
            listOf("${case.name} export ${hash(exported)}", "${case.name} preview ${hash(preview)}")
        }
        assertEquals(golden.joinToString("\n"), actual.joinToString("\n"))
    }

    private fun hash(pixels: Pixels): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("${pixels.width}x${pixels.height}".toByteArray())
        val bytes = ByteArray(4)
        for (value in pixels.values) {
            bytes[0] = (value ushr 24).toByte()
            bytes[1] = (value ushr 16).toByte()
            bytes[2] = (value ushr 8).toByte()
            bytes[3] = value.toByte()
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

private class GoldenCase(val name: String, val width: Int, val height: Int, val seed: Int, val recipe: EditRecipe)

private object GoldenCases {
    private val tone = ToneColor(exposure = -25, contrast = 60, shadows = 30, highlights = -40, saturation = 35, vibrance = 20,
        warmth = -30, tint = 10)
    private val crop = EditCrop(17, 11, 240, 180)
    private val items = HashMap<ContentHash, ByteArray>()
    val contents = EditContents { items[it] }

    private fun stroke(id: Long, points: List<ImagePoint>, width: Float, color: Int, highlighter: Boolean = false): StrokeMark {
        val bytes = StrokePoints.encode(points)
        val hash = ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        items[hash] = bytes
        return StrokeMark(id, highlighter, hash, StrokePoints.bounds(points), width, color)
    }

    private fun drawn(): List<MarkItem> = listOf(
        stroke(1, (0..30).map { ImagePoint(30f + it * 6f, 60f + (it % 7) * 9f) }, 0.025f, -0x10000),
        stroke(2, listOf(ImagePoint(40f, 150f), ImagePoint(200f, 40f), ImagePoint(210f, 160f), ImagePoint(50f, 50f)), 0.09f, -0x100,
            highlighter = true),
        LineMark(3, true, ImagePoint(230f, 170f), ImagePoint(90f, 100f), 0.018f, -0xffff01),
        ShapeMark(4, EditShape.RECTANGLE, ImageRect(60.5f, 30.25f, 170f, 120f), 0.012f, -0x1000000),
        ShapeMark(5, EditShape.ELLIPSE, ImageRect(120f, 20f, 250f, 150f), 0.008f, -0xff0100),
    )

    val all: List<GoldenCase> = buildList {
        add(GoldenCase("identity", 257, 193, 1, EditRecipe(EditCrop(0, 0, 257, 193))))
        add(GoldenCase("tone", 257, 193, 2, EditRecipe(EditCrop(0, 0, 257, 193), tone = tone)))
        add(GoldenCase("crop", 257, 193, 3, EditRecipe(crop)))
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            add(GoldenCase("turn$turns${if (mirrored) "m" else ""}", 257, 193, 4, EditRecipe(crop, EditOrientation(turns, mirrored), tone)))
        }
        add(GoldenCase("vignette", 257, 193, 5, EditRecipe(crop, EditOrientation(1, true), finish = EditFinish(vignette = 70))))
        add(GoldenCase("vignette-light", 257, 193, 6, EditRecipe(EditCrop(0, 0, 257, 193), finish = EditFinish(vignette = -55))))
        add(GoldenCase("grain", 257, 193, 7, EditRecipe(crop, EditOrientation(2), finish = EditFinish(grain = 80, grainSeed = 0x5eed))))
        add(GoldenCase("finish", 257, 193, 8, EditRecipe(crop, EditOrientation(3, true), tone,
            finish = EditFinish(vignette = 40, grain = 35, grainSeed = -77))))
        add(GoldenCase("straighten", 257, 193, 9, warped(EditRecipe(crop, warp = EditWarp(123, 0, 0)))))
        add(GoldenCase("perspective", 257, 193, 10, warped(EditRecipe(crop, EditOrientation(1, true), tone, warp = EditWarp(0, 60, -40)))))
        add(GoldenCase("warp-finish", 257, 193, 11, warped(EditRecipe(crop, EditOrientation(2), warp = EditWarp(-450, 100, 100),
            finish = EditFinish(vignette = 40, grain = 35, grainSeed = 5)))))
        add(GoldenCase("noise", 257, 193, 12, EditRecipe(crop, EditOrientation(1), detail = EditDetail(noiseReduction = 80))))
        add(GoldenCase("sharpness", 257, 193, 13, EditRecipe(crop, detail = EditDetail(sharpness = 90))))
        add(GoldenCase("clarity", 257, 193, 14, EditRecipe(EditCrop(0, 0, 257, 193), EditOrientation(2, true), tone,
            detail = EditDetail(clarity = 75))))
        add(GoldenCase("clarity-soft", 257, 193, 15, EditRecipe(crop, detail = EditDetail(clarity = -60))))
        add(GoldenCase("detail-all", 257, 193, 16, warped(EditRecipe(crop, EditOrientation(3), tone, warp = EditWarp(-87, 30, 0),
            detail = EditDetail(70, 50, 60), finish = EditFinish(vignette = 30, grain = 20, grainSeed = 9)))))
        add(GoldenCase("marks", 257, 193, 17, EditRecipe(crop, EditOrientation(1, true), tone, marks = drawn())))
        add(GoldenCase("marks-warp", 257, 193, 18, warped(EditRecipe(crop, EditOrientation(2), warp = EditWarp(-87, 30, 0),
            finish = EditFinish(vignette = 30, grain = 20, grainSeed = 9), marks = drawn()))))
        add(GoldenCase("hide-redact", 257, 193, 17, EditRecipe(crop, EditOrientation(1, true), tone,
            finish = EditFinish(vignette = 30, grain = 20, grainSeed = 4), hides = listOf(HideArea(1, EditShape.ELLIPSE,
                ImageRect(30.5f, 20f, 150f, 120f), HideStyle.REDACT, 0, -1), HideArea(2, EditShape.RECTANGLE, ImageRect(120f, 90f, 240f, 180f),
                HideStyle.REDACT)))))
        add(GoldenCase("hide-pixelate", 257, 193, 18, warped(EditRecipe(crop, EditOrientation(2), tone, warp = EditWarp(77, 20, 0),
            detail = EditDetail(sharpness = 40), hides = listOf(HideArea(1, EditShape.RECTANGLE, ImageRect(40f, 30f, 200f, 150f),
                HideStyle.PIXELATE, 35))))))
        add(GoldenCase("hide-blur", 257, 193, 19, EditRecipe(crop, detail = EditDetail(clarity = 40), hides = listOf(
            HideArea(1, EditShape.RECTANGLE, ImageRect(60f, 40f, 140f, 120f), HideStyle.REDACT),
            HideArea(2, EditShape.ELLIPSE, ImageRect(20f, 10f, 230f, 170f), HideStyle.BLUR, 10)))))
    }

    private fun warped(recipe: EditRecipe): EditRecipe = recipe.copy(crop = CropFrame(257, 193, recipe.crop,
        bounds = PictureWarp.of(recipe.warp, 257, 193)?.edges.orEmpty()).fitted().rect)
}
