package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.VIDEO_FULL_VOLUME
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_VOLUME
import com.mudlej.mjgallery.media.edit.VideoEditSession
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun VideoEditorRoute(model: VideoEditorViewModel, onClose: (EditorResult?) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.hostStopped() }
    val history = HistoryControls(state.canUndo, state.canRedo, state.changed, model::undo, model::redo, model::reset)
    EditorShell(state.exit, state.message, history, model::messageShown, model::back, onClose) { controls ->
        when (val load = state.load) {
            EditorLoad.Loading -> EditorMessageScreen(model::requestClose) {
                CircularProgressIndicator()
                Text(stringResource(R.string.editor_video_loading), textAlign = TextAlign.Center)
            }
            is EditorLoad.Failed -> EditorMessageScreen(model::requestClose) {
                Text(stringResource(when (load.failure) {
                    EditorLoadFailure.UNSUPPORTED -> R.string.editor_video_failed_unsupported
                    EditorLoadFailure.UNREADABLE -> R.string.editor_video_failed_unreadable
                    EditorLoadFailure.NO_MEMORY -> R.string.editor_video_failed_memory
                    EditorLoadFailure.UNDECODABLE -> R.string.editor_video_failed_undecodable
                }), textAlign = TextAlign.Center, modifier = Modifier.testTag("editor-load-failure"))
            }
            EditorLoad.Ready -> VideoWorkspace(state, model, controls)
        }
    }
    EditorCommitUi(state.commit, state.source?.let { SaveFacts(state.warnings, state.replace, video = true, state.replaceLocation, state.metadata,
        state.output) },
        state.confirmingDiscard, model)
}

@Composable
private fun VideoWorkspace(state: VideoEditorState, model: VideoEditorViewModel, controls: HistoryControls) {
    val playback by model.playback.collectAsStateWithLifecycle()
    val session by model.frameSession.collectAsStateWithLifecycle()
    var activeEdge by rememberSaveable { mutableStateOf(CropEdge.LEFT) }
    var trimEnd by rememberSaveable { mutableStateOf(false) }
    val stage = CropStage(activeEdge, { activeEdge = it }, model, step = 2)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val panelHeight = maxHeight * VIDEO_PANEL_SHARE
        val sideWidth = minOf(maxWidth * 0.42f, 420.dp)
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(controls, state.canSave, model::requestClose, model::requestSave)
            val preview: @Composable (Modifier) -> Unit = { modifier ->
                VideoPreviewPane(state, session, playback, model::togglePlay, stage, modifier)
            }
            val panel: @Composable (Modifier) -> Unit = { modifier ->
                VideoPanel(state, playback, model, stage, trimEnd, { trimEnd = it }, modifier)
            }
            if (wide) Row(Modifier.weight(1f)) {
                preview(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(sideWidth).fillMaxHeight()) {
                    panel(Modifier.weight(1f))
                    VideoTabs(state.tool, model::selectTool)
                }
            } else {
                preview(Modifier.weight(1f).fillMaxWidth())
                panel(Modifier.heightIn(max = panelHeight))
                VideoTabs(state.tool, model::selectTool)
            }
        }
    }
}

