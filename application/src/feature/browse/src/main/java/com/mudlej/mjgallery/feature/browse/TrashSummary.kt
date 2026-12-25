package com.mudlej.mjgallery.feature.browse

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjChoice
import com.mudlej.mjgallery.design.MjChoiceGroup
import com.mudlej.mjgallery.design.MjChoiceMenu
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.library.TrashSnapshot
import java.text.NumberFormat

internal data class TrashRetention(val unit: Unit, val count: Long = 0) {
    enum class Unit { UNKNOWN, EXPIRED, HOURS, DAYS }

    val urgent get() = unit == Unit.EXPIRED || unit == Unit.HOURS || unit == Unit.DAYS && count <= 3
}

internal fun trashRetention(expiresAtSeconds: Long?, nowSeconds: Long): TrashRetention {
    val remaining = (expiresAtSeconds ?: return TrashRetention(TrashRetention.Unit.UNKNOWN)) - nowSeconds
    return when {
        remaining <= 0 -> TrashRetention(TrashRetention.Unit.EXPIRED)
        remaining < 86_400L -> TrashRetention(TrashRetention.Unit.HOURS, (remaining + 3_599L) / 3_600L)
        else -> TrashRetention(TrashRetention.Unit.DAYS, (remaining + 86_399L) / 86_400L)
    }
}

private fun TrashRetention.quantity() = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

@Composable
private fun integer(value: Int): String = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(value)

@Composable
internal fun trashRetentionLabel(retention: TrashRetention): String {
    val count = retention.quantity()
    return when (retention.unit) {
        TrashRetention.Unit.UNKNOWN -> stringResource(R.string.browse_trash_retention_unknown)
        TrashRetention.Unit.EXPIRED -> stringResource(R.string.browse_trash_retention_expired)
        TrashRetention.Unit.HOURS -> pluralStringResource(R.plurals.browse_trash_retention_hours, count, integer(count))
        TrashRetention.Unit.DAYS -> pluralStringResource(R.plurals.browse_trash_retention_days, count, integer(count))
    }
}

@Composable
internal fun TrashRetentionChip(retention: TrashRetention, modifier: Modifier = Modifier) {
    val count = retention.quantity()
    val text = when (retention.unit) {
        TrashRetention.Unit.UNKNOWN -> return
        TrashRetention.Unit.EXPIRED -> stringResource(R.string.browse_trash_chip_now)
        TrashRetention.Unit.HOURS -> pluralStringResource(R.plurals.browse_trash_chip_hours, count, integer(count))
        TrashRetention.Unit.DAYS -> pluralStringResource(R.plurals.browse_trash_chip_days, count, integer(count))
    }
    val urgent = retention.urgent
    Text(text,
        color = if (urgent) MaterialTheme.colorScheme.onErrorContainer else MjMediaOverlay.content,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        maxLines = 1,
        modifier = modifier.testTag(if (urgent) "trash-chip-urgent" else "trash-chip").clearAndSetSemantics {}.padding(6.dp)
            .background(if (urgent) MaterialTheme.colorScheme.errorContainer else MjMediaOverlay.container, RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 2.dp))
}

