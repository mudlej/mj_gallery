package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.edit.AnimatedClock
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.WEBP_MIME_TYPE
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import java.text.NumberFormat
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun AnimatedEditorRoute(model: AnimatedEditorViewModel, onClose: (EditorResult?) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { model.hostStopped() }
    val history = HistoryControls(state.canUndo, state.canRedo, state.changed, model::undo, model::redo, model::reset)
    EditorShell(state.exit, state.message, history, model::messageShown, model::back, onClose) { controls ->
        when (val load = state.load) {
            AnimatedLoad.Loading -> EditorMessageScreen(model::requestClose) {
                CircularProgressIndicator()
                Text(stringResource(R.string.editor_animated_loading), textAlign = TextAlign.Center)
            }
            is AnimatedLoad.Failed -> EditorMessageScreen(model::requestClose) {
                val webp = state.item?.mimeType.equals(WEBP_MIME_TYPE, ignoreCase = true)
                Text(failureText(load.failure, webp), textAlign = TextAlign.Center, modifier = Modifier.testTag("editor-load-failure"))
            }
            AnimatedLoad.Ready -> AnimatedWorkspace(state, model, controls)
        }
    }
    EditorCommitUi(state.commit, state.source?.let { SaveFacts(state.warnings, state.replace, video = false, state.replaceLocation, state.metadata) },
        state.confirmingDiscard, model)
}

@Composable
private fun failureText(failure: AnimatedFailure, webp: Boolean): String {
    val locale = LocalConfiguration.current.locales[0]
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    fun n(value: Int) = numbers.format(value)
    return when {
        failure == AnimatedFailure.TOO_LARGE && webp ->
            stringResource(R.string.editor_animated_webp_failed_too_large, n(32), n(10_000), n(2))
        failure == AnimatedFailure.TOO_LARGE ->
            stringResource(R.string.editor_animated_failed_too_large, n(32), n(2))
        webp -> stringResource(failure.webpText())
        else -> stringResource(failure.text())
    }
}

private fun AnimatedFailure.webpText(): Int = when (this) {
    AnimatedFailure.UNREADABLE -> R.string.editor_animated_webp_failed_unreadable
    AnimatedFailure.MALFORMED -> R.string.editor_animated_webp_failed_malformed
    AnimatedFailure.UNSUPPORTED -> R.string.editor_animated_webp_failed_unsupported
    AnimatedFailure.TOO_LARGE -> R.string.editor_animated_webp_failed_too_large
    AnimatedFailure.NOT_ANIMATED -> R.string.editor_animated_webp_failed_not_animated
    AnimatedFailure.NO_MEMORY -> R.string.editor_animated_webp_failed_memory
}

private fun AnimatedFailure.text(): Int = when (this) {
    AnimatedFailure.UNREADABLE -> R.string.editor_animated_failed_unreadable
    AnimatedFailure.MALFORMED -> R.string.editor_animated_failed_malformed
    AnimatedFailure.UNSUPPORTED -> R.string.editor_animated_failed_unsupported
    AnimatedFailure.TOO_LARGE -> R.string.editor_animated_failed_too_large
    AnimatedFailure.NOT_ANIMATED -> R.string.editor_animated_failed_not_animated
    AnimatedFailure.NO_MEMORY -> R.string.editor_animated_failed_memory
}

@Composable
private fun AnimatedWorkspace(state: AnimatedEditorState, model: AnimatedEditorViewModel, controls: HistoryControls) {
    val playback by model.playback.collectAsStateWithLifecycle()
    val session by model.frameSession.collectAsStateWithLifecycle()
    var trimEnd by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val panelHeight = maxHeight * ANIMATED_PANEL_SHARE
        val sideWidth = minOf(maxWidth * 0.42f, 420.dp)
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(controls, state.canSave, model::requestClose, model::requestSave)
            val preview: @Composable (Modifier) -> Unit = { modifier ->
                AnimatedPreviewPane(state, session, playback, model::togglePlay, modifier)
            }
            val panel: @Composable (Modifier) -> Unit = { modifier ->
                AnimatedTrimPanel(state, playback, model, trimEnd, { trimEnd = it }, modifier)
            }
            if (wide) Row(Modifier.weight(1f)) {
                preview(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(sideWidth).fillMaxHeight()) {
                    panel(Modifier.weight(1f))
                    AnimatedTabs()
                }
            } else {
                preview(Modifier.weight(1f).fillMaxWidth())
                panel(Modifier.heightIn(max = panelHeight))
                AnimatedTabs()
            }
        }
    }
}

@Composable
private fun AnimatedTrimPanel(state: AnimatedEditorState, playback: PreviewPlayback, model: AnimatedEditorViewModel, trimEnd: Boolean,
    onTrimEnd: (Boolean) -> Unit, modifier: Modifier) {
    val source = state.source ?: return
    val trim = state.trim ?: return
    EditorPanel(Unit, modifier) {
        val thumbnails by model.thumbnails.collectAsStateWithLifecycle()
        TrimPanel(source.durationMs, PixelSize(source.width, source.height), trim, playback, thumbnails, trimEnd, onTrimEnd, model)
    }
}

@Composable
private fun AnimatedTabs() {
    PhotoToolRow(listOf(ToolTab(stringResource(R.string.editor_tool_trim), Icons.Outlined.ContentCut)), 0) {}
}

@Composable
private fun AnimatedPreviewPane(state: AnimatedEditorState, session: AnimatedEditSession?, playback: PreviewPlayback,
    onToggle: () -> Unit, modifier: Modifier) {
    val source = state.source ?: return
    val frames = state.frames ?: return
    val clock = remember(frames) { AnimatedClock(frames) }
    val toggle by rememberUpdatedState(onToggle)
    val description = stringResource(R.string.editor_animated_preview_description)
    val position = stringResource(R.string.editor_animated_frame_position, clock.frameAt(playback.positionMs) + 1, source.frameCount)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.background(Color.Black).clipToBounds().testTag("editor-preview")
            .semantics {
                contentDescription = description
                stateDescription = position
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { toggle() }) }) {
            val frame = session?.frame?.collectAsState()
            Canvas(Modifier.fillMaxSize().padding(PREVIEW_INSET).testTag("editor-animated-frame")) {
                val shown = frame?.value ?: return@Canvas
                val bitmap = shown.bitmap
                val scale = min(size.width / bitmap.width, size.height / bitmap.height)
                val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
                val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
                drawImage(bitmap.asImageBitmap(), dstOffset = IntOffset(((size.width - width) / 2).roundToInt(),
                    ((size.height - height) / 2).roundToInt()), dstSize = IntSize(width, height),
                    filterQuality = if (scale >= 2f) FilterQuality.None else FilterQuality.Low)
            }
            PlayButton(playback.playing, onToggle, Modifier.align(Alignment.Center))
            if (!playback.ready) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}

private const val ANIMATED_PANEL_SHARE = 0.46f
