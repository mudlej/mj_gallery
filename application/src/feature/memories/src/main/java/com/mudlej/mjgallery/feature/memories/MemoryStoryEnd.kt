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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate

const val MEMORY_STORY_END_TEST_TAG = "memory-story-end"

private val EndScrim = Color.Black.copy(alpha = 0.72f)
private val DayContainer = Color(0xFF3A3C41)
private val Secondary = Color.White.copy(alpha = 0.8f)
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
        modifier.fillMaxSize().testTag(MEMORY_STORY_END_TEST_TAG).background(EndScrim)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .semantics { paneTitle = title }
            .windowInsetsPadding(insets).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = EndWidth).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            state.cohort?.let {
                Text(formats.targetDate(it.targetDate), style = MaterialTheme.typography.bodyMedium, color = Secondary, textAlign = TextAlign.Center)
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
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                    .then(if (earlier == null && later == null) Modifier.focusRequester(first) else Modifier),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                Text(stringResource(R.string.memories_story_close))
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
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp).semantics { contentDescription = description },
        colors = ButtonDefaults.buttonColors(containerColor = DayContainer, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (leading) Icon(icon, null, Modifier.size(24.dp))
        Column(
            Modifier.weight(1f).padding(horizontal = 4.dp),
            horizontalAlignment = if (leading) Alignment.Start else Alignment.End,
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(formats.shortTargetDate(day), style = MaterialTheme.typography.bodySmall, color = Secondary, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (!leading) Icon(icon, null, Modifier.size(24.dp))
    }
}
