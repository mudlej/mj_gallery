package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VIDEO_FULL_VOLUME
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import kotlin.math.roundToInt

internal val videoAudioTool = VideoTool(VideoEditorTool.AUDIO, Icons.AutoMirrored.Outlined.VolumeUp, R.string.editor_tool_audio) { state, model ->
    object : VideoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val source = state.source ?: return
            val trim = state.trim ?: return
            VideoAudioPanel(source.hasAudio, trim.muted, trim.volume, model)
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

@Composable
private fun VideoAudioPanel(hasAudio: Boolean, muted: Boolean, volume: Int, model: VideoEditorViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!hasAudio) {
            Text(stringResource(R.string.editor_no_audio), Modifier.padding(vertical = 12.dp).testTag("editor-no-audio"),
                style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = muted, role = Role.Switch, onValueChange = model::setMuted)
            .testTag("editor-mute"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(stringResource(R.string.editor_mute), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.editor_mute_detail), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = muted, onCheckedChange = null)
        }
        val label = stringResource(R.string.editor_volume)
        val readout = percentText(volume)
        val limited = volume > VIDEO_FULL_VOLUME && !muted
        val hint = stringResource(R.string.editor_volume_limited)
        val spoken = if (limited) "$readout. ${stringResource(R.string.editor_volume_limited_spoken)}" else readout
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            EditorSlider(value = volume.toFloat(), range = 0f..VIDEO_MAX_VOLUME.toFloat(), origin = VIDEO_FULL_VOLUME.toFloat(),
                onChange = { model.setVolume(it.roundToInt()) }, onDone = model::commitVolume, enabled = !muted,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("editor-volume-slider")
                    .semantics { contentDescription = label; stateDescription = spoken })
            Column(Modifier.width(IntrinsicSize.Max), horizontalAlignment = Alignment.End) {
                Text(readout, Modifier.widthIn(min = 44.dp).testTag("editor-volume-value"), style = numberStyle(), textAlign = TextAlign.End)
                val small = MaterialTheme.typography.labelSmall
                Box(contentAlignment = Alignment.CenterEnd) {
                    Text(hint, Modifier.alpha(0f).clearAndSetSemantics {}, style = small, maxLines = 1)
                    if (limited) Text(hint, Modifier.testTag("editor-volume-hint"), style = small, maxLines = 1,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
