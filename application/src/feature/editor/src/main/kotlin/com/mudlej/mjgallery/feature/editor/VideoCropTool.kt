package com.mudlej.mjgallery.feature.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize

internal val videoCropTool = VideoTool(VideoEditorTool.CROP, Icons.Outlined.Crop, R.string.editor_tool_crop) { state, model ->
    var active by rememberSaveable { mutableStateOf(CropEdge.LEFT) }
    var more by rememberSaveable { mutableStateOf(false) }
    val stage = CropStage(active, { active = it }, model, step = 2)
    object : VideoToolController {
        override val wholePicture = true

        @Composable
        override fun Panel() {
            state.displayCrop?.let { EditorCropPanel(state.aspect, it, stage, more, { more = it }) }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) {
            CropOverlay(display, crop, stage)
            CropRulers(display, crop, stage)
        }
    }
}
