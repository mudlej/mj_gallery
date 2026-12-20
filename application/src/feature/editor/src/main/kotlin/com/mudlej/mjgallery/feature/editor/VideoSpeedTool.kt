package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.VideoSpeed
import java.text.NumberFormat
import java.util.Locale

internal val videoSpeedTool = VideoTool(VideoEditorTool.SPEED, Icons.Outlined.Speed, R.string.editor_tool_speed) { state, model ->
    object : VideoToolController {
        override val wholePicture = false

        @Composable
        override fun Panel() {
            val source = state.source ?: return
            val trim = state.trim ?: return
            VideoSpeedPanel(trim.speed, state.resultLengthMs ?: 0L, 1000.0 / source.frameDurationMs, source.hasAudio,
                state::allows, model::setSpeed)
        }

        @Composable
        override fun Overlay(display: PixelSize, crop: EditCrop) = Unit
    }
}

@Composable
private fun VideoSpeedPanel(speed: VideoSpeed, lengthMs: Long, frameRate: Double, hasAudio: Boolean, allows: (VideoSpeed) -> Boolean,
    onSpeed: (VideoSpeed) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val steps = VideoSpeed.STEPS.map(::VideoSpeed)
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).selectableGroup().testTag("editor-speeds"),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.chunked(SPEEDS_PER_ROW).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { step -> SpeedChip(step, step == speed, allows(step), locale, Modifier.weight(1f)) { onSpeed(step) } }
                    repeat(SPEEDS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
            val times = rememberTrimTimeFormat()
            Text(stringResource(R.string.editor_speed_length, ltrIsolated(times.format(lengthMs))), Modifier.testTag("editor-speed-length"),
                style = MaterialTheme.typography.bodyMedium)
            val note = when {
                speed.factor < 1 -> stringResource(R.string.editor_speed_slow_frames, rate(frameRate * speed.factor, locale),
                    rate(frameRate, locale))
                speed != VideoSpeed.NORMAL && hasAudio -> stringResource(R.string.editor_speed_pitch)
                else -> null
            }
            if (note != null) Text(note, Modifier.testTag("editor-speed-note"), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (VideoSpeed.STEPS.any { !allows(VideoSpeed(it)) }) {
            Text(stringResource(R.string.editor_speed_limit), Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("editor-speed-limit"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SpeedChip(speed: VideoSpeed, selected: Boolean, enabled: Boolean, locale: Locale, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val number = speedNumber(speed, locale)
    val spoken = stringResource(R.string.editor_speed_spoken, number)
    Box(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
        .background(if (selected) scheme.primary else scheme.surfaceContainerHigh)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .semantics { contentDescription = spoken }.testTag("editor-speed-${speed.hundredths}"), contentAlignment = Alignment.Center) {
        Text(ltrIsolated(stringResource(R.string.editor_speed_value, number)), maxLines = 1, softWrap = false,
            style = numberStyle(), autoSize = TextAutoSize.StepBased(minFontSize = 9.sp,
                maxFontSize = MaterialTheme.typography.labelLarge.fontSize), color = when {
                !enabled -> scheme.onSurface.copy(alpha = 0.38f)
                selected -> scheme.onPrimary
                else -> scheme.onSurface
            })
    }
}

private const val SPEEDS_PER_ROW = 5

internal fun speedNumber(speed: VideoSpeed, locale: Locale): String =
    NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }.format(speed.factor)

private fun rate(value: Double, locale: Locale): String =
    ltrIsolated(NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }.format(value))