@Composable
internal fun TrashSummaryStrip(snapshot: TrashSnapshot, searching: Boolean, nowSeconds: Long, onEmpty: () -> Unit) {
    val count = integer(snapshot.count)
    val size = Formatter.formatShortFileSize(LocalContext.current, snapshot.totalSize)
    val totals = pluralStringResource(if (searching) R.plurals.browse_trash_summary_matches else R.plurals.browse_trash_summary,
        snapshot.count, count, size)
    val spoken = pluralStringResource(if (searching) R.plurals.browse_trash_summary_matches_spoken
        else R.plurals.browse_trash_summary_spoken, snapshot.count, count, size)
    val next = trashRetention(snapshot.soonestExpirySeconds, nowSeconds).let { retention ->
        val days = retention.quantity()
        when (retention.unit) {
            TrashRetention.Unit.UNKNOWN -> null
            TrashRetention.Unit.EXPIRED -> stringResource(R.string.browse_trash_next_any_time)
            TrashRetention.Unit.HOURS -> pluralStringResource(R.plurals.browse_trash_next_hours, days, integer(days))
            TrashRetention.Unit.DAYS -> pluralStringResource(R.plurals.browse_trash_next_days, days, integer(days))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp)
        .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.large)
        .heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
        .testTag("trash-summary"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = listOfNotNull(spoken, next).joinToString(". ") }) {
            Text(totals, style = MaterialTheme.typography.titleSmallEmphasized)
            if (next != null) Text(next, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val label = stringResource(if (searching) R.string.browse_trash_delete_matches else R.string.browse_trash_empty_action)
        val description = stringResource(if (searching) R.string.browse_trash_delete_matches
            else R.string.browse_trash_empty_trash)
        FilledTonalButton(onEmpty, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp).testTag("trash-empty")
            .semantics { contentDescription = description },
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer)) { Text(label, maxLines = 1) }
    }
}

private fun TrashSortField.icon(): ImageVector = when (this) {
    TrashSortField.DATE_DELETED -> Icons.Rounded.DeleteOutline
    TrashSortField.EXPIRING -> Icons.Rounded.HourglassBottom
    TrashSortField.DATE_TAKEN -> Icons.Rounded.PhotoCamera
    TrashSortField.SIZE -> Icons.Rounded.SdStorage
    TrashSortField.NAME -> Icons.Rounded.TextFields
}

@StringRes
internal fun TrashSortField.label(): Int = when (this) {
    TrashSortField.DATE_DELETED -> R.string.browse_trash_sort_deleted
    TrashSortField.EXPIRING -> R.string.browse_trash_sort_expiring
    TrashSortField.DATE_TAKEN -> R.string.browse_sort_date_taken
    TrashSortField.SIZE -> R.string.browse_sort_size
    TrashSortField.NAME -> R.string.browse_sort_name
}

private fun TrashSortField.directionLabels(): Pair<Int, Int> = when (this) {
    TrashSortField.DATE_DELETED, TrashSortField.DATE_TAKEN -> R.string.browse_sort_newest_first to R.string.browse_sort_oldest_first
    TrashSortField.EXPIRING -> R.string.browse_trash_sort_soonest to R.string.browse_trash_sort_latest
    TrashSortField.SIZE -> R.string.browse_sort_largest_first to R.string.browse_sort_smallest_first
    TrashSortField.NAME -> R.string.browse_sort_a_to_z to R.string.browse_sort_z_to_a
}

@Composable
internal fun TrashSortMenu(field: TrashSortField, direction: TimelineDirection, onSort: (TrashSortField?, TimelineDirection) -> Unit) {
    val (first, second) = field.directionLabels()
    val (firstIcon, secondIcon) = orderIcons(ascendingFirst = field == TrashSortField.NAME || field == TrashSortField.EXPIRING)
    MjChoiceMenu(
        glyph = MjIconGlyph.SORT,
        contentDescription = stringResource(R.string.browse_sort),
        groups = listOf(
            MjChoiceGroup(stringResource(R.string.browse_sort_by), TrashSortField.entries.map { option ->
                MjChoice(stringResource(option.label()), option == field, option.icon()) {
                    onSort(option, TimelineDirection.NEWEST_FIRST)
                }
            }),
            MjChoiceGroup(stringResource(R.string.browse_sort_order), listOf(
                MjChoice(stringResource(first), direction == TimelineDirection.NEWEST_FIRST, firstIcon) {
                    onSort(null, TimelineDirection.NEWEST_FIRST)
                },
                MjChoice(stringResource(second), direction == TimelineDirection.OLDEST_FIRST, secondIcon) {
                    onSort(null, TimelineDirection.OLDEST_FIRST)
                },
            )),
        ),
        modifier = Modifier.testTag("trash-sort"),
    )
}
