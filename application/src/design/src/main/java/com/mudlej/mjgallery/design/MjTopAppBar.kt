package com.mudlej.mjgallery.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

enum class MjIconGlyph {
    BACK,
    SEARCH,
    GRID,
    LIST,
    SORT,
    FAVORITE,
    SETTINGS,
    CHEVRON_FORWARD,
}

@Composable
fun MjTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    navigation: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = MjSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                navigation?.invoke()
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = MjSpacing.xs)
                        .semantics { heading() },
                )
                actions()
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
fun MjTopAppBarIconButton(
    glyph: MjIconGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    val container = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val content = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(MjSizes.minimumTouchTarget)
            .semantics { this.contentDescription = contentDescription }
            .clip(CircleShape)
            .background(container),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = content,
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        ),
    ) {
        MjIcon(
            glyph = glyph,
            color = if (enabled) content else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        )
    }
}

@Composable
fun MjIcon(
    glyph: MjIconGlyph,
    color: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val direction = LocalLayoutDirection.current
    val semantics = if (contentDescription == null) {
        Modifier.clearAndSetSemantics { }
    } else {
        Modifier.clearAndSetSemantics { this.contentDescription = contentDescription }
    }
    Canvas(modifier = modifier.size(MjSizes.icon).then(semantics)) {
        val stroke = size.minDimension / 11f
        val line = Stroke(width = stroke, cap = StrokeCap.Round)
        when (glyph) {
            MjIconGlyph.BACK -> {
                val start = if (direction == LayoutDirection.Ltr) size.width * 0.24f else size.width * 0.76f
                val end = if (direction == LayoutDirection.Ltr) size.width * 0.76f else size.width * 0.24f
                drawLine(color, Offset(start, size.height * 0.5f), Offset(end, size.height * 0.5f), stroke, StrokeCap.Round)
                drawLine(color, Offset(start, size.height * 0.5f), Offset(size.width * 0.48f, size.height * 0.24f), stroke, StrokeCap.Round)
                drawLine(color, Offset(start, size.height * 0.5f), Offset(size.width * 0.48f, size.height * 0.76f), stroke, StrokeCap.Round)
            }
            MjIconGlyph.SEARCH -> {
                drawCircle(color, radius = size.minDimension * 0.27f, center = Offset(size.width * 0.43f, size.height * 0.43f), style = line)
                drawLine(color, Offset(size.width * 0.63f, size.height * 0.63f), Offset(size.width * 0.82f, size.height * 0.82f), stroke, StrokeCap.Round)
            }
            MjIconGlyph.GRID -> {
                val cell = size.minDimension * 0.27f
                val positions = listOf(0.16f to 0.16f, 0.57f to 0.16f, 0.16f to 0.57f, 0.57f to 0.57f)
                positions.forEach { (x, y) ->
                    drawRect(color, Offset(size.width * x, size.height * y), Size(cell, cell), style = line)
                }
            }
            MjIconGlyph.LIST -> {
                listOf(0.28f, 0.5f, 0.72f).forEach { y ->
                    drawCircle(color, radius = stroke * 0.7f, center = Offset(size.width * 0.18f, size.height * y))
                    drawLine(color, Offset(size.width * 0.34f, size.height * y), Offset(size.width * 0.82f, size.height * y), stroke, StrokeCap.Round)
                }
            }
            MjIconGlyph.SORT -> {
                listOf(0.28f to 0.72f, 0.5f to 0.54f, 0.72f to 0.36f).forEach { (y, length) ->
                    val start = if (direction == LayoutDirection.Ltr) 0.18f else 0.82f - length + 0.18f
                    drawLine(
                        color,
                        Offset(size.width * start, size.height * y),
                        Offset(size.width * (start + length), size.height * y),
                        stroke,
                        StrokeCap.Round,
                    )
                }
            }
            MjIconGlyph.FAVORITE -> {
                val heart = Path().apply {
                    moveTo(size.width * 0.5f, size.height * 0.82f)
                    cubicTo(size.width * 0.14f, size.height * 0.60f, size.width * 0.12f, size.height * 0.30f, size.width * 0.31f, size.height * 0.24f)
                    cubicTo(size.width * 0.43f, size.height * 0.20f, size.width * 0.49f, size.height * 0.29f, size.width * 0.5f, size.height * 0.36f)
                    cubicTo(size.width * 0.51f, size.height * 0.29f, size.width * 0.57f, size.height * 0.20f, size.width * 0.69f, size.height * 0.24f)
                    cubicTo(size.width * 0.88f, size.height * 0.30f, size.width * 0.86f, size.height * 0.60f, size.width * 0.5f, size.height * 0.82f)
                    close()
                }
                drawPath(heart, color, style = line)
            }
            MjIconGlyph.SETTINGS -> {
                listOf(0.28f, 0.5f, 0.72f).forEachIndexed { index, y ->
                    drawLine(color, Offset(size.width * 0.16f, size.height * y), Offset(size.width * 0.84f, size.height * y), stroke, StrokeCap.Round)
                    val knob = listOf(0.36f, 0.67f, 0.46f)[index]
                    drawCircle(color, radius = stroke * 1.35f, center = Offset(size.width * knob, size.height * y))
                }
            }
            MjIconGlyph.CHEVRON_FORWARD -> {
                val start = if (direction == LayoutDirection.Ltr) 0.40f else 0.60f
                val end = if (direction == LayoutDirection.Ltr) 0.62f else 0.38f
                drawLine(color, Offset(size.width * start, size.height * 0.28f), Offset(size.width * end, size.height * 0.5f), stroke, StrokeCap.Round)
                drawLine(color, Offset(size.width * end, size.height * 0.5f), Offset(size.width * start, size.height * 0.72f), stroke, StrokeCap.Round)
            }
        }
    }
}
