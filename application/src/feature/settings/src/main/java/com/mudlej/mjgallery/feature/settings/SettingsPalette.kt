package com.mudlej.mjgallery.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.mjMorphBackground
import com.mudlej.mjgallery.preferences.AppPalette

private val SwatchSize = 48.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteChoiceSection(
    title: String,
    choices: List<AppPalette>,
    selected: AppPalette?,
    enabled: Boolean,
    label: @Composable (AppPalette) -> String,
    onSelect: (AppPalette) -> Unit,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
) {
    SettingsPanel(modifier = modifier, position = position) {
        SettingsPanelTitle(title)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columnCount = paletteColumnCount(maxWidth.value)
            val gap = MjSpacing.xxs
            val optionWidth = (maxWidth - gap * columnCount) / columnCount
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                maxItemsInEachRow = columnCount,
                horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                choices.forEach { choice ->
                    PaletteOption(
                        palette = choice,
                        label = label(choice),
                        selected = choice == selected,
                        enabled = enabled,
                        onSelect = { if (choice != selected) onSelect(choice) },
                        modifier = Modifier.width(optionWidth),
                    )
                }
            }
        }
    }
}

@Composable
private fun PaletteOption(
    palette: AppPalette,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val labelLineHeightDp = with(LocalDensity.current) {
        MaterialTheme.typography.labelLarge.lineHeight.toDp()
    }
    Column(
        modifier = modifier
            .heightIn(min = SwatchSize + MjSpacing.xl + labelLineHeightDp * 2)
            .clip(MaterialTheme.shapes.large)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = 2.dp, vertical = MjSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs, Alignment.CenterVertically),
    ) {
        PaletteSwatch(palette, selected)
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            autoSize = TextAutoSize.StepBased(
                minFontSize = 11.sp,
                maxFontSize = MaterialTheme.typography.labelLarge.fontSize,
                stepSize = 1.sp,
            ),
        )
    }
}

internal fun paletteColumnCount(availableWidthDp: Float): Int = when {
    availableWidthDp >= 720f -> 6
    availableWidthDp >= 480f -> 5
    availableWidthDp >= 280f -> 4
    else -> 3
}

@Composable
private fun PaletteSwatch(palette: AppPalette, selected: Boolean) {
    val progress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "palette",
    )
    val scheme = MaterialTheme.colorScheme
    val seed = palettePreviewArgb(palette)?.let(::Color)
    val restFill = seed ?: scheme.primaryContainer
    val chosenFill = seed ?: scheme.primary
    val markTint = if (seed == null) scheme.onPrimary else Color.White
    Box(
        modifier = Modifier
            .size(SwatchSize)
            .graphicsLayer {
                scaleX = 1f + 0.12f * progress
                scaleY = 1f + 0.12f * progress
            }
            .mjMorphBackground(
                from = MjShape.CIRCLE,
                to = MjShape.COOKIE9,
                progress = { progress },
                color = { lerp(restFill, chosenFill, progress.coerceIn(0f, 1f)) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (seed == null) {
            Icon(
                imageVector = Icons.Rounded.Palette,
                contentDescription = null,
                tint = scheme.onPrimaryContainer,
                modifier = Modifier
                    .size(26.dp)
                    .graphicsLayer { alpha = 1f - progress.coerceIn(0f, 1f) },
            )
        }
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            tint = markTint,
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer {
                    val shown = progress.coerceIn(0f, 1f)
                    alpha = shown
                    scaleX = 0.5f + 0.4f * progress
                    scaleY = 0.5f + 0.4f * progress
                },
        )
    }
}

internal fun palettePreviewArgb(palette: AppPalette): Long? = when (palette) {
    AppPalette.DYNAMIC -> null
    AppPalette.VIOLET -> 0xFF6935D9
    AppPalette.INDIGO -> 0xFF2647E5
    AppPalette.BLUE -> 0xFF0058BA
    AppPalette.OCEAN -> 0xFF006571
    AppPalette.TEAL -> 0xFF00675C
    AppPalette.FOREST -> 0xFF2A7300
    AppPalette.LIME -> 0xFF5D6B00
    AppPalette.AMBER -> 0xFF7A5500
    AppPalette.ORANGE -> 0xFF8C4A00
    AppPalette.RED -> 0xFFAE271E
    AppPalette.ROSE -> 0xFFAD1C60
}
