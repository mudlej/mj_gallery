package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.LeadingIconTab
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max

@Composable
internal fun PhotoToolRow(tabs: List<ToolTab>, selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val share = max(maxWidth / tabs.size.coerceAtLeast(1), MIN_TAB_WIDTH)
        PrimaryScrollableTabRow(selectedTabIndex = selected, containerColor = Color.Black, edgePadding = 0.dp, divider = {},
            minTabWidth = share,
            modifier = Modifier.fillMaxWidth().testTag("editor-tools").semantics { collectionInfo = CollectionInfo(1, tabs.size) }) {
            val stacked = LocalDensity.current.fontScale > STACKED_TABS_FONT
            tabs.forEachIndexed { index, tab ->
                val text: @Composable () -> Unit = { Text(tab.label, textAlign = TextAlign.Center, maxLines = 1, softWrap = false) }
                val icon: @Composable () -> Unit = { Icon(tab.icon, null) }
                val active = MaterialTheme.colorScheme.primary
                val idle = MaterialTheme.colorScheme.onSurfaceVariant
                val described = Modifier.semantics { collectionItemInfo = CollectionItemInfo(0, 1, index, 1) }
                if (stacked) Tab(selected = index == selected, onClick = { onSelect(index) }, modifier = described,
                    selectedContentColor = active, unselectedContentColor = idle, text = text, icon = icon)
                else LeadingIconTab(selected = index == selected, onClick = { onSelect(index) }, modifier = described,
                    selectedContentColor = active, unselectedContentColor = idle, text = text, icon = icon)
            }
        }
    }
}

private val MIN_TAB_WIDTH = 90.dp
private const val STACKED_TABS_FONT = 1.3f
