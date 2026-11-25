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
import com.mudlej.mjgallery.media.edit.EditFinish
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlin.random.Random

internal enum class DetailField(@StringRes val label: Int, val range: IntRange) {
    VIGNETTE(R.string.editor_vignette, -100..100),
    GRAIN(R.string.editor_grain, 0..100);

    fun of(finish: EditFinish): Int = when (this) {
        VIGNETTE -> finish.vignette
        GRAIN -> finish.grain
    }

    fun set(finish: EditFinish, value: Int, seed: () -> Long): EditFinish = when (this) {
        VIGNETTE -> finish.copy(vignette = value)
        GRAIN -> finish.copy(grain = value, grainSeed = if (value > 0 && finish.grainSeed == 0L) seed() else finish.grainSeed)
    }
}

internal fun newGrainSeed(): Long {
    while (true) {
        val seed = Random.nextLong()
        if (seed != 0L) return seed
    }
}

internal val detailTool = PhotoTool(EditorTool("detail"), Icons.Outlined.Grain, R.string.editor_tool_detail) { state, model ->
    var field by rememberSaveable { mutableStateOf(DetailField.VIGNETTE) }
    object : PhotoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val finish = state.recipe?.finish ?: return
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()
                    .testTag("editor-detail-fields"), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    DetailField.entries.forEach {
                        AdjustChip(stringResource(it.label), it.of(finish), it == field, "editor-detail-${it.name}", { field = it },
                            signed = it.range.first < 0)
                    }
                }
                val change = { value: Int ->
                    model.change { recipe ->
                        recipe.copy(finish = field.set(recipe.finish, value.coerceIn(field.range), ::newGrainSeed))
                    }
                }
                AdjustSlider(stringResource(field.label), field.of(finish), field.range, "editor-detail", "editor-detail-${field.name}-slider",
                    change, model::finishChange, signs = field.range.first < 0)
            }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}
