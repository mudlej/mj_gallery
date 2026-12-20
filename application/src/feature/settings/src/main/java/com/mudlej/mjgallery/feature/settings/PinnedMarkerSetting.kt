package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjCorners
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.mjGlow
import com.mudlej.mjgallery.preferences.PinnedMarker

@Composable
internal fun PinnedMarkerSection(
    title: String,
    marker: PinnedMarker,
    enabled: Boolean,
    onSelect: (PinnedMarker) -> Unit,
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
            text = choiceLabelText(marker),
            style = MaterialTheme.typography.bodyMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm)) {
                    PinnedMarker.entries.forEach { style ->
                        MarkerStyleCard(style, style == marker, enabled, Modifier.weight(1f).fillMaxHeight()) {
                            open = false
                            if (style != marker) onSelect(style)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { open = false }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.settings_cancel))
            }
        },
    )
}

@Composable
private fun MarkerStyleCard(
    style: PinnedMarker,
    selected: Boolean,
    enabled: Boolean,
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
            .testTag("pinned-marker-${style.name}")
            .padding(MjSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        Box(Modifier.padding(MjSpacing.xxs).align(Alignment.CenterHorizontally)) { PinnedTilePreview(style) }
        Text(choiceLabelText(style), style = MaterialTheme.typography.titleSmall,
            color = if (selected) scheme.onSecondaryContainer else scheme.onSurface)
    }
}

@Composable
private fun PinnedTilePreview(style: PinnedMarker) {
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var width by remember { mutableIntStateOf(0) }
    val tileWidth = with(density) { width.toDp() }
    val tile = RoundedCornerShape(minOf(MjCorners.cover, tileWidth * 0.2f))
    val nameStyle = if (tileWidth >= 96.dp) MaterialTheme.typography.titleSmallEmphasized
        else MaterialTheme.typography.labelMediumEmphasized
    val inset = if (tileWidth >= 96.dp) 10.dp else 6.dp
    val glow = if (style == PinnedMarker.GLOW) Modifier.mjGlow(tile, scheme.primary, fullSize = tileWidth) else Modifier
    var captionHeight by remember { mutableIntStateOf(0) }
    Box(
        Modifier.sizeIn(maxWidth = PreviewSize, maxHeight = PreviewSize).aspectRatio(1f)
            .onSizeChanged { width = it.width }.then(glow).clip(tile)
            .background(Brush.linearGradient(listOf(scheme.primary, scheme.tertiary)))
            .drawWithCache {
                val solidTop = (size.height - captionHeight).coerceIn(0f, size.height)
                val scrimTop = (solidTop - SCRIM_FADE.toPx()).coerceAtLeast(0f)
                val scrim = Brush.verticalGradient(listOf(Color.Transparent, SCRIM), startY = scrimTop, endY = solidTop)
                onDrawBehind { drawRect(scrim, Offset(0f, scrimTop), Size(size.width, size.height - scrimTop)) }
            },
        contentAlignment = Alignment.BottomStart,
    ) {
        val glyph = with(density) { nameStyle.fontSize.toDp() } * 0.9f
        Row(
            Modifier.onSizeChanged { captionHeight = it.height }.padding(start = inset, end = inset, bottom = inset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.settings_pinned_marker_preview_album), Modifier.weight(1f, fill = false),
                style = nameStyle, color = MjMediaOverlay.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (style == PinnedMarker.PIN) {
                Icon(Icons.Rounded.PushPin, null, Modifier.size(glyph), tint = MjMediaOverlay.content)
            }
        }
    }
}

private val PreviewSize = 96.dp
private val SCRIM = Color.Black.copy(alpha = 0.62f)
private val SCRIM_FADE = 24.dp
