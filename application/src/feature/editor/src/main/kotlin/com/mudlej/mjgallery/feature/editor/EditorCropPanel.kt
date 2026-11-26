package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.FilledTonalIconToggleButton
import com.mudlej.mjgallery.media.edit.EditWarp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Rotate90DegreesCcw
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import java.text.NumberFormat
import kotlin.math.roundToInt

internal class CropStage(val active: CropEdge, val onActive: (CropEdge) -> Unit, val actions: CropActions, val step: Int = 1)

@Composable
internal fun integerFormat(): NumberFormat = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])

@Composable
internal fun cropSizeText(width: Int, height: Int): String {
    val numbers = integerFormat()
    return ltrIsolated(stringResource(R.string.editor_crop_size, ltrIsolated(numbers.format(width)),
        ltrIsolated(numbers.format(height))))
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun EditorCropPanel(aspect: EditorAspect, crop: EditCrop, stage: CropStage, more: Boolean, onMore: (Boolean) -> Unit,
    modifier: Modifier = Modifier, warp: WarpControl? = null) {
    val actions = stage.actions
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CropAction(Icons.Outlined.Rotate90DegreesCcw, stringResource(R.string.editor_rotate_left), actions::rotateLeft)
            CropAction(Icons.Outlined.Rotate90DegreesCw, stringResource(R.string.editor_rotate_right), actions::rotateRight)
            CropAction(Icons.Outlined.Flip, stringResource(R.string.editor_flip_horizontal), actions::flipHorizontal)
            CropAction(Icons.Outlined.Flip, stringResource(R.string.editor_flip_vertical), actions::flipVertical, turned = true)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                AspectAction(aspect, cropSizeText(crop.width, crop.height), actions::setAspect)
            }
            CropMore(more, onMore, warp != null && warp.shown != EditWarp.NONE)
        }
        if (!more) return@Column
        LocalZoomHold.current?.let { hold ->
            ZoomBar(hold.state.value, hold.scale, hold.largest, { hold.state.value = it }, Modifier.align(Alignment.CenterHorizontally), always = true)
        }
        if (warp != null) CropModeChips(warp)
        val field = warp?.mode?.field
        if (warp != null && field != null) WarpSlider(warp, field) else CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                EdgeSegments(crop, stage, Modifier.weight(1f))
                Spacer(Modifier.width(4.dp))
                val name = stage.active.label()
                val two = stage.step != 1
                StepButton(Icons.Default.Remove, stringResource(if (two) R.string.editor_nudge_decrease_two
                    else R.string.editor_nudge_decrease, name), "editor-edge-minus",
                    { actions.nudgeEdge(stage.active, -stage.step) }, actions::commitCrop)
                StepButton(Icons.Default.Add, stringResource(if (two) R.string.editor_nudge_increase_two
                    else R.string.editor_nudge_increase, name), "editor-edge-plus",
                    { actions.nudgeEdge(stage.active, stage.step) }, actions::commitCrop)
            }
        }
    }
}

@Composable
internal fun numberStyle() = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)

@Composable
private fun EdgeSegments(crop: EditCrop, stage: CropStage, modifier: Modifier) {
    val numbers = integerFormat()
    val segments = EDGE_ORDER.map { edge ->
        val value = edge.of(crop)
        val text = ltrIsolated(numbers.format(value))
        Segment(edge.label(), pluralStringResource(R.plurals.editor_pixels, value, numbers.format(value)), "editor-edge-${edge.name}") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EdgeGlyph(edge)
                val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
                Text(text, style = style, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = style.fontSize))
            }
        }
    }
    SegmentRow(segments, EDGE_ORDER.indexOf(stage.active), { stage.onActive(EDGE_ORDER[it]) }, modifier)
}

@Composable
internal fun CropEdge.label(): String = stringResource(when (this) {
    CropEdge.LEFT -> R.string.editor_edge_left
    CropEdge.RIGHT -> R.string.editor_edge_right
    CropEdge.TOP -> R.string.editor_edge_top
    CropEdge.BOTTOM -> R.string.editor_edge_bottom
})

@Composable
private fun EdgeGlyph(edge: CropEdge) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(16.dp)) {
        val inset = 1.5.dp.toPx()
        val box = Size(size.width - 2 * inset, size.height - 2 * inset)
        drawRoundRect(color.copy(alpha = 0.45f), Offset(inset, inset), box, CornerRadius(2.dp.toPx()), Stroke(1.dp.toPx()))
        val (from, to) = when (edge) {
            CropEdge.LEFT -> Offset(inset, inset) to Offset(inset, size.height - inset)
            CropEdge.RIGHT -> Offset(size.width - inset, inset) to Offset(size.width - inset, size.height - inset)
            CropEdge.TOP -> Offset(inset, inset) to Offset(size.width - inset, inset)
            CropEdge.BOTTOM -> Offset(inset, size.height - inset) to Offset(size.width - inset, size.height - inset)
        }
        drawLine(color, from, to, 3.dp.toPx(), StrokeCap.Round)
    }
}

private fun CropEdge.of(crop: EditCrop): Int = when (this) {
    CropEdge.LEFT -> crop.left
    CropEdge.RIGHT -> crop.right
    CropEdge.TOP -> crop.top
    CropEdge.BOTTOM -> crop.bottom
}

