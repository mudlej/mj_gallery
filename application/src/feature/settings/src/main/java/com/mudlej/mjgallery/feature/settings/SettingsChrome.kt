package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.design.shape

internal val SettingsPagePadding = PaddingValues(
    start = MjSpacing.md,
    top = MjSpacing.xs,
    end = MjSpacing.md,
    bottom = MjSpacing.lg,
)

@Composable
internal fun SettingsHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    collapsed: (() -> Float)? = null,
) {
    MjTopAppBar(
        title = title,
        collapsed = collapsed,
        navigation = onBack?.let { navigateBack ->
            {
                MjTopAppBarIconButton(
                    glyph = MjIconGlyph.BACK,
                    contentDescription = stringResource(R.string.settings_back),
                    onClick = navigateBack,
                )
            }
        },
    )
}

@Composable
internal fun SettingsSectionTitle(text: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLargeEmphasized,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = MjSpacing.xxs,
                top = if (compact) MjSpacing.xs else MjSpacing.lg,
                end = MjSpacing.xxs,
                bottom = MjSpacing.sm,
            )
            .semantics { heading() },
    )
}

@Composable
internal fun SettingsPanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMediumEmphasized,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
internal fun SettingsPanel(
    modifier: Modifier = Modifier,
    position: MjGroupPosition = MjGroupPosition.SINGLE,
    container: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(position.shape())
            .background(container)
            .padding(MjSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        content = content,
    )
}

@Composable
internal fun SettingsRow(
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
    interaction: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainer,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(position.shape())
            .background(container)
            .then(interaction)
            .heightIn(min = 64.dp)
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.md),
    ) {
        leading?.invoke()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
        trailing?.invoke()
    }
}

@Composable
internal fun SettingsRowTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
internal fun SettingsRowSupporting(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsChevron() {
    MjIcon(glyph = MjIconGlyph.CHEVRON_FORWARD, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsProgress(message: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        LoadingIndicator(modifier = Modifier.size(48.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
