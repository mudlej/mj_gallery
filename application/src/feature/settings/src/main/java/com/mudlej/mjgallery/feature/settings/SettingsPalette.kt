package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.preferences.AppPalette

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaletteChoiceSection(
    title: String,
    choices: List<AppPalette>,
    selected: AppPalette?,
    enabled: Boolean,
    label: @Composable (AppPalette) -> String,
    onSelect: (AppPalette) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columnCount = paletteColumnCount(maxWidth.value)
                val gap = MjSpacing.xs
                val optionWidth = (maxWidth - gap * columnCount) / columnCount
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    maxItemsInEachRow = columnCount,
                    horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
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
    Column(
        modifier = modifier
            .heightIn(min = MjSizes.minimumTouchTarget + MjSpacing.md)
            .clip(MaterialTheme.shapes.medium)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = MjSpacing.xxs, vertical = MjSpacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            PaletteSwatch(palette)
            if (selected) {
                Surface(
                    modifier = Modifier
                        .size(16.dp)
                        .align(Alignment.TopEnd),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(2.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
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
private fun PaletteSwatch(palette: AppPalette) {
    if (palette == AppPalette.DYNAMIC) {
        Icon(
            imageVector = Icons.Outlined.Palette,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp),
        )
        return
    }
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(
                color = Color(requireNotNull(palettePreviewArgb(palette))),
                shape = CircleShape,
            ),
    )
}

internal fun palettePreviewArgb(palette: AppPalette): Long? = when (palette) {
    AppPalette.DYNAMIC -> null
    AppPalette.VIOLET -> 0xFF6750A4
    AppPalette.INDIGO -> 0xFF3F51B5
    AppPalette.BLUE -> 0xFF1A73E8
    AppPalette.OCEAN -> 0xFF006874
    AppPalette.TEAL -> 0xFF006B5F
    AppPalette.FOREST -> 0xFF386A20
    AppPalette.LIME -> 0xFF586500
    AppPalette.AMBER -> 0xFF7D5700
    AppPalette.ORANGE -> 0xFF8C4A00
    AppPalette.RED -> 0xFFB3261E
    AppPalette.ROSE -> 0xFF984061
}
