package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import kotlin.math.roundToInt

private val TRACK_HEIGHT = 16.dp
private val THUMB_GAP = 6.dp

@Composable
internal fun EditorAdjustPanel(state: EditorState, light: Boolean, actions: EditorViewModel, modifier: Modifier = Modifier) {
    val tone = state.recipe?.tone ?: return
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ToneField.entries.filter { it.light == light }.forEach { field ->
            ToneRow(field, field.of(tone), actions)
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ToneRow(field: ToneField, value: Int, actions: EditorViewModel) {
    val label = field.label()
    val signed = signedValue(value)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val current by rememberUpdatedState(value)
    Column(Modifier.fillMaxWidth().testTag("editor-tone-${field.name}")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(signed, style = MaterialTheme.typography.bodyMedium)
            Box(Modifier.size(48.dp)) {
                if (value != 0) {
                    val reset = stringResource(R.string.editor_reset_value, label)
                    IconButton(onClick = { actions.setTone(field, 0); actions.commitTone() }) {
                        Icon(Icons.Outlined.RestartAlt, reset)
                    }
                }
            }
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { actions.setTone(field, it.roundToInt()) },
            onValueChangeFinished = actions::commitTone,
            valueRange = -EDIT_ADJUSTMENT_LIMIT.toFloat()..EDIT_ADJUSTMENT_LIMIT.toFloat(),
            track = { CentredTrack(value) },
            modifier = Modifier.fillMaxWidth().testTag("editor-tone-${field.name}-slider")
                .semantics { contentDescription = label; stateDescription = signed }
                .onPreviewKeyEvent { event ->
                    val delta = when (event.key) {
                        Key.DirectionRight -> if (rtl) -1 else 1
                        Key.DirectionLeft -> if (rtl) 1 else -1
                        else -> return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> actions.setTone(field, current + delta)
                        KeyEventType.KeyUp -> actions.commitTone()
                    }
                    true
                },
        )
    }
}

@Composable
private fun CentredTrack(value: Int) {
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.secondaryContainer
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.fillMaxWidth().height(TRACK_HEIGHT)) {
        val fraction = (value + EDIT_ADJUSTMENT_LIMIT).toFloat() / (2 * EDIT_ADJUSTMENT_LIMIT)
        val thumb = size.width * if (rtl) 1 - fraction else fraction
        val centre = size.width / 2
        val gap = THUMB_GAP.toPx()
        val outer = CornerRadius(size.height / 2)
        val inner = CornerRadius(2.dp.toPx())
        fun segment(from: Float, to: Float, color: Color, start: CornerRadius, end: CornerRadius) {
            if (to - from < 1f) return
            drawPath(Path().apply {
                addRoundRect(RoundRect(from, 0f, to, size.height, topLeftCornerRadius = start, topRightCornerRadius = end,
                    bottomRightCornerRadius = end, bottomLeftCornerRadius = start))
            }, color)
        }
        segment(0f, thumb - gap, inactive, outer, inner)
        segment(thumb + gap, size.width, inactive, inner, outer)
        if (thumb > centre) segment(centre, thumb - gap, active, inner, inner)
        else segment(thumb + gap, centre, active, inner, inner)
    }
}

@Composable
private fun signedValue(value: Int): String {
    val text = integerFormat().format(kotlin.math.abs(value))
    return ltrIsolated(when {
        value > 0 -> "+$text"
        value < 0 -> "−$text"
        else -> text
    })
}

@Composable
private fun ToneField.label(): String = stringResource(when (this) {
    ToneField.EXPOSURE -> R.string.editor_exposure
    ToneField.BRIGHTNESS -> R.string.editor_brightness
    ToneField.CONTRAST -> R.string.editor_contrast
    ToneField.HIGHLIGHTS -> R.string.editor_highlights
    ToneField.SHADOWS -> R.string.editor_shadows
    ToneField.BLACK_POINT -> R.string.editor_black_point
    ToneField.SATURATION -> R.string.editor_saturation
    ToneField.VIBRANCE -> R.string.editor_vibrance
    ToneField.WARMTH -> R.string.editor_warmth
    ToneField.TINT -> R.string.editor_tint
})
