package com.mudlej.mjgallery.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

data class MjOverflowItem(
    val label: String,
    val enabled: Boolean = true,
    val icon: ImageVector? = null,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
) {
    constructor(label: String, enabled: Boolean, onClick: () -> Unit) : this(label, enabled, null, false, onClick)
}

@Composable
fun MjOverflowMenu(items: List<MjOverflowItem>, modifier: Modifier = Modifier, inTopAppBar: Boolean = false) {
    if (items.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        val label = stringResource(R.string.design_more_options)
        MjTooltip(label) {
            if (inTopAppBar) FilledTonalIconButton(
                onClick = { expanded = true },
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.padding(horizontal = 2.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) { Icon(Icons.Rounded.MoreVert, label) }
            else IconButton(onClick = { expanded = true }, shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                Icon(Icons.Rounded.MoreVert, label)
            }
        }
    }
    if (expanded) MjActionSheet(items) { expanded = false }
}

@Composable
fun MjAnchoredMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    items: List<MjOverflowItem>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier) { content() }
    if (expanded && items.isNotEmpty()) MjActionSheet(items, onDismiss)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MjActionSheet(items: List<MjOverflowItem>, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var dismissed by remember { mutableStateOf(false) }
    MjModalSheet({ if (!dismissed) onDismiss() }, state = state) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
        ) {
            items.forEachIndexed { index, item ->
                val tint = if (item.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                val alpha = if (item.enabled) 1f else 0.38f
                Row(
                    Modifier.fillMaxWidth()
                        .clip(mjGroupPosition(index, items.size).shape())
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable(enabled = item.enabled, role = Role.Button) {
                            if (dismissed) return@clickable
                            dismissed = true
                            scope.launch { state.hide() }.invokeOnCompletion { onDismiss() }
                            item.onClick()
                        }
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    if (item.icon != null) Icon(item.icon, contentDescription = null, modifier = Modifier.size(24.dp),
                        tint = (if (item.destructive) tint else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = alpha))
                    Text(item.label, style = MaterialTheme.typography.titleMedium, color = tint.copy(alpha = alpha))
                }
            }
        }
    }
}
