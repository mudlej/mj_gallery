package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PixelSize

internal val cropTool = PhotoTool(EditorTool.CROP, Icons.Outlined.Crop, R.string.editor_tool_crop) { state, model ->
    var active by rememberSaveable { mutableStateOf(CropEdge.LEFT) }
    var mode by rememberSaveable { mutableStateOf(CropMode.STRAIGHTEN) }
    var more by rememberSaveable { mutableStateOf(false) }
    val stage = CropStage(active, { active = it }, model)
    object : PhotoToolController {
        override val wholePicture = true

        @Composable
        override fun Panel() {
            val recipe = state.recipe ?: return
            val warp = WarpControl(mode, { mode = it }, PictureWarp.shown(recipe.warp, recipe.orientation), model::setWarp, model::commitWarp)
            state.displayCrop?.let { EditorCropPanel(state.aspect, it, stage, more, { more = it }, warp = warp) }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) {
            CropOverlay(display, crop, stage)
            CropRulers(display, crop, stage)
        }
    }
}

internal val lightTool = adjustTool(EditorTool.LIGHT, Icons.Outlined.LightMode, R.string.editor_tool_light, light = true, ToneField.EXPOSURE)

internal val colourTool =
    adjustTool(EditorTool.COLOUR, Icons.Outlined.Palette, R.string.editor_tool_colour, light = false, ToneField.SATURATION)

private fun adjustTool(tool: EditorTool, icon: ImageVector, @StringRes label: Int, light: Boolean, initial: ToneField) =
    PhotoTool(tool, icon, label) { state, model ->
        var field by rememberSaveable { mutableStateOf(initial) }
        object : PhotoToolController {
            override val wholePicture = false

            @Composable
            override fun Panel() = EditorAdjustPanel(state, light, field, { field = it }, model)

            @Composable
            override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
        }
    }
