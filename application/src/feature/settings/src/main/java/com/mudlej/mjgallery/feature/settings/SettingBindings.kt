package com.mudlej.mjgallery.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.DoubleTapZoom
import com.mudlej.mjgallery.preferences.MemoryPhotoTime
import com.mudlej.mjgallery.preferences.PinnedMarker
import com.mudlej.mjgallery.preferences.SeekStep
import com.mudlej.mjgallery.preferences.StartPage
import com.mudlej.mjgallery.preferences.VideoResume
import com.mudlej.mjgallery.preferences.VideoStart

internal val SettingTarget.toggle: AppToggle?
    get() = when (this) {
        SettingTarget.ROOT_SWIPE -> AppToggle.ROOT_SWIPE
        SettingTarget.MEDIA_BADGES -> AppToggle.MEDIA_BADGES
        SettingTarget.LAST_VIEWED_LABEL -> AppToggle.LAST_VIEWED_LABEL
        SettingTarget.ALBUM_JUMP_BACK -> AppToggle.ALBUM_JUMP_BACK
        SettingTarget.VIDEO_KEEP_SCREEN_ON -> AppToggle.VIDEO_KEEP_SCREEN_ON
        SettingTarget.ANIMATED_AUTOPLAY -> AppToggle.ANIMATED_AUTOPLAY
        SettingTarget.VIEWER_SYSTEM_BARS -> AppToggle.VIEWER_SYSTEM_BARS
        SettingTarget.MEMORY_VIDEOS_MUTED -> AppToggle.MEMORY_VIDEOS_MUTED
        SettingTarget.DOUBLE_TAP_ZOOM -> AppToggle.DOUBLE_TAP_STEPS
        else -> null
    }

internal val SettingTarget.choice: AppChoice?
    get() = when (this) {
        SettingTarget.START_PAGE -> AppChoice.START_PAGE
        SettingTarget.VIDEO_START -> AppChoice.VIDEO_START
        SettingTarget.VIDEO_RESUME -> AppChoice.VIDEO_RESUME
        SettingTarget.SEEK_STEP -> AppChoice.SEEK_STEP
        SettingTarget.DOUBLE_TAP_ZOOM -> AppChoice.DOUBLE_TAP_ZOOM
        SettingTarget.MEMORY_PHOTO_TIME -> AppChoice.MEMORY_PHOTO_TIME
        SettingTarget.PINNED_MARKER -> AppChoice.PINNED_MARKER
        else -> null
    }

@StringRes
internal fun choiceLabel(value: Enum<*>): Int = when (value) {
    VideoStart.TAP -> R.string.settings_video_start_tap
    VideoStart.AUTOPLAY_MUTED -> R.string.settings_video_start_muted
    VideoStart.AUTOPLAY_SOUND -> R.string.settings_video_start_sound
    VideoResume.UNTIL_EXIT -> R.string.settings_video_resume_until_exit
    VideoResume.RESTART -> R.string.settings_video_resume_restart
    VideoResume.REMEMBER -> R.string.settings_video_resume_remember
    DoubleTapZoom.FILL -> R.string.settings_zoom_fill
    DoubleTapZoom.X2 -> R.string.settings_zoom_2
    DoubleTapZoom.X3 -> R.string.settings_zoom_3
    DoubleTapZoom.X4 -> R.string.settings_zoom_4
    SeekStep.S5 -> R.string.settings_seconds_5
    SeekStep.S10 -> R.string.settings_seconds_10
    SeekStep.S15 -> R.string.settings_seconds_15
    MemoryPhotoTime.S3 -> R.string.settings_seconds_3
    MemoryPhotoTime.S5 -> R.string.settings_seconds_5
    MemoryPhotoTime.S8 -> R.string.settings_seconds_8
    StartPage.LAST_USED -> R.string.settings_start_last_used
    StartPage.TIMELINE -> R.string.settings_start_timeline
    StartPage.ALBUMS -> R.string.settings_start_albums
    StartPage.FOLDERS -> R.string.settings_start_folders
    StartPage.MEMORIES -> R.string.settings_start_memories
    PinnedMarker.PIN -> R.string.settings_pinned_marker_pin
    PinnedMarker.GLOW -> R.string.settings_pinned_marker_glow
    else -> error("No label for $value")
}

internal fun choiceLabelArgument(value: Enum<*>): Int? = when (value) {
    is DoubleTapZoom -> value.scale.toInt().takeIf { it > 0 }
    is SeekStep -> value.seconds
    is MemoryPhotoTime -> value.seconds
    else -> null
}

@Composable
internal fun choiceLabelText(value: Enum<*>): String {
    val argument = choiceLabelArgument(value)
    return if (argument == null) stringResource(choiceLabel(value)) else stringResource(choiceLabel(value), argument)
}
