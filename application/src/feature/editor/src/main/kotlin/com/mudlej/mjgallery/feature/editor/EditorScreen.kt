package com.mudlej.mjgallery.feature.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.LeadingIconTab
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.media.edit.CropEdge
import kotlinx.coroutines.launch

@Composable
fun EditorRoute(model: EditorViewModel, onClose: (EditorResult?) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    HdrWindowFor(preview?.original)
    val history = HistoryControls(state.canUndo, state.canRedo, state.changed, model::undo, model::redo, model::reset)
    EditorShell(state.exit, state.message, history, model::messageShown, model::back, onClose,
        Modifier.onSizeChanged { model.setViewport(it.width, it.height) }) { controls ->
        when (val load = state.load) {
            EditorLoad.Loading -> EditorMessageScreen(model::requestClose) {
                CircularProgressIndicator()
                Text(stringResource(R.string.editor_loading), textAlign = TextAlign.Center)
            }
            is EditorLoad.Failed -> EditorMessageScreen(model::requestClose) {
                Text(stringResource(when (load.failure) {
                    EditorLoadFailure.UNSUPPORTED, EditorLoadFailure.UNDECODABLE -> R.string.editor_failed_unsupported
                    EditorLoadFailure.UNREADABLE -> R.string.editor_failed_unreadable
                    EditorLoadFailure.NO_MEMORY -> R.string.editor_failed_memory
                }), textAlign = TextAlign.Center, modifier = Modifier.testTag("editor-load-failure"))
            }
            EditorLoad.Ready -> EditorWorkspace(state, preview, model, controls)
        }
    }
    EditorCommitUi(state.commit, state.source?.let { SaveFacts(state.plan?.warnings ?: it.warnings, state.replace, video = false, state.replaceLocation, state.metadata) },
        state.confirmingDiscard, model)
}

internal class HistoryControls(
    val canUndo: Boolean,
    val canRedo: Boolean,
    val canReset: Boolean,
    val undo: () -> Unit,
    val redo: () -> Unit,
    val reset: () -> Unit,
)

@Composable
internal fun EditorShell(exit: EditorExit?, message: EditorMessage?, history: HistoryControls, onMessageShown: () -> Unit,
    onBack: () -> Unit, onClose: (EditorResult?) -> Unit, modifier: Modifier = Modifier,
    content: @Composable (HistoryControls) -> Unit) {
    if (exit != null) LaunchedEffect(exit) { onClose(exit.result) }
    BackHandler(enabled = exit == null) { onBack() }
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val messages = rememberCoroutineScope()
    LaunchedEffect(message) {
        val shown = message ?: return@LaunchedEffect
        val text = resources.getString(when (shown) {
            EditorMessage.CONSENT_DENIED -> R.string.editor_consent_denied
            EditorMessage.CONSENT_UNAVAILABLE -> R.string.editor_consent_unavailable
            EditorMessage.EXPORT_CANCELLED -> R.string.editor_export_cancelled
        })
        messages.launch { snackbar.showSnackbar(text) }
        onMessageShown()
    }
    var announcement by remember { mutableStateOf("") }
    var announcements by remember { mutableIntStateOf(0) }
    val undone = stringResource(R.string.editor_undone)
    val redone = stringResource(R.string.editor_redone)
    val resetDone = stringResource(R.string.editor_reset_done)
    val announce = { text: String -> announcement = text + ANNOUNCEMENT_TOGGLE.repeat(++announcements % 2) }
    val controls = HistoryControls(history.canUndo, history.canRedo, history.canReset,
        undo = { if (history.canUndo) { history.undo(); announce(undone) } },
        redo = { if (history.canRedo) { history.redo(); announce(redone) } },
        reset = { if (history.canReset) { history.reset(); announce(resetDone) } })
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("editor").semantics { testTagsAsResourceId = true }
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) return@onPreviewKeyEvent false
            when {
                event.key == Key.Z && event.isShiftPressed || event.key == Key.Y -> { controls.redo(); true }
                event.key == Key.Z -> { controls.undo(); true }
                else -> false
            }
        }.then(modifier).windowInsetsPadding(WindowInsets.safeDrawing)) {
        content(controls)
        Box(Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = announcement
        })
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
internal fun EditorMessageScreen(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp)) { CloseButton(onClose) }
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

@Composable
private fun EditorWorkspace(state: EditorState, preview: EditorPreview?, model: EditorViewModel, controls: HistoryControls) {
    var showOriginal by rememberSaveable { mutableStateOf(false) }
    var activeEdge by rememberSaveable { mutableStateOf(CropEdge.LEFT) }
    var lightField by rememberSaveable { mutableStateOf(ToneField.EXPOSURE) }
    var colourField by rememberSaveable { mutableStateOf(ToneField.SATURATION) }
    val stage = CropStage(activeEdge, { activeEdge = it }, model)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val panelHeight = maxHeight * PANEL_SHARE
        val sideWidth = minOf(maxWidth * 0.42f, 420.dp)
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(controls, state.changed && state.commit == EditorCommitStage.None, model::requestClose,
                model::requestSave, showOriginal) { showOriginal = it }
            val previewPane: @Composable (Modifier) -> Unit = { modifier ->
                EditorPreviewPane(state, preview, showOriginal, stage, modifier)
            }
            val panel: @Composable (Modifier) -> Unit = { modifier ->
                EditorPanel(state.tool, modifier) {
                    when (state.tool) {
                        EditorTool.CROP -> state.displayCrop?.let { EditorCropPanel(state.aspect, it, stage) }
                        EditorTool.LIGHT -> EditorAdjustPanel(state, light = true, lightField, { lightField = it }, model)
                        EditorTool.COLOUR -> EditorAdjustPanel(state, light = false, colourField, { colourField = it }, model)
                    }
                }
            }
            if (wide) Row(Modifier.weight(1f)) {
                previewPane(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.width(sideWidth).fillMaxHeight()) {
                    panel(Modifier.weight(1f))
                    EditorTabs(state.tool, model::selectTool)
                }
            } else {
                previewPane(Modifier.weight(1f).fillMaxWidth())
                panel(Modifier.heightIn(max = panelHeight))
                EditorTabs(state.tool, model::selectTool)
            }
        }
    }
}

