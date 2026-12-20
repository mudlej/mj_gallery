package com.mudlej.mjgallery.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class MjGroupPosition { SINGLE, FIRST, MIDDLE, LAST }

fun mjGroupPosition(index: Int, count: Int): MjGroupPosition = mjGroupPosition(index > 0, index < count - 1)

fun mjGroupPosition(joinsPrevious: Boolean, joinsNext: Boolean): MjGroupPosition = when {
    joinsPrevious && joinsNext -> MjGroupPosition.MIDDLE
    joinsPrevious -> MjGroupPosition.LAST
    joinsNext -> MjGroupPosition.FIRST
    else -> MjGroupPosition.SINGLE
}

internal val GroupOuter = 28.dp
internal val GroupInner = 8.dp

fun MjGroupPosition.shape(): Shape = when (this) {
    MjGroupPosition.SINGLE -> RoundedCornerShape(GroupOuter)
    MjGroupPosition.FIRST -> RoundedCornerShape(GroupOuter, GroupOuter, GroupInner, GroupInner)
    MjGroupPosition.MIDDLE -> RoundedCornerShape(GroupInner)
    MjGroupPosition.LAST -> RoundedCornerShape(GroupInner, GroupInner, GroupOuter, GroupOuter)
}

val MjGroupRowGap = 3.dp

@Composable
fun MjShapeIcon(
    icon: ImageVector,
    shape: MjShape,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
) {
    Box(modifier.size(size).background(container, shape.asShape()), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(iconSize), tint = content)
    }
}

@Composable
fun MjGroupedRow(
    title: String,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainer,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(position.shape())
            .background(container)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            if (supporting != null) Text(
                supporting,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing?.invoke()
    }
}

@Composable
fun MjConnectedChoice(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        labels.forEachIndexed { index, label ->
            ToggleButton(
                checked = index == selected,
                onCheckedChange = { if (it) onSelect(index) },
                enabled = enabled,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = MjSizes.minimumTouchTarget).semantics { role = Role.RadioButton },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    labels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(label, maxLines = 2, softWrap = true, textAlign = TextAlign.Center,
                    autoSize = TextAutoSize.StepBased(minFontSize = 11.sp, maxFontSize = MaterialTheme.typography.labelLarge.fontSize))
            }
        }
    }
}

@Composable
fun MjFloatingToolbar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val light = colors.surface.luminance() > 0.5f
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurfaceVariant,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = if (light) 0.45f else 0.3f)),
        shadowElevation = 3.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
fun MjToolbarAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
) {
    MjTooltip(label) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            enabled = enabled,
            modifier = modifier.size(MjSizes.minimumTouchTarget),
            colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
        ) {
            Icon(icon, contentDescription = label)
        }
    }
}

@Composable
fun MjSelectionBadge(selected: Boolean, modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val progress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "selection",
    )
    val fill = MaterialTheme.colorScheme.primary
    val ring = MaterialTheme.colorScheme.surface
    Box(
        modifier.size(size).clearAndSetSemantics {}
            .graphicsLayer {
                val scale = 0.85f + 0.15f * progress
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (selected) Modifier.mjMorphBackground(MjShape.CIRCLE, MjShape.COOKIE9, { progress }, { fill })
                else Modifier.background(ring.copy(alpha = 0.72f), CircleShape)
                    .border(1.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), CircleShape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(
            Icons.Rounded.Check,
            contentDescription = null,
            modifier = Modifier.size(size * 0.62f),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
fun MjOverlayPill(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier.background(MjMediaOverlay.container, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = MjMediaOverlay.content)
        Text(
            text,
            style = MaterialTheme.typography.labelMediumEmphasized,
            color = MjMediaOverlay.content,
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(
                minFontSize = 11.sp,
                maxFontSize = MaterialTheme.typography.labelMediumEmphasized.fontSize,
            ),
        )
    }
}

@Composable
fun MjSectionHeader(title: String, modifier: Modifier = Modifier, trailing: String? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { contentDescription = title },
        )
        if (trailing != null) Text(
            trailing,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