@Composable
private fun VideoPanel(state: VideoEditorState, playback: PreviewPlayback, model: VideoEditorViewModel, stage: CropStage,
    trimEnd: Boolean, onTrimEnd: (Boolean) -> Unit, modifier: Modifier) {
    val source = state.source ?: return
    val trim = state.trim ?: return
    val parts = state.parts ?: return
    val chosen = state.chosen ?: return
    EditorPanel(state.tool, modifier) {
        when (state.tool) {
            VideoEditorTool.TRIM -> {
                val thumbnails by model.thumbnails.collectAsStateWithLifecycle()
                TrimPanel(source.durationMs, PixelSize(source.width, source.height), chosen, playback, thumbnails, trimEnd, onTrimEnd, model,
                    TrimPartsUi(parts, state.part.coerceIn(0, parts.lastIndex), state.parted, model))
            }
            VideoEditorTool.CROP -> state.displayCrop?.let { EditorCropPanel(state.aspect, it, stage) }
            VideoEditorTool.AUDIO -> VideoAudioPanel(source.hasAudio, trim.muted, trim.volume, model)
        }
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

@Composable
private fun VideoTabs(tool: VideoEditorTool, onSelect: (VideoEditorTool) -> Unit) {
    EditorToolTabs(VideoEditorTool.entries.map { entry ->
        ToolTab(stringResource(when (entry) {
            VideoEditorTool.TRIM -> R.string.editor_tool_trim
            VideoEditorTool.CROP -> R.string.editor_tool_crop
            VideoEditorTool.AUDIO -> R.string.editor_tool_audio
        }), when (entry) {
            VideoEditorTool.TRIM -> Icons.Outlined.ContentCut
            VideoEditorTool.CROP -> Icons.Outlined.Crop
            VideoEditorTool.AUDIO -> Icons.AutoMirrored.Outlined.VolumeUp
        })
    }, tool.ordinal) { onSelect(VideoEditorTool.entries[it]) }
}

@Composable
private fun VideoPreviewPane(state: VideoEditorState, session: VideoEditSession?, playback: PreviewPlayback, onToggle: () -> Unit,
    stage: CropStage, modifier: Modifier) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val display = state.displaySize ?: return
    val crop = state.displayCrop ?: return
    val cropTool = state.tool == VideoEditorTool.CROP
    val toggle by rememberUpdatedState(onToggle)
    val description = stringResource(R.string.editor_video_preview_description, cropSizeText(crop.width, crop.height))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier.background(Color.Black).clipToBounds().testTag("editor-preview")
            .semantics { contentDescription = description }
            .pointerInput(cropTool) { if (!cropTool) detectTapGestures(onTap = { toggle() }) }) {
            val box = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            val density = LocalDensity.current
            val fit = if (cropTool) density.cropStageFit(box.width, box.height, display)
                else previewFit(box, display, crop, with(density) { PREVIEW_INSET.toPx() })
            val shown = fit.screen(if (cropTool) EditCrop(0, 0, display.width, display.height) else crop)
            val whole = fit.screen(EditCrop(0, 0, display.width, display.height))
            val orientation = recipe.orientation
            PlaceAt(shown.left, shown.top, shown.width, shown.height) {
                PlaceAt(whole.left - shown.left, whole.top - shown.top, whole.width, whole.height, Modifier.clipToBounds()) {
                    val frameWidth = source.width * fit.scale
                    val frameHeight = source.height * fit.scale
                    PlaceAt((whole.width - frameWidth) / 2, (whole.height - frameHeight) / 2, frameWidth, frameHeight) {
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            scaleX = if (orientation.mirrored) -1f else 1f
                            rotationZ = 90f * orientation.quarterTurns
                        }) { session?.Frame(Modifier.fillMaxSize()) }
                    }
                }
            }
            if (cropTool) {
                CropOverlay(display, crop, stage)
                CropRulers(display, crop, stage)
            } else PlayButton(playback.playing, onToggle, Modifier.align(Alignment.Center))
            if (!playback.ready) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

@Composable
internal fun PlayButton(playing: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(if (playing) R.string.editor_pause else R.string.editor_play)
    FilledTonalIconButton(onClick = onToggle, modifier = modifier.size(48.dp).testTag("editor-play"), shape = CircleShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Color.Black.copy(alpha = 0.55f),
            contentColor = Color.White)) {
        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, label)
    }
}

@Composable
private fun PlaceAt(x: Float, y: Float, width: Float, height: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val w = max(0, width.roundToInt())
        val h = max(0, height.roundToInt())
        val placeables = measurables.map { it.measure(Constraints.fixed(w, h)) }
        val outerWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else w
        val outerHeight = if (constraints.hasBoundedHeight) constraints.maxHeight else h
        layout(outerWidth, outerHeight) { placeables.forEach { it.place(x.roundToInt(), y.roundToInt()) } }
    }
}

private const val VIDEO_PANEL_SHARE = 0.46f
