package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize

internal class VideoTool(
    val tool: VideoEditorTool,
    val icon: ImageVector,
    @StringRes val label: Int,
    val controller: @Composable (state: VideoEditorState, model: VideoEditorViewModel) -> VideoToolController,
)

internal interface VideoToolController {
    val wholePicture: Boolean

    @Composable
    fun Panel()

    @Composable
    fun Overlay(display: PixelSize, crop: EditCrop)
}

internal val videoTools: List<VideoTool> = listOf(
    videoTrimTool,
    videoCropTool,
    videoAudioTool,
    videoSpeedTool,
    videoLooksTool,
    videoLightTool,
    videoColourTool,
)
