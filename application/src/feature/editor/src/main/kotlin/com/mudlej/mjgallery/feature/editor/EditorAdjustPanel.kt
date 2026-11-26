package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EDIT_ADJUSTMENT_LIMIT
import com.mudlej.mjgallery.media.edit.ToneColor
import kotlin.math.roundToInt

@Composable
internal fun EditorAdjustPanel(state: EditorState, light: Boolean, selected: ToneField, onSelect: (ToneField) -> Unit,
    actions: EditorViewModel, modifier: Modifier = Modifier) {
    val tone = state.recipe?.tone ?: return
    ToneAdjustPanel(tone, light, selected, onSelect, actions::setTone, actions::commitTone, modifier)
}

@Composable
internal fun ToneAdjustPanel(tone: ToneColor, light: Boolean, selected: ToneField, onSelect: (ToneField) -> Unit,
    onChange: (ToneField, Int) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val fields = ToneField.entries.filter { it.light == light }
    val field = selected.takeIf { it in fields } ?: fields.first()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()
            .testTag("editor-tone-fields"),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            fields.forEach { ToneChip(it, it.of(tone), it == field) { onSelect(it) } }
        }
        ToneSlider(field, field.of(tone), onChange, onDone)
    }
}

@Composable
private fun ToneChip(field: ToneField, value: Int, selected: Boolean, onClick: () -> Unit) =
    AdjustChip(field.label(), value, selected, "editor-tone-${field.name}", onClick)

@Composable
private fun ToneSlider(field: ToneField, value: Int, onChange: (ToneField, Int) -> Unit, onDone: () -> Unit) = AdjustSlider(
    field.label(), value, -EDIT_ADJUSTMENT_LIMIT..EDIT_ADJUSTMENT_LIMIT, "editor-tone", "editor-tone-${field.name}-slider",
    { onChange(field, it) }, onDone)

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun AdjustChip(label: String, value: Int, selected: Boolean, tag: String, onClick: () -> Unit, signed: Boolean = true,
    shown: String? = null) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) view.bringIntoView() }
    FilterChip(selected = selected, onClick = onClick, modifier = Modifier.bringIntoViewRequester(view)
        .semantics { role = Role.RadioButton }.testTag(tag),
        label = {
            Text(label, maxLines = 1)
            if (value != 0) Text(shown ?: adjustValue(value, signed), Modifier.padding(start = 6.dp), maxLines = 1,
                color = MaterialTheme.colorScheme.primary, style = numberStyle())
        })
}

@Composable
internal fun AdjustSlider(label: String, value: Int, range: IntRange, tag: String, sliderTag: String, onChange: (Int) -> Unit,
    onDone: () -> Unit, signs: Boolean = true, steps: Pair<String, String>? = null) {
    val signed = adjustValue(value, signs)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val current by rememberUpdatedState(value)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(signed, Modifier.widthIn(min = 48.dp).testTag("$tag-value"), textAlign = TextAlign.Center, style = numberStyle(), maxLines = 1)
        if (steps != null) StepButton(Icons.Default.Remove, steps.first, "$tag-minus", { onChange((current - 1).coerceIn(range)) }, onDone)
        EditorSlider(
            value = value.toFloat(),
            range = range.first.toFloat()..range.last.toFloat(),
            onChange = { onChange(it.roundToInt()) },
            onDone = onDone,
            origin = 0f,
            modifier = Modifier.weight(1f).testTag(sliderTag)
                .semantics { contentDescription = label; stateDescription = signed }
                .onPreviewKeyEvent { event ->
                    val delta = when (event.key) {
                        Key.DirectionRight -> if (rtl) -1 else 1
                        Key.DirectionLeft -> if (rtl) 1 else -1
                        else -> return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> onChange((current + delta).coerceIn(range))
                        KeyEventType.KeyUp -> onDone()
                    }
                    true
                },
        )
        if (steps != null) StepButton(Icons.Default.Add, steps.second, "$tag-plus", { onChange((current + 1).coerceIn(range)) }, onDone)
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (value != 0) {
                val reset = stringResource(R.string.editor_reset_value, label)
                MjTooltip(reset) {
                    IconButton(onClick = { onChange(0); onDone() }, modifier = Modifier.testTag("$tag-reset")) {
                        Icon(Icons.Outlined.RestartAlt, reset)
                    }
                }
            }
        }
    }
}

@Composable
private fun adjustValue(value: Int, signed: Boolean): String =
    if (signed) signedValue(value) else ltrIsolated(integerFormat().format(value))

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
