package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjConnectedChoice
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.preferences.DoubleTapZoom

private const val PREVIEW_PHOTO_HEIGHT = 0.42f

@Composable
internal fun DoubleTapZoomSection(
    title: String,
    steps: Boolean,
    zoom: DoubleTapZoom,
    enabled: Boolean,
    onChange: (steps: Boolean, zoom: DoubleTapZoom) -> Unit,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        position = position,
        modifier = modifier,
        interaction = Modifier.clickable(enabled = enabled, role = Role.Button) { open = true },
        trailing = { Icon(Icons.Rounded.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    ) {
        SettingsRowTitle(title)
        Text(
            text = stringResource(R.string.settings_double_tap_value,
                stringResource(if (steps) R.string.settings_double_tap_steps else R.string.settings_double_tap_single),
                choiceLabelText(zoom)),
            style = MaterialTheme.typography.bodyMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (open) DoubleTapZoomDialog(title, steps, zoom, enabled) { newSteps, newZoom ->
        open = false
        if (newSteps != steps || newZoom != zoom) onChange(newSteps, newZoom)
    }
}

@Composable
private fun DoubleTapZoomDialog(
    title: String,
    savedSteps: Boolean,
    savedZoom: DoubleTapZoom,
    enabled: Boolean,
    onClose: (steps: Boolean, zoom: DoubleTapZoom) -> Unit,
) {
    var steps by rememberSaveable { mutableStateOf(savedSteps) }
    var zoom by rememberSaveable { mutableStateOf(savedZoom) }
    val levels = if (steps) DoubleTapZoom.entries - DoubleTapZoom.FILL else DoubleTapZoom.entries
    val stepsZoom = if (zoom == DoubleTapZoom.FILL) DoubleTapZoom.X2.scale else zoom.scale
    AlertDialog(
        onDismissRequest = { onClose(steps, zoom) },
        title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MjSpacing.md)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm)) {
                    ZoomStyleCard(stringResource(R.string.settings_double_tap_steps),
                        stringResource(R.string.settings_double_tap_steps_brief), steps, enabled,
                        listOf(1f, 1f / PREVIEW_PHOTO_HEIGHT, stepsZoom / PREVIEW_PHOTO_HEIGHT),
                        Modifier.weight(1f).fillMaxHeight()) {
                        steps = true
                        if (zoom == DoubleTapZoom.FILL) zoom = DoubleTapZoom.X2
                    }
                    ZoomStyleCard(stringResource(R.string.settings_double_tap_single),
                        stringResource(R.string.settings_double_tap_single_brief), !steps, enabled,
                        listOf(1f, if (zoom == DoubleTapZoom.FILL) 1f / PREVIEW_PHOTO_HEIGHT else zoom.scale),
                        Modifier.weight(1f).fillMaxHeight()) { steps = false }
                }
                Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xs)) {
                    Text(stringResource(R.string.settings_double_tap_level), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (steps) R.string.settings_double_tap_level_steps else R.string.settings_double_tap_level_single),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    MjConnectedChoice(
                        labels = levels.map {
                            if (it == DoubleTapZoom.FILL) stringResource(R.string.settings_zoom_fill_short) else choiceLabelText(it)
                        },
                        selected = levels.indexOf(zoom),
                        onSelect = { zoom = levels[it] },
                        enabled = enabled,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(steps, zoom) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.settings_done)) }
        },
        dismissButton = {
            TextButton(onClick = { steps = true; zoom = DoubleTapZoom.X2 }, enabled = enabled && (!steps || zoom != DoubleTapZoom.X2),
                shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.settings_double_tap_reset))
            }
        },
    )
}

@Composable
private fun ZoomStyleCard(
    label: String,
    brief: String,
    selected: Boolean,
    enabled: Boolean,
    scales: List<Float>,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .clip(shape)
            .background(if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh)
            .border(if (selected) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant), shape)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(MjSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
    ) {
        val frame = scheme.onSurfaceVariant
        val photo = scheme.primary
        val subject = scheme.tertiaryContainer
        val screen = scheme.surface
        Canvas(Modifier.fillMaxWidth().height(56.dp)) { drawZoomFrames(scales, frame, photo, subject, screen) }
        Text(label, style = MaterialTheme.typography.titleSmall,
            color = if (selected) scheme.onSecondaryContainer else scheme.onSurface)
        Text(brief, style = MaterialTheme.typography.bodySmall,
            color = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant)
    }
}

private fun DrawScope.drawZoomFrames(scales: List<Float>, frame: Color, photo: Color, subject: Color, screen: Color) {
    val height = size.height
    val width = height * 0.5f
    val gap = (size.width - width * scales.size) / scales.size
    scales.forEachIndexed { index, scale ->
        val slot = if (layoutDirection == LayoutDirection.Rtl) scales.size - 1 - index else index
        val left = gap / 2 + slot * (width + gap)
        val corner = CornerRadius(width * 0.16f)
        drawRoundRect(screen, Offset(left, 0f), Size(width, height), corner)
        clipRect(left, 0f, left + width, height) {
            val photoWidth = width * scale
            val photoHeight = height * PREVIEW_PHOTO_HEIGHT * scale
            val center = Offset(left + width / 2, height / 2)
            drawRect(photo, Offset(center.x - photoWidth / 2, center.y - photoHeight / 2), Size(photoWidth, photoHeight))
            drawCircle(subject, photoHeight * 0.22f, center)
        }
        drawRoundRect(frame, Offset(left, 0f), Size(width, height), corner, style = Stroke(1.5.dp.toPx()))
    }
}
