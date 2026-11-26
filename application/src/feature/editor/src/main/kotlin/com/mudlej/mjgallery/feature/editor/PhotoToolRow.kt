package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import kotlin.math.roundToInt

@Composable
internal fun PhotoToolRow(tabs: List<ToolTab>, selected: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color.Black)) {
        val least = if (LocalDensity.current.fontScale > LARGE_CELL_FONT) LARGE_TAB_WIDTH else MIN_TAB_WIDTH
        val width = max(maxWidth / tabs.size.coerceAtLeast(1), least)
        val scroll = rememberScrollState()
        val step = with(LocalDensity.current) { width.toPx() }
        val view = with(LocalDensity.current) { maxWidth.toPx() }
        LaunchedEffect(selected, step, view) { scroll.scrollTo((selected * step - (view - step) / 2).roundToInt().coerceAtLeast(0)) }
        Row(Modifier.horizontalScroll(scroll).selectableGroup().testTag("editor-tools")
            .semantics { collectionInfo = CollectionInfo(1, tabs.size) }) {
            tabs.forEachIndexed { index, tab ->
                val chosen = index == selected
                Column(Modifier.width(width).heightIn(min = 60.dp)
                    .selectable(chosen, role = Role.Tab) { onSelect(index) }
                    .semantics { collectionItemInfo = CollectionItemInfo(0, 1, index, 1) }.padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(48.dp, 28.dp).background(if (chosen) scheme.secondaryContainer else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(tab.icon, null, Modifier.size(22.dp), tint = if (chosen) scheme.onSecondaryContainer else scheme.onSurfaceVariant)
                    }
                    Text(tab.label, Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp), textAlign = TextAlign.Center, maxLines = 1,
                        softWrap = false, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
                        color = if (chosen) scheme.onSurface else scheme.onSurfaceVariant)
                }
            }
        }
    }
}

private val MIN_TAB_WIDTH = 48.dp
private val LARGE_TAB_WIDTH = 84.dp
