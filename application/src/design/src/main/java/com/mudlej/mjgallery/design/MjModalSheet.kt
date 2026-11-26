package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch

val LocalMjSheetHost = staticCompositionLocalOf<@Composable (onBack: () -> Unit, content: @Composable () -> Unit) -> Unit> {
    { _, content -> content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjModalSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    state: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalMjSheetHost.current
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        host({ scope.launch { state.hide() }.invokeOnCompletion { onDismiss() } }) { content() }
    }
}
