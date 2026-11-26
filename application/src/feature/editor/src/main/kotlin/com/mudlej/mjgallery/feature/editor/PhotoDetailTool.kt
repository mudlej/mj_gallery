package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlin.random.Random

internal enum class DetailField(@StringRes val label: Int, val range: IntRange, val detail: Boolean = false) {
    SHARPNESS(R.string.editor_sharpness, 0..100, true),
    CLARITY(R.string.editor_clarity, -100..100, true),
    NOISE(R.string.editor_noise_reduction, 0..100, true),
    VIGNETTE(R.string.editor_vignette, -100..100),
    GRAIN(R.string.editor_grain, 0..100);

    fun of(recipe: EditRecipe): Int = when (this) {
        SHARPNESS -> recipe.detail.sharpness
        CLARITY -> recipe.detail.clarity
        NOISE -> recipe.detail.noiseReduction
        VIGNETTE -> recipe.finish.vignette
        GRAIN -> recipe.finish.grain
    }

    fun set(recipe: EditRecipe, value: Int, seed: () -> Long): EditRecipe = when (this) {
        SHARPNESS -> recipe.copy(detail = recipe.detail.copy(sharpness = value))
        CLARITY -> recipe.copy(detail = recipe.detail.copy(clarity = value))
        NOISE -> recipe.copy(detail = recipe.detail.copy(noiseReduction = value))
        VIGNETTE -> recipe.copy(finish = recipe.finish.copy(vignette = value))
        GRAIN -> recipe.copy(finish = recipe.finish.copy(grain = value,
            grainSeed = if (value > 0 && recipe.finish.grainSeed == 0L) seed() else recipe.finish.grainSeed))
    }
}

internal fun newGrainSeed(): Long {
    while (true) {
        val seed = Random.nextLong()
        if (seed != 0L) return seed
    }
}

internal val detailTool = PhotoTool(EditorTool("detail"), Icons.Outlined.Grain, R.string.editor_tool_detail) { state, model ->
    var field by rememberSaveable { mutableStateOf(DetailField.SHARPNESS) }
    object : PhotoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val recipe = state.recipe ?: return
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()
                    .testTag("editor-detail-fields"), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DetailField.entries.forEach {
                        AdjustChip(stringResource(it.label), it.of(recipe), it == field, "editor-detail-${it.name}", { field = it },
                            signed = it.range.first < 0)
                    }
                }
                val change = { value: Int ->
                    val transform = { recipe: EditRecipe -> field.set(recipe, value.coerceIn(field.range), ::newGrainSeed) }
                    if (field.detail) model.draftChange(transform) else model.change(transform)
                }
                val label = stringResource(field.label)
                AdjustSlider(label, field.of(recipe), field.range, "editor-detail", "editor-detail-${field.name}-slider",
                    change, model::finishChange, signs = field.range.first < 0,
                    steps = stringResource(R.string.editor_detail_decrease, label) to stringResource(R.string.editor_detail_increase, label))
            }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}
