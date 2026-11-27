package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.PixelSize

internal enum class AdjustPart(@StringRes val label: Int, val tag: String) {
    LIGHT(R.string.editor_tool_light, "light"),
    COLOR(R.string.editor_tool_colour, "color"),
    DETAIL(R.string.editor_tool_detail, "detail");

    fun changed(recipe: EditRecipe): Boolean = when (this) {
        LIGHT -> ToneField.entries.any { it.light && it.of(recipe.tone) != 0 }
        COLOR -> ToneField.entries.any { !it.light && it.of(recipe.tone) != 0 }
        DETAIL -> DetailField.entries.any { it.of(recipe) != 0 }
    }
}

internal val adjustTool = PhotoTool(EditorTool.ADJUST, Icons.Outlined.Tune, R.string.editor_tool_adjust) { state, model ->
    var part by rememberSaveable { mutableStateOf(AdjustPart.LIGHT) }
    var light by rememberSaveable { mutableStateOf(ToneField.EXPOSURE) }
    var color by rememberSaveable { mutableStateOf(ToneField.SATURATION) }
    var detail by rememberSaveable { mutableStateOf(DetailField.SHARPNESS) }
    object : PhotoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val recipe = state.recipe ?: return
            AdjustPanel(AdjustPart.entries, part, recipe, { part = it }) { shown ->
                when (shown) {
                    AdjustPart.LIGHT -> EditorAdjustPanel(state, true, light, { light = it }, model)
                    AdjustPart.COLOR -> EditorAdjustPanel(state, false, color, { color = it }, model)
                    AdjustPart.DETAIL -> DetailAdjustPanel(recipe, detail, { detail = it }, model)
                }
            }
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

@Composable
internal fun AdjustPanel(parts: List<AdjustPart>, part: AdjustPart, recipe: EditRecipe, onPart: (AdjustPart) -> Unit,
    content: @Composable (AdjustPart) -> Unit) {
    val changed = stringResource(R.string.editor_adjust_changed)
    val shown = part.takeIf { it in parts } ?: parts.first()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SegmentRow(parts.map { each ->
            val name = stringResource(each.label)
            val marked = each.changed(recipe)
            Segment(name, if (marked) changed else "", "editor-adjust-part-${each.tag}") { PartLabel(name, marked) }
        }, parts.indexOf(shown), { onPart(parts[it]) },
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("editor-adjust-parts"), height = 48.dp)
        content(shown)
    }
}

@Composable
private fun PartLabel(name: String, marked: Boolean) {
    Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f, fill = false), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLarge,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
        if (marked) Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}
