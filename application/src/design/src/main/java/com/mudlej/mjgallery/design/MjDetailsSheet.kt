package com.mudlej.mjgallery.design

import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

fun ltrIsolated(text: String): String = "${Char(0x2066)}$text${Char(0x2069)}"

fun ltrSegmentsIsolated(path: String): String =
    ltrIsolated(path.split('/').joinToString("/") { if (it.isEmpty()) it else "${Char(0x2068)}$it${Char(0x2069)}" })

fun sensitiveClip(label: String, text: String): ClipData = ClipData.newPlainText(label, text).apply {
    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}

fun withoutBidiControls(text: String): String = text.filterNot {
    it.code == 0x061C || it.code in 0x200E..0x200F || it.code in 0x202A..0x202E || it.code in 0x2066..0x2069
}

data class MjDetail(val label: String, val value: String?, val ltr: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjDetailsSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).semantics { heading() })
            content()
        }
    }
}

@Composable
fun MjDetailsSection(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(title, style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).semantics { heading() })
        content()
    }
}

@Composable
fun MjDetailsSection(title: String, rows: List<MjDetail>, modifier: Modifier = Modifier) {
    val shown = rows.filter { !it.value.isNullOrBlank() }
    if (shown.isEmpty()) return
    MjDetailsSection(title, modifier) {
        shown.forEach { MjDetailsRow(it.label, it.value, ltr = it.ltr) }
    }
}

@Composable
fun MjDetailsRow(label: String, value: String?, modifier: Modifier = Modifier, ltr: Boolean = false) {
    if (value.isNullOrBlank()) return
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val copyLabel = stringResource(R.string.design_copy)
    val copiedLabel = stringResource(R.string.design_copied)
    val copy = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            clipboard.setClipEntry(ClipEntry(sensitiveClip(label, withoutBidiControls(value))))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, copiedLabel, Toast.LENGTH_SHORT).show()
        }
        Unit
    }
    Column(modifier.fillMaxWidth().heightIn(min = 48.dp)
        .pointerInput(value) { detectTapGestures(onLongPress = { copy() }) }
        .semantics(mergeDescendants = true) {
            customActions = listOf(CustomAccessibilityAction(copyLabel) { copy(); true })
        }
        .padding(horizontal = 24.dp, vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (ltr) ltrSegmentsIsolated(value) else value, style = MaterialTheme.typography.bodyLarge)
    }
}
