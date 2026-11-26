package com.mudlej.mjgallery.feature.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VideoSpeed

internal val videoTrimTool = VideoTool(VideoEditorTool.TRIM, Icons.Outlined.ContentCut, R.string.editor_tool_trim) { state, model ->
    var trimEnd by rememberSaveable { mutableStateOf(false) }
    object : VideoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val source = state.source ?: return
            val parts = state.parts ?: return
            val chosen = state.chosen ?: return
            val playback by model.playback.collectAsStateWithLifecycle()
            val thumbnails by model.thumbnails.collectAsStateWithLifecycle()
            val direction = LocalLayoutDirection.current
            TrimPanel(source.durationMs, PixelSize(source.width, source.height), chosen, playback, thumbnails, trimEnd, { trimEnd = it },
                model, TrimPartsUi(parts, state.part.coerceIn(0, parts.lastIndex), state.parted, model),
                state.trim?.speed ?: VideoSpeed.NORMAL) {
                SaveFrameRow(direction, state.frameSaving, state.canSaveFrame && playback.ready, model::saveFrame)
            }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}
