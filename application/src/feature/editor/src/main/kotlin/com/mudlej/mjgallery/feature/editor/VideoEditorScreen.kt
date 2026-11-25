package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PreviewPlayback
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
    val controllers = videoTools.map { tool -> key(tool.tool.id) { tool.controller(state, model) } }
    val selected = videoTools.indexOfFirst { it.tool == state.tool }.coerceAtLeast(0)
    val active = controllers[selected]
    val tabs: @Composable () -> Unit = {
        PhotoToolRow(videoTools.map { ToolTab(stringResource(it.label), it.icon) }, selected) { model.selectTool(videoTools[it].tool) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val panelHeight = maxHeight * VIDEO_PANEL_SHARE
        val sideWidth = minOf(maxWidth * 0.42f, 420.dp)
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(controls, state.canSave, model::requestClose, model::requestSave)
            val preview: @Composable (Modifier) -> Unit = { modifier ->
                VideoPreviewPane(state, session, playback, model::togglePlay, active, modifier)
            }
            val panel: @Composable (Modifier) -> Unit = { modifier ->
                if (state.source != null && state.chosen != null) EditorPanel(state.tool, modifier) { active.Panel() }
            }
            if (wide) Row(Modifier.weight(1f)) {
                preview(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(sideWidth).fillMaxHeight()) {
                    panel(Modifier.weight(1f))
                    tabs()
                }
            } else {
                preview(Modifier.weight(1f).fillMaxWidth())
                panel(Modifier.heightIn(max = panelHeight))
                tabs()
            }
        }
    }
}

@Composable
private fun VideoPreviewPane(state: VideoEditorState, session: VideoEditSession?, playback: PreviewPlayback, onToggle: () -> Unit,
    tool: VideoToolController, modifier: Modifier) {
    val source = state.source ?: return
    val recipe = state.recipe ?: return
    val display = state.displaySize ?: return
    val crop = state.displayCrop ?: return
    val whole = tool.wholePicture
    val toggle by rememberUpdatedState(onToggle)
    val description = stringResource(R.string.editor_video_preview_description, cropSizeText(crop.width, crop.height))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier.background(Color.Black).clipToBounds().testTag("editor-preview")
            .semantics { contentDescription = description }
            .pointerInput(whole) { if (!whole) detectTapGestures(onTap = { toggle() }) }) {
            val box = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            val density = LocalDensity.current
            val fit = if (whole) density.cropStageFit(box.width, box.height, display)
                else previewFit(box, display, crop, with(density) { PREVIEW_INSET.toPx() })
            val frame = EditCrop(0, 0, display.width, display.height)
            val shown = fit.screen(if (whole) frame else crop)
            val all = fit.screen(frame)
            val orientation = recipe.orientation
            PlaceAt(shown.left, shown.top, shown.width, shown.height) {
                PlaceAt(all.left - shown.left, all.top - shown.top, all.width, all.height, Modifier.clipToBounds()) {
                    val frameWidth = source.width * fit.scale
                    val frameHeight = source.height * fit.scale
                    PlaceAt((all.width - frameWidth) / 2, (all.height - frameHeight) / 2, frameWidth, frameHeight) {
                        Box(Modifier.fillMaxSize().graphicsLayer {
                            scaleX = if (orientation.mirrored) -1f else 1f
                            rotationZ = 90f * orientation.quarterTurns
                        }) { session?.Frame(Modifier.fillMaxSize()) }
                    }
                }
            }
            if (whole) tool.Overlay(display, crop) else PlayButton(playback.playing, onToggle, Modifier.align(Alignment.Center))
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
