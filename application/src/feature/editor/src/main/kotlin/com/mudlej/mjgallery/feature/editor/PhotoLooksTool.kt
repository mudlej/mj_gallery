package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.Look
import com.mudlej.mjgallery.media.edit.LookChoice
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.PixelSize
import java.text.NumberFormat
import kotlin.math.roundToInt

internal val looksTool = PhotoTool(EditorTool("looks"), Icons.Outlined.AutoAwesome, R.string.editor_tool_looks) { state, model ->
    var saved by rememberSaveable { mutableStateOf("") }
    val recent = remember(saved) { recentLooks(saved) }
    val choose = { choice: LookChoice -> saved = savedLooks(listOf(choice) + recent.filter { it.look != choice.look }) }
    object : PhotoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val recipe = state.recipe ?: return
            LooksPanel(recipe, recent, choose, model)
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

internal fun recentLooks(saved: String): List<LookChoice> = saved.split(',').mapNotNull { entry ->
    val parts = entry.split(':')
    val look = parts.firstOrNull()?.let(Looks::byId) ?: return@mapNotNull null
    parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..Looks.FULL }?.let { LookChoice(look, it) }
}

internal fun savedLooks(recent: List<LookChoice>): String = recent.joinToString(",") { "${it.look.id}:${it.strength}" }

@Composable
private fun LooksPanel(recipe: EditRecipe, recent: List<LookChoice>, choose: (LookChoice) -> Unit, model: EditorViewModel) {
    val chosen = remember(recipe.tone, recipe.finish.vignette, recipe.finish.grain, recent) { Looks.match(recipe, recent) }
    val side = with(LocalDensity.current) { THUMBNAIL.roundToPx() }.coerceAtMost(MAX_THUMBNAIL_PX)
    val strip by model.lookThumbnails.strip.collectAsStateWithLifecycle()
    LaunchedEffect(Looks.base(recipe), side) { model.lookThumbnails.request(recipe, side) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val index = Looks.all.indexOf(chosen?.look)
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0))
        LaunchedEffect(index) {
            if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem((index - 1).coerceAtLeast(0))
        }
        LazyRow(Modifier.fillMaxWidth().selectableGroup().testTag("editor-looks"), state = list,
            contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(Looks.all, key = { _, look -> look.id }) { index, look ->
                val gap = index > 0 && look.family != Looks.all[index - 1].family
                LookItem(look, strip?.thumbnails?.getOrNull(index), chosen?.look == look, Modifier.padding(start = if (gap) 8.dp else 0.dp)) {
                    if (chosen?.look == look) return@LookItem
                    choose(LookChoice(look, Looks.FULL))
                    model.change { Looks.apply(it, look, Looks.FULL, ::newGrainSeed) }
                    model.finishChange()
                }
            }
        }
        StrengthRow(chosen, choose, model)
    }
}

@Composable
internal fun LookItem(look: Look, thumbnail: Bitmap?, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(modifier.width(ITEM_WIDTH).clip(shape).selectable(selected, role = Role.RadioButton, onClick = onClick)
        .testTag("editor-look-${look.id}").padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(THUMBNAIL).clip(shape).background(colors.surfaceVariant)
            .border(if (selected) 3.dp else 0.dp, if (selected) colors.primary else colors.surfaceVariant, shape)) {
            if (thumbnail != null) {
                Image(remember(thumbnail) { thumbnail.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (selected) {
                Icon(Icons.Default.Check, null, Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp).background(colors.primary, CircleShape)
                    .padding(2.dp), tint = colors.onPrimary)
            }
        }
        Text(stringResource(look.label), Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp), style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun StrengthRow(chosen: LookChoice?, choose: (LookChoice) -> Unit, model: EditorViewModel) {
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
            model.change { Looks.apply(it, look, strength, ::newGrainSeed) }
        }
        val label = stringResource(R.string.editor_look_strength)
        val shown = ltrIsolated(NumberFormat.getPercentInstance(LocalConfiguration.current.locales[0]).format(chosen.strength / 100.0))
        Text(shown, Modifier.widthIn(min = 56.dp).testTag("editor-look-strength-value"), textAlign = TextAlign.Center, style = numberStyle(),
            maxLines = 1)
        StepButton(Icons.Default.Remove, stringResource(R.string.editor_look_strength_decrease), "editor-look-strength-minus",
            { set(current - 1) }, model::finishChange)
        EditorSlider(chosen.strength.toFloat(), 0f..Looks.FULL.toFloat(), { set(it.roundToInt()) }, model::finishChange,
            Modifier.weight(1f).testTag("editor-look-strength-slider").semantics { contentDescription = label; stateDescription = shown })
        StepButton(Icons.Default.Add, stringResource(R.string.editor_look_strength_increase), "editor-look-strength-plus",
            { set(current + 1) }, model::finishChange)
    }
}

internal val Look.label: Int
    @StringRes get() = LOOK_LABELS.getValue(id)

private val LOOK_LABELS = mapOf(
    "none" to R.string.editor_look_none, "vivid" to R.string.editor_look_vivid, "bright" to R.string.editor_look_bright,
    "soft" to R.string.editor_look_soft, "clear" to R.string.editor_look_clear, "rich" to R.string.editor_look_rich,
    "fresh" to R.string.editor_look_fresh, "warm" to R.string.editor_look_warm, "golden" to R.string.editor_look_golden,
    "sunset" to R.string.editor_look_sunset, "honey" to R.string.editor_look_honey, "autumn" to R.string.editor_look_autumn,
    "cool" to R.string.editor_look_cool, "dusk" to R.string.editor_look_dusk, "frost" to R.string.editor_look_frost,
    "ocean" to R.string.editor_look_ocean, "mint" to R.string.editor_look_mint, "faded" to R.string.editor_look_faded,
    "matte" to R.string.editor_look_matte, "pastel" to R.string.editor_look_pastel, "film" to R.string.editor_look_film,
    "vintage" to R.string.editor_look_vintage, "dramatic" to R.string.editor_look_dramatic, "moody" to R.string.editor_look_moody,
    "bold" to R.string.editor_look_bold, "deep" to R.string.editor_look_deep, "mono" to R.string.editor_look_mono,
    "mono_bold" to R.string.editor_look_mono_bold, "mono_soft" to R.string.editor_look_mono_soft,
    "mono_film" to R.string.editor_look_mono_film, "mono_dark" to R.string.editor_look_mono_dark,
)

private val THUMBNAIL = 56.dp
private val ITEM_WIDTH = 68.dp
private const val MAX_THUMBNAIL_PX = 192