@Composable
private fun CropAction(icon: ImageVector, label: String, onClick: () -> Unit, turned: Boolean = false) {
    MjTooltip(label) {
        IconButton(onClick = onClick) { Icon(icon, label, if (turned) Modifier.rotate(90f) else Modifier) }
    }
}

@Composable
private fun CropMore(more: Boolean, onMore: (Boolean) -> Unit, changed: Boolean) {
    val label = stringResource(R.string.editor_crop_more)
    MjTooltip(label) {
        FilledTonalIconToggleButton(checked = more, onCheckedChange = onMore, modifier = Modifier.testTag("editor-crop-more")) {
            Icon(Icons.Outlined.Tune, label, tint = if (changed && !more) MaterialTheme.colorScheme.primary else LocalContentColor.current)
        }
    }
}

@Composable
private fun AspectAction(aspect: EditorAspect, size: String, onAspect: (EditorAspect) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val title = stringResource(R.string.editor_aspect)
    val current = aspect.label()
    val locked = aspect != EditorAspect.FREE
    Box {
        Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(onClickLabel = title, role = Role.DropdownList) { expanded = true }
            .semantics { contentDescription = title; stateDescription = current }.testTag("editor-aspect").padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val tint = if (locked) MaterialTheme.colorScheme.primary else LocalContentColor.current
            Icon(Icons.Outlined.AspectRatio, null, tint = tint)
            Column {
                Text(current, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1,
                    softWrap = false, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
                Text(size, Modifier.testTag("editor-crop-size"), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum",
                    textDirection = TextDirection.Ltr), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            EditorAspect.entries.forEach { choice ->
                val selected = choice == aspect
                DropdownMenuItem(text = { Text(choice.label()) },
                    leadingIcon = { if (selected) Icon(Icons.Outlined.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { expanded = false; onAspect(choice) },
                    modifier = Modifier.semantics { role = Role.RadioButton; this.selected = selected })
            }
        }
    }
}

@Composable
internal fun EditorAspect.label(): String = when (this) {
    EditorAspect.FREE -> stringResource(R.string.editor_aspect_free)
    EditorAspect.ORIGINAL -> stringResource(R.string.editor_aspect_original)
    else -> ltrIsolated("${integerFormat().format(width)}:${integerFormat().format(height)}")
}

@Composable
internal fun CropRulers(display: PixelSize, crop: EditCrop, stage: CropStage) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val fit = with(density) {
                cropStageFit(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), display, LocalZoomView.current)
            }

            val image = fit.screen(EditCrop(0, 0, display.width, display.height))
            val band = with(density) { RULER_BAND.toPx() }
            val below = minOf(image.bottom, constraints.maxHeight - band)
            val beside = minOf(image.right, constraints.maxWidth - band)
            val reach = with(density) { (RULER_BAND / 2).toPx() }
            val active = stage.active
            RangeRuler(vertical = false, range = display.width.toFloat(), start = crop.left.toFloat(), end = crop.right.toFloat(),
                trackStart = image.left, trackLength = image.width,
                startThumb = edgeThumb(CropEdge.LEFT, crop.left), endThumb = edgeThumb(CropEdge.RIGHT, crop.right),
                selectedEnd = when (active) { CropEdge.LEFT -> false; CropEdge.RIGHT -> true; else -> null },
                actions = rulerActions(stage, CropEdge.LEFT, CropEdge.RIGHT),
                modifier = Modifier.offset { IntOffset(0, below.roundToInt()) }
                    .width(with(density) { minOf(image.right + reach, beside + band).toDp() }).height(RULER_BAND).testTag("editor-horizontal"))
            RangeRuler(vertical = true, range = display.height.toFloat(), start = crop.top.toFloat(), end = crop.bottom.toFloat(),
                trackStart = image.top, trackLength = image.height,
                startThumb = edgeThumb(CropEdge.TOP, crop.top), endThumb = edgeThumb(CropEdge.BOTTOM, crop.bottom),
                selectedEnd = when (active) { CropEdge.TOP -> false; CropEdge.BOTTOM -> true; else -> null },
                actions = rulerActions(stage, CropEdge.TOP, CropEdge.BOTTOM),
                modifier = Modifier.offset { IntOffset(beside.roundToInt(), 0) }
                    .width(RULER_BAND).height(with(density) { minOf(image.bottom, below).toDp() }).testTag("editor-vertical"))
        }
    }
}

@Composable
private fun edgeThumb(edge: CropEdge, value: Int) = RulerThumb(edge.label(),
    pluralStringResource(R.plurals.editor_pixels, value, integerFormat().format(value)), "editor-ruler-${edge.name}")

private fun rulerActions(stage: CropStage, start: CropEdge, end: CropEdge) = RulerActions(
    onMove = { isEnd, value -> stage.actions.cropEdge(if (isEnd) end else start, value.roundToInt()) },
    onStep = { isEnd, direction -> stage.actions.nudgeEdge(if (isEnd) end else start, direction * stage.step) },
    onDone = stage.actions::commitCrop,
    onSelect = { isEnd -> stage.onActive(if (isEnd) end else start) },
)

private val EDGE_ORDER = listOf(CropEdge.LEFT, CropEdge.RIGHT, CropEdge.TOP, CropEdge.BOTTOM)
