package com.mudlej.mjgallery.design

import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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

internal fun detailDisplayText(value: String, ltr: Boolean): String {
    if (ltr) return ltrSegmentsIsolated(withoutBidiControls(value))
    val closing = when (value.firstOrNull()?.code) {
        0x202A, 0x202B -> 0x202C
        0x2066, 0x2067, 0x2068 -> 0x2069
        else -> null
    }
    if (closing != null && value.length >= 2 && value.last().code == closing) {
        val inner = withoutBidiControls(value.substring(1, value.length - 1))
        return "${value.first()}$inner${value.last()}"
    }
    return withoutBidiControls(value)
}

internal fun detailCopyText(value: String): String = withoutBidiControls(value)

data class MjDetail(val label: String, val value: String?, val ltr: Boolean = false)

private val DetailsCopyKeys = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter)

private val DetailsMargin = 16.dp
private val DetailsOuter = 28.dp
private val DetailsInner = 8.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjDetailsSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    MjModalSheet(onDismiss, modifier) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 4.dp).semantics { heading() })
            content()
        }
    }
}

@Composable
fun MjDetailsSection(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(MjGroupRowGap)) {
        Row(Modifier.padding(horizontal = 24.dp).padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() })
        }
        content()
    }
}

@Composable
fun MjDetailsSection(title: String, rows: List<MjDetail>, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val shown = rows.filter { !it.value.isNullOrBlank() }
    if (shown.isEmpty()) return
    val lines = detailLines(shown, pairs = LocalDensity.current.fontScale <= 1.3f)
    MjDetailsSection(title, modifier, icon) {
        lines.forEachIndexed { line, cells ->
            Row(Modifier.padding(horizontal = DetailsMargin).fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(MjGroupRowGap)) {
                cells.forEachIndexed { index, cell ->
                    val top = line == 0
                    val bottom = line == lines.lastIndex
                    val start = index == 0
                    val end = index == cells.lastIndex
                    DetailsCell(cell.label, cell.value.orEmpty(), cell.ltr, RoundedCornerShape(
                        topStart = if (top && start) DetailsOuter else DetailsInner,
                        topEnd = if (top && end) DetailsOuter else DetailsInner,
                        bottomEnd = if (bottom && end) DetailsOuter else DetailsInner,
                        bottomStart = if (bottom && start) DetailsOuter else DetailsInner,
                    ), Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

private fun MjDetail.short(): Boolean = label.length <= 16 && withoutBidiControls(value.orEmpty()).length <= 16

internal fun detailLines(rows: List<MjDetail>, pairs: Boolean): List<List<MjDetail>> = buildList {
    var index = 0
    while (index < rows.size) {
        val pair = pairs && index + 1 < rows.size && rows[index].short() && rows[index + 1].short()
        add(if (pair) listOf(rows[index], rows[index + 1]) else listOf(rows[index]))
        index += if (pair) 2 else 1
    }
}

@Composable
fun MjDetailsRow(
    label: String,
    value: String?,
    modifier: Modifier = Modifier,
    ltr: Boolean = false,
    position: MjGroupPosition = MjGroupPosition.SINGLE,
) {
    if (value.isNullOrBlank()) return
    DetailsCell(label, value, ltr, position.shape(), modifier.padding(horizontal = DetailsMargin).fillMaxWidth())
}

@Composable
private fun DetailsCell(label: String, value: String, ltr: Boolean, shape: Shape, modifier: Modifier) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val copyLabel = stringResource(R.string.design_copy)
    val copiedLabel = stringResource(R.string.design_copied)
    var focused by remember { mutableStateOf(false) }
    val focusRing = if (focused) Modifier.border(MjSizes.focusStroke, MaterialTheme.colorScheme.primary, shape) else Modifier
    val copy = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            clipboard.setClipEntry(ClipEntry(sensitiveClip(label, detailCopyText(value))))
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, copiedLabel, Toast.LENGTH_SHORT).show()
        }
        Unit
    }
    Column(modifier.heightIn(min = 56.dp)
        .onFocusChanged { focused = it.isFocused }
        .clip(shape)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .then(focusRing)
        .pointerInput(value) { detectTapGestures(onLongPress = { copy() }) }
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyUp || event.key !in DetailsCopyKeys) return@onKeyEvent false
            copy()
            true
        }
        .focusable()
        .semantics(mergeDescendants = true) {
            customActions = listOf(CustomAccessibilityAction(copyLabel) { copy(); true })
        }
        .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(detailDisplayText(value, ltr), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface)
    }
}
