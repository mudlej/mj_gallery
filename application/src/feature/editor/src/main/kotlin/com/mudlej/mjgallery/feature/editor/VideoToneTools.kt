package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize

internal val VideoEditorTool.Companion.LIGHT get() = VideoEditorTool("light")

internal val VideoEditorTool.Companion.COLOUR get() = VideoEditorTool("colour")

internal val videoLightTool =
    videoToneTool(VideoEditorTool.LIGHT, Icons.Outlined.LightMode, R.string.editor_tool_light, light = true, ToneField.EXPOSURE)

internal val videoColourTool =
    videoToneTool(VideoEditorTool.COLOUR, Icons.Outlined.Palette, R.string.editor_tool_colour, light = false, ToneField.SATURATION)

private fun videoToneTool(tool: VideoEditorTool, icon: ImageVector, @StringRes label: Int, light: Boolean, initial: ToneField) =
    VideoTool(tool, icon, label) { state, model ->
        var field by rememberSaveable { mutableStateOf(initial) }
        object : VideoToolController {
            override val wholePicture = false

            @Composable
            override fun Panel() {
                val tone = state.recipe?.tone ?: return
                ToneAdjustPanel(tone, light, field, { field = it }, model::setTone, model::commitTone)
            }

            @Composable
            override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
        }
    }

internal fun toned(recipe: EditRecipe, field: ToneField, value: Int): EditRecipe? {
    val tone = field.set(recipe.tone, value.coerceIn(-EDIT_ADJUSTMENT_LIMIT, EDIT_ADJUSTMENT_LIMIT))
    return if (tone == recipe.tone) null else recipe.copy(tone = tone)
}
