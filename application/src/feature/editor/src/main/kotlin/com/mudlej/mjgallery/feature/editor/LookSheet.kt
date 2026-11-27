package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudlej.mjgallery.design.MjModalSheet
import com.mudlej.mjgallery.media.edit.Look
import com.mudlej.mjgallery.media.edit.LookFamily
import com.mudlej.mjgallery.media.edit.Looks
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

internal fun shownLooks(chosen: Look?): List<Look> {
    val few = FEW_LOOKS.mapNotNull(Looks::byId)
    return if (chosen == null || chosen in few) few else few.dropLast(1) + chosen
}

@Composable
internal fun LookChoices(chosen: Look?, thumbnails: List<Bitmap?>?, columns: MutableIntState, onChoose: (Look) -> Unit,
    onPeek: (Look?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup().testTag("editor-looks")) {
        shownLooks(chosen).forEach { look ->
            LookCell(stringResource(look.label), "editor-look-${look.id}", chosen == look, { if (chosen != look) onChoose(look) }) {
                thumbnails?.getOrNull(Looks.all.indexOf(look))?.let { LookPicture(it) }
            }
        }
        LookCell(stringResource(R.string.editor_look_more), "editor-look-more", null, { open = true }) {
            Icon(Icons.Outlined.GridView, null, Modifier.align(Alignment.Center))
        }
    }
    if (open) LookSheet(chosen, thumbnails, columns.intValue, { columns.intValue = it }, { open = false; if (chosen != it) onChoose(it) }, onPeek) { open = false }
}

@Composable
private fun RowScope.LookCell(label: String, tag: String, selected: Boolean?, onClick: () -> Unit, picture: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val chosen = selected == true
    val press = if (selected == null) Modifier.clickable(role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
    Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).then(press).testTag(tag).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 72.dp).fillMaxWidth().aspectRatio(1f).clip(shape).background(colors.surfaceContainerHigh)
            .border(if (chosen) 3.dp else 0.dp, if (chosen) colors.primary else Color.Transparent, shape), content = picture)
        Text(label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium,
            color = if (chosen) colors.primary else colors.onSurface, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelMedium.fontSize))
    }
}

@Composable
private fun LookPicture(bitmap: Bitmap) {
    if (!bitmap.isRecycled) Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LookSheet(chosen: Look?, thumbnails: List<Bitmap?>?, columns: Int, onColumns: (Int) -> Unit, onChoose: (Look) -> Unit,
    onPeek: (Look?) -> Unit, onDismiss: () -> Unit) {
    var peeking by remember { mutableStateOf(false) }
    val peek by rememberUpdatedState(onPeek)
    DisposableEffect(Unit) { onDispose { if (peeking) peek(null) } }
    MjModalSheet(onDismiss, Modifier.alpha(if (peeking) 0f else 1f).testTag("editor-look-sheet"),
        scrimColor = if (peeking) Color.Transparent else BottomSheetDefaults.ScrimColor) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.editor_tool_looks), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            val numbers = integerFormat()
            SegmentRow(COLUMN_CHOICES.map { count ->
                Segment(pluralStringResource(R.plurals.editor_look_columns, count, numbers.format(count)), "", "editor-look-columns-$count") {
                    Text(numbers.format(count), style = numberStyle())
                }
            }, COLUMN_CHOICES.indexOf(columns), { onColumns(COLUMN_CHOICES[it]) }, Modifier.width(48.dp * COLUMN_CHOICES.size).height(48.dp).testTag("editor-look-columns"))
        }
        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxWidth().testTag("editor-look-grid"),
            contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Looks.all.forEachIndexed { position, look ->
                val title = LOOK_FAMILIES[look.family]
                if (title != null && Looks.all.getOrNull(position - 1)?.family != look.family) {
                    item(key = "family-${look.family.name}", span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(title), Modifier.padding(top = 8.dp, start = 4.dp), style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item(key = look.id) {
                    LookTile(look, thumbnails?.getOrNull(position), chosen == look, { onChoose(look) }) { held ->
                        peeking = held
                        peek(look.takeIf { held })
                    }
                }
            }
        }
    }
}

@Composable
private fun LookTile(look: Look, thumbnail: Bitmap?, selected: Boolean, onChoose: () -> Unit, onHold: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val interactions = remember { MutableInteractionSource() }
    val press = remember { TilePress() }
    val hold by rememberUpdatedState(onHold)
    val timeout = LocalViewConfiguration.current.longPressTimeoutMillis
    LaunchedEffect(interactions, timeout) {
        interactions.interactions.filterIsInstance<PressInteraction>().collectLatest { event ->
            when (event) {
                is PressInteraction.Press -> {
                    press.pressed = true
                    press.swallow = false
                    delay(timeout)
                    if (press.pressed) press.show(hold)
                }
                is PressInteraction.Release -> press.end(hold)
                is PressInteraction.Cancel -> {
                    press.end(hold)
                    press.swallow = false
                }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { press.end(hold) } }
    Column(Modifier.clip(shape).clickable(interactions, LocalIndication.current, role = Role.Button) {
        press.pressed = false
        if (press.swallow) press.swallow = false else onChoose()
    }.semantics { this.selected = selected }.testTag("editor-look-all-${look.id}"), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(colors.surfaceContainerHigh)
            .border(if (selected) 3.dp else 0.dp, if (selected) colors.primary else Color.Transparent, shape)) {
            if (thumbnail != null) LookPicture(thumbnail)
            if (selected) {
                Icon(Icons.Default.Check, null, Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).background(colors.primary, CircleShape)
                    .padding(3.dp), tint = colors.onPrimary)
            }
        }
        Text(stringResource(look.label), Modifier.padding(vertical = 4.dp, horizontal = 2.dp), style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.primary else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

private class TilePress {
    var pressed = false
    var swallow = false
    private var showing = false

    fun show(hold: (Boolean) -> Unit) {
        showing = true
        swallow = true
        hold(true)
    }

    fun end(hold: (Boolean) -> Unit) {
        pressed = false
        if (showing) {
            showing = false
            hold(false)
        }
    }
}

private val LOOK_FAMILIES = mapOf(LookFamily.WARM to R.string.editor_look_family_warm,
    LookFamily.COOL to R.string.editor_look_family_cool, LookFamily.FADED to R.string.editor_look_family_faded,
    LookFamily.DRAMATIC to R.string.editor_look_family_dramatic, LookFamily.MONO to R.string.editor_look_family_mono)

private val FEW_LOOKS = listOf("none", "vivid", "warm", "cool", "mono")
private val COLUMN_CHOICES = listOf(2, 3, 4, 5)
internal const val LOOK_COLUMNS = 3
internal const val LOOK_THUMBNAIL_PX = 360
