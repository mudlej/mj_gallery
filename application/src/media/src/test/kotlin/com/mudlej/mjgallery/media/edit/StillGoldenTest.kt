package com.mudlej.mjgallery.media.edit

import java.io.File
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StillGoldenTest {
    private val file = File("src/test/resources/still-golden.txt")

    private fun actual(): List<String> = StillGoldenCases.all.flatMap { case ->
        val source = StillGoldenCases.photo(case.width, case.height, case.seed)
        val export = StillArrays.export(source, case.width, case.height, case.recipe, bandRows = 37, chunkPixels = 3_000)
        val preview = StillArrays.preview(source, case.width, case.height, case.recipe)
        listOf("${case.name} export ${StillArrays.hash(export.width, export.height, export.values)}",
            "${case.name} preview ${StillArrays.hash(preview.width, preview.height, preview.values)}")
    }

    @Test fun `export and preview equal the golden values`() {
        assertEquals(file.readLines().filter { it.isNotBlank() }, actual())
    }

    @Test fun `the device test reads the same golden values`() {
        assertEquals(file.readText(), File("src/androidTest/assets/still-golden.txt").readText())
    }
}

internal class StillGoldenCase(val name: String, val width: Int, val height: Int, val seed: Int, val recipe: EditRecipe)

internal object StillGoldenCases {
    private val tone = ToneColor(exposure = -25, contrast = 60, shadows = 30, highlights = -40, saturation = 35, vibrance = 20,
        warmth = -30, tint = 10)
    private val crop = EditCrop(17, 11, 240, 180)

    val all: List<StillGoldenCase> = buildList {
        add(StillGoldenCase("identity", 257, 193, 1, EditRecipe(EditCrop(0, 0, 257, 193))))
        add(StillGoldenCase("tone", 257, 193, 2, EditRecipe(EditCrop(0, 0, 257, 193), tone = tone)))
        add(StillGoldenCase("crop", 257, 193, 3, EditRecipe(crop)))
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            add(StillGoldenCase("turn$turns${if (mirrored) "m" else ""}", 257, 193, 4, EditRecipe(crop, EditOrientation(turns, mirrored), tone)))
        }
        add(StillGoldenCase("vignette", 257, 193, 5, EditRecipe(crop, EditOrientation(1, true), finish = EditFinish(vignette = 70))))
        add(StillGoldenCase("vignette-light", 257, 193, 6, EditRecipe(EditCrop(0, 0, 257, 193), finish = EditFinish(vignette = -55))))
        add(StillGoldenCase("grain", 257, 193, 7, EditRecipe(crop, EditOrientation(2), finish = EditFinish(grain = 80, grainSeed = 0x5eed))))
        add(StillGoldenCase("finish", 257, 193, 8, EditRecipe(crop, EditOrientation(3, true), tone,
            finish = EditFinish(vignette = 40, grain = 35, grainSeed = -77))))
        add(StillGoldenCase("straighten", 257, 193, 9, warped(EditRecipe(crop, warp = EditWarp(123, 0, 0)))))
        add(StillGoldenCase("perspective", 257, 193, 10, warped(EditRecipe(crop, EditOrientation(1, true), tone, warp = EditWarp(0, 60, -40)))))
        add(StillGoldenCase("warp-finish", 257, 193, 11, warped(EditRecipe(crop, EditOrientation(2), warp = EditWarp(-450, 100, 100),
            finish = EditFinish(vignette = 40, grain = 35, grainSeed = 5)))))
        add(StillGoldenCase("noise", 257, 193, 12, EditRecipe(crop, EditOrientation(1), detail = EditDetail(noiseReduction = 80))))
        add(StillGoldenCase("sharpness", 257, 193, 13, EditRecipe(crop, detail = EditDetail(sharpness = 90))))
        add(StillGoldenCase("clarity", 257, 193, 14, EditRecipe(EditCrop(0, 0, 257, 193), EditOrientation(2, true), tone,
            detail = EditDetail(clarity = 75))))
        add(StillGoldenCase("clarity-soft", 257, 193, 15, EditRecipe(crop, detail = EditDetail(clarity = -60))))
        add(StillGoldenCase("detail-all", 257, 193, 16, warped(EditRecipe(crop, EditOrientation(3), tone, warp = EditWarp(-87, 30, 0),
            detail = EditDetail(70, 50, 60), finish = EditFinish(vignette = 30, grain = 20, grainSeed = 9)))))
    }

    private fun warped(recipe: EditRecipe): EditRecipe = recipe.copy(crop = CropFrame(257, 193, recipe.crop,
        bounds = PictureWarp.of(recipe.warp, 257, 193)?.edges.orEmpty()).fitted().rect)

    fun photo(width: Int, height: Int, seed: Int): IntArray {
        val random = Random(seed)
        return IntArray(width * height) {
            val x = it % width
            val y = it / width
            val r = (x * 255 / width + random.nextInt(-12, 13)).coerceIn(0, 255)
            val g = (y * 255 / height + random.nextInt(-12, 13)).coerceIn(0, 255)
            val b = (((x + y) * 128 / (width + height)) + 64 + random.nextInt(-12, 13)).coerceIn(0, 255)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }
    }
}
