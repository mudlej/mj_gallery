package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EditWarp
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class CropMode(@StringRes val label: Int, val field: WarpField?) {
    STRAIGHTEN(R.string.editor_straighten, WarpField.STRAIGHTEN),
    VERTICAL(R.string.editor_perspective_vertical, WarpField.VERTICAL),
    HORIZONTAL(R.string.editor_perspective_horizontal, WarpField.HORIZONTAL),
    FRAME(R.string.editor_crop_frame, null),
}

internal enum class WarpField(val range: IntRange) {
    STRAIGHTEN(-EditWarp.STRAIGHTEN_LIMIT..EditWarp.STRAIGHTEN_LIMIT), VERTICAL(-100..100), HORIZONTAL(-100..100);

    fun of(warp: EditWarp): Int = when (this) {
        STRAIGHTEN -> warp.straighten
        VERTICAL -> warp.vertical
        HORIZONTAL -> warp.horizontal
    }

    fun set(warp: EditWarp, value: Int): EditWarp = value.coerceIn(range).let {
        when (this) {
            STRAIGHTEN -> warp.copy(straighten = it)
            VERTICAL -> warp.copy(vertical = it)
            HORIZONTAL -> warp.copy(horizontal = it)
        }
    }
}

internal class WarpControl(val mode: CropMode, val onMode: (CropMode) -> Unit, val shown: EditWarp, val onChange: (EditWarp) -> Unit,
    val onDone: () -> Unit)

@Composable
internal fun CropModeChips(control: WarpControl) {
    val modes = CropMode.entries
    CellRow(modes.map { mode ->
        val value = mode.field?.of(control.shown) ?: 0
        Cell(stringResource(mode.label), "editor-crop-mode-${mode.name}", mode.field?.takeIf { value != 0 }?.let { warpText(it, value) }) {
            if (mode == CropMode.FRAME) Icon(Icons.Outlined.Straighten, null, Modifier.size(22.dp)) else WarpGlyph(mode)
        }
    }, modes.indexOf(control.mode), { control.onMode(modes[it]) }, Modifier.testTag("editor-crop-modes"))
}

@Composable
private fun WarpGlyph(mode: CropMode) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        val path = Path()
        when (mode) {
            CropMode.STRAIGHTEN -> {
                drawLine(color.copy(alpha = 0.5f), Offset(w * 0.08f, h / 2), Offset(w * 0.92f, h / 2), 1.dp.toPx(), StrokeCap.Round)
                drawLine(color, Offset(w * 0.12f, h * 0.72f), Offset(w * 0.88f, h * 0.28f), stroke.width, StrokeCap.Round)
                return@Canvas
            }
            CropMode.VERTICAL -> {
                path.moveTo(w * 0.3f, h * 0.18f); path.lineTo(w * 0.7f, h * 0.18f)
                path.lineTo(w * 0.9f, h * 0.82f); path.lineTo(w * 0.1f, h * 0.82f)
            }
            else -> {
                path.moveTo(w * 0.18f, h * 0.1f); path.lineTo(w * 0.82f, h * 0.3f)
                path.lineTo(w * 0.82f, h * 0.7f); path.lineTo(w * 0.18f, h * 0.9f)
            }
        }
        path.close()
        drawPath(path, color, style = stroke)
    }
}

@Composable
internal fun WarpSlider(control: WarpControl, field: WarpField) {
    val value = field.of(control.shown)
    val current by rememberUpdatedState(control)
    val label = stringResource(CropMode.entries.first { it.field == field }.label)
    val text = warpText(field, value)
    val change = { next: Int -> current.onChange(field.set(current.shown, next)) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.widthIn(min = 64.dp).testTag("editor-warp-value"), textAlign = TextAlign.Center, style = numberStyle(), maxLines = 1)
            StepButton(Icons.Default.Remove, stringResource(R.string.editor_warp_decrease, label), "editor-warp-minus",
                { change(field.of(current.shown) - 1) }, { current.onDone() })
            EditorSlider(
                value = value.toFloat(),
                range = field.range.first.toFloat()..field.range.last.toFloat(),
                onChange = { change(it.roundToInt()) },
                onDone = { current.onDone() },
                origin = 0f,
                modifier = Modifier.weight(1f).testTag("editor-warp-${field.name}-slider")
                    .semantics { contentDescription = label; stateDescription = text }
                    .onPreviewKeyEvent { event ->
                        val delta = when (event.key) {
                            Key.DirectionRight -> 1
                            Key.DirectionLeft -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        when (event.type) {
                            KeyEventType.KeyDown -> change(field.of(current.shown) + delta)
                            KeyEventType.KeyUp -> current.onDone()
                        }
                        true
                    },
            )
            StepButton(Icons.Default.Add, stringResource(R.string.editor_warp_increase, label), "editor-warp-plus",
                { change(field.of(current.shown) + 1) }, { current.onDone() })
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (value != 0) {
                    val reset = stringResource(R.string.editor_reset_value, label)
                    MjTooltip(reset) {
                        IconButton(onClick = { change(0); current.onDone() }, modifier = Modifier.testTag("editor-warp-reset")) {
                            Icon(Icons.Outlined.RestartAlt, reset)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun warpText(field: WarpField, value: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    val sign = when {
        value > 0 -> "+"
        value < 0 -> "−"
        else -> ""
    }
    if (field != WarpField.STRAIGHTEN) return ltrIsolated(sign + NumberFormat.getIntegerInstance(locale).format(abs(value)))
    val degrees = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(abs(value) / 10.0)
    return ltrIsolated(stringResource(R.string.editor_degrees, sign + degrees))
}