@Composable
internal fun EditorPanel(tool: Any, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(key(tool) { rememberScrollState() }).padding(vertical = 4.dp).testTag("editor-panel"),
        content = content)
}

@Composable
internal fun EditorTopBar(controls: HistoryControls, saveEnabled: Boolean, onClose: () -> Unit, onSave: () -> Unit,
    showOriginal: Boolean? = null, onShowOriginal: (Boolean) -> Unit = {}) {
    val large = LocalDensity.current.fontScale >= LARGE_FONT
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        CloseButton(onClose)
        val title = stringResource(R.string.editor_title)
        Box(Modifier.weight(1f).semantics { paneTitle = title }) {
            if (!large) Text(title, Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BarAction(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.editor_undo), controls.canUndo, controls.undo)
        BarAction(Icons.AutoMirrored.Outlined.Redo, stringResource(R.string.editor_redo), controls.canRedo, controls.redo)
        if (large) {
            val reset = MjOverflowItem(stringResource(R.string.editor_reset), controls.canReset, controls.reset)
            val original = showOriginal?.let { shown ->
                MjOverflowItem(stringResource(if (shown) R.string.editor_hide_original else R.string.editor_show_original)) {
                    onShowOriginal(!shown)
                }
            }
            MjOverflowMenu(listOfNotNull(reset, original), Modifier.testTag("editor-more"))
        } else {
            BarAction(Icons.Outlined.RestartAlt, stringResource(R.string.editor_reset), controls.canReset, controls.reset)
            if (showOriginal != null) ShowOriginalToggle(showOriginal, onShowOriginal)
        }
        Spacer(Modifier.width(4.dp))
        Button(onClick = onSave, enabled = saveEnabled, modifier = Modifier.testTag("editor-save")) {
            Text(stringResource(R.string.editor_save), maxLines = 1)
        }
    }
}

@Composable
private fun CloseButton(onClose: () -> Unit) = BarAction(Icons.Default.Close, stringResource(R.string.editor_close), true, onClose)

@Composable
private fun BarAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    MjTooltip(label) {
        IconButton(onClick = onClick, enabled = enabled) { Icon(icon, label) }
    }
}

@Composable
private fun EditorTabs(tool: EditorTool, onSelect: (EditorTool) -> Unit) {
    EditorToolTabs(EditorTool.entries.map { entry ->
        ToolTab(stringResource(when (entry) {
            EditorTool.CROP -> R.string.editor_tool_crop
            EditorTool.LIGHT -> R.string.editor_tool_light
            EditorTool.COLOUR -> R.string.editor_tool_colour
        }), when (entry) {
            EditorTool.CROP -> Icons.Outlined.Crop
            EditorTool.LIGHT -> Icons.Outlined.LightMode
            EditorTool.COLOUR -> Icons.Outlined.Palette
        })
    }, tool.ordinal) { onSelect(EditorTool.entries[it]) }
}

internal class ToolTab(val label: String, val icon: ImageVector)

@Composable
internal fun EditorToolTabs(tabs: List<ToolTab>, selected: Int, onSelect: (Int) -> Unit) {
    PrimaryTabRow(selectedTabIndex = selected, containerColor = Color.Black, divider = {}, modifier = Modifier.testTag("editor-tools")) {
        val stacked = LocalDensity.current.fontScale > STACKED_TABS_FONT
        tabs.forEachIndexed { index, tab ->
            val text: @Composable () -> Unit = { Text(tab.label, textAlign = TextAlign.Center, maxLines = 1, softWrap = false) }
            val icon: @Composable () -> Unit = { Icon(tab.icon, null) }
            val active = MaterialTheme.colorScheme.primary
            val idle = MaterialTheme.colorScheme.onSurfaceVariant
            if (stacked) Tab(selected = index == selected, onClick = { onSelect(index) }, selectedContentColor = active,
                unselectedContentColor = idle, text = text, icon = icon)
            else LeadingIconTab(selected = index == selected, onClick = { onSelect(index) }, selectedContentColor = active,
                unselectedContentColor = idle, text = text, icon = icon)
        }
    }
}

private const val PANEL_SHARE = 0.4f
private const val LARGE_FONT = 1.5f
private const val STACKED_TABS_FONT = 1.3f

private const val ANNOUNCEMENT_TOGGLE = "\u200B"
