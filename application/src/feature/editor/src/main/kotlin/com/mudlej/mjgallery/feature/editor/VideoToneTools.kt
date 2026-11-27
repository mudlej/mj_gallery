package com.mudlej.mjgallery.feature.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize

internal val videoAdjustTool = VideoTool(VideoEditorTool.ADJUST, Icons.Outlined.Tune, R.string.editor_tool_adjust) { state, model ->
    var part by rememberSaveable { mutableStateOf(AdjustPart.LIGHT) }
    var light by rememberSaveable { mutableStateOf(ToneField.EXPOSURE) }
    var color by rememberSaveable { mutableStateOf(ToneField.SATURATION) }
    object : VideoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val recipe = state.recipe ?: return
            AdjustPanel(VIDEO_ADJUST_PARTS, part, recipe, { part = it }) { shown ->
                if (shown == AdjustPart.LIGHT) ToneAdjustPanel(recipe.tone, true, light, { light = it }, model::setTone, model::commitTone)
                else ToneAdjustPanel(recipe.tone, false, color, { color = it }, model::setTone, model::commitTone)
            }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

internal val VIDEO_ADJUST_PARTS = listOf(AdjustPart.LIGHT, AdjustPart.COLOR)

internal fun toned(recipe: EditRecipe, field: ToneField, value: Int): EditRecipe? {
    val tone = field.set(recipe.tone, value.coerceIn(-EDIT_ADJUSTMENT_LIMIT, EDIT_ADJUSTMENT_LIMIT))
    return if (tone == recipe.tone) null else recipe.copy(tone = tone)
}
