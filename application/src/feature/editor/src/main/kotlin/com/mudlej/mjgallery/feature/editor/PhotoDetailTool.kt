package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.ChangeHistory
import androidx.compose.material.icons.outlined.Deblur
import androidx.compose.material.icons.outlined.Grain
import androidx.compose.material.icons.outlined.Vignette
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.EditRecipe
import kotlin.random.Random

internal enum class DetailField(@StringRes val label: Int, val range: IntRange, val icon: ImageVector, val detail: Boolean = false) {
    SHARPNESS(R.string.editor_sharpness, 0..100, Icons.Outlined.ChangeHistory, true),
    CLARITY(R.string.editor_clarity, -100..100, Icons.Outlined.Deblur, true),
    NOISE(R.string.editor_noise_reduction, 0..100, Icons.Outlined.BlurOn, true),
    VIGNETTE(R.string.editor_vignette, -100..100, Icons.Outlined.Vignette),
    GRAIN(R.string.editor_grain, 0..100, Icons.Outlined.Grain);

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

@Composable
internal fun DetailAdjustPanel(recipe: EditRecipe, field: DetailField, onSelect: (DetailField) -> Unit, model: EditorViewModel) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val fields = DetailField.entries
        CellRow(fields.map {
            val value = it.of(recipe)
            iconCell(stringResource(it.label), "editor-detail-${it.name}", it.icon,
                if (value == 0) null else adjustValue(value, it.range.first < 0))
        }, fields.indexOf(field), { onSelect(fields[it]) }, Modifier.testTag("editor-detail-fields"))
        val change = { value: Int ->
            val transform = { recipe: EditRecipe -> field.set(recipe, value.coerceIn(field.range), ::newGrainSeed) }
            if (field.detail) model.draftChange(transform) else model.change(transform)
        }
        val label = stringResource(field.label)
        AdjustSlider(label, field.of(recipe), field.range, "editor-detail", "editor-detail-${field.name}-slider",
            change, model::finishChange, signs = field.range.first < 0)
    }
}
