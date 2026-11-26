package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.LookChoice
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.ToneColor
import java.text.NumberFormat
import kotlin.math.roundToInt

internal val VideoEditorTool.Companion.LOOKS get() = VideoEditorTool("looks")

internal val videoLooksTool = VideoTool(VideoEditorTool.LOOKS, Icons.Outlined.AutoAwesome, R.string.editor_tool_looks) { state, model ->
    var saved by rememberSaveable { mutableStateOf("") }
    val recent = remember(saved) { recentLooks(saved) }
    val choose = { choice: LookChoice -> saved = savedLooks(listOf(choice) + recent.filter { it.look != choice.look }) }
    object : VideoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val tone = state.recipe?.tone ?: return
            VideoLooksPanel(tone, recent, choose, model)
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

@Composable
private fun VideoLooksPanel(tone: ToneColor, recent: List<LookChoice>, choose: (LookChoice) -> Unit, model: VideoEditorViewModel) {
    val chosen = remember(tone, recent) { Looks.match(tone, recent) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val index = Looks.all.indexOf(chosen?.look)
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0))
        LaunchedEffect(index) {
            if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem((index - 1).coerceAtLeast(0))
        }
        LazyRow(Modifier.fillMaxWidth().selectableGroup().testTag("editor-looks"), state = list,
            contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(Looks.all, key = { _, look -> look.id }) { position, look ->
                val gap = position > 0 && look.family != Looks.all[position - 1].family
                LookItem(look, null, chosen?.look == look, Modifier.padding(start = if (gap) 8.dp else 0.dp)) {
                    if (chosen?.look == look) return@LookItem
                    choose(LookChoice(look, Looks.FULL))
                    model.setWholeTone(look.tone(Looks.FULL))
                    model.commitTone()
                }
            }
        }
        VideoStrengthRow(chosen, choose, model)
    }
}

@Composable
private fun VideoStrengthRow(chosen: LookChoice?, choose: (LookChoice) -> Unit, model: VideoEditorViewModel) {
    val look = chosen?.look?.takeIf { it != Looks.NONE }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (look == null) {
            Text(stringResource(R.string.editor_look_strength_hint), Modifier.fillMaxWidth().testTag("editor-look-strength-hint"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            return@Row
        }
        val current by rememberUpdatedState(chosen.strength)
        val set = { value: Int ->
            val strength = value.coerceIn(0, Looks.FULL)
            choose(LookChoice(look, strength))
            model.setWholeTone(look.tone(strength))
        }
        val label = stringResource(R.string.editor_look_strength)
        val shown = ltrIsolated(NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(chosen.strength / 100.0))
        Text(shown, Modifier.widthIn(min = 56.dp).testTag("editor-look-strength-value"), textAlign = TextAlign.Center, style = numberStyle(),
            maxLines = 1)
        StepButton(Icons.Default.Remove, stringResource(R.string.editor_look_strength_decrease), "editor-look-strength-minus",
            { set(current - 1) }, model::commitTone)
        EditorSlider(chosen.strength.toFloat(), 0f..Looks.FULL.toFloat(), { set(it.roundToInt()) }, model::commitTone,
            Modifier.weight(1f).testTag("editor-look-strength-slider").semantics { contentDescription = label; stateDescription = shown })
        StepButton(Icons.Default.Add, stringResource(R.string.editor_look_strength_increase), "editor-look-strength-plus",
            { set(current + 1) }, model::commitTone)
    }
}
