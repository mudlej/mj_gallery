package com.mudlej.mjgallery.feature.memories

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
import java.time.LocalDate

const val MEMORY_STORY_END_TEST_TAG = "memory-story-end"

private const val END_SCRIM_ALPHA = 0.72f
private const val BADGE_MIN_HEIGHT_DP = 480
private val Secondary = MjMediaOverlay.content.copy(alpha = 0.8f)
private val EndWidth = 560.dp

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun MemoryStoryEnd(
    state: MemoryStoryState,
    formats: MemoryFormats,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(if (state.plainDay) R.string.memories_story_end_day_title else R.string.memories_story_end_title)
    val first = remember { FocusRequester() }
    val earlier = state.earlierDay
    val later = state.laterDay
    LaunchedEffect(first) { first.requestFocus() }
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    Box(
        modifier.fillMaxSize().testTag(MEMORY_STORY_END_TEST_TAG)
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = END_SCRIM_ALPHA))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .semantics { paneTitle = title }
            .windowInsetsPadding(insets).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = EndWidth).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (LocalConfiguration.current.screenHeightDp >= BADGE_MIN_HEIGHT_DP) {
                MjShapeIcon(
                    icon = Icons.Rounded.AutoAwesome,
                    shape = MjShape.SOFT_BURST,
                    size = 80.dp,
                    iconSize = 36.dp,
                )
                Spacer(Modifier.size(4.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMediumEmphasized,
                color = MjMediaOverlay.content,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            state.cohort?.let {
                Text(formats.targetDate(it.targetDate), style = MaterialTheme.typography.bodyLarge, color = Secondary, textAlign = TextAlign.Center)
            }
            if (state.favorites) {
                Text(stringResource(R.string.memories_favorites), style = MaterialTheme.typography.bodyLarge, color = Secondary,
                    textAlign = TextAlign.Center)
            }
            Spacer(Modifier.size(12.dp))
            if (earlier != null || later != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val dayModifier = Modifier.weight(1f)
                    if (earlier == null) Spacer(dayModifier) else DayButton(
                        label = stringResource(R.string.memories_story_previous_day),
                        day = earlier,
                        formats = formats,
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        leading = true,
                        onClick = onPreviousDay,
                        modifier = dayModifier.focusRequester(first),
                    )
                    if (later == null) Spacer(dayModifier) else DayButton(
                        label = stringResource(R.string.memories_story_next_day),
                        day = later,
                        formats = formats,
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        leading = false,
                        onClick = onNextDay,
                        modifier = if (earlier == null) dayModifier.focusRequester(first) else dayModifier,
                    )
                }
            }
            Button(
                onClick = onClose,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 56.dp).widthIn(min = 160.dp)
                    .then(if (earlier == null && later == null) Modifier.focusRequester(first) else Modifier),
            ) {
                Text(stringResource(R.string.memories_story_close), style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
    }
}

@Composable
private fun DayButton(
    label: String,
    day: LocalDate,
    formats: MemoryFormats,
    icon: ImageVector,
    leading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.memories_story_day_description, label, formats.targetDate(day))
    val content = MaterialTheme.colorScheme.onSecondaryContainer
    FilledTonalButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 72.dp).semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (leading) Icon(icon, null, Modifier.size(24.dp))
        Column(
            Modifier.weight(1f).padding(horizontal = 4.dp),
            horizontalAlignment = if (leading) Alignment.Start else Alignment.End,
        ) {
            Text(label, style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formats.shortTargetDate(day), style = MaterialTheme.typography.bodySmall, color = content.copy(alpha = 0.8f),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (!leading) Icon(icon, null, Modifier.size(24.dp))
    }
}
