package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.VideoResume
import com.mudlej.mjgallery.preferences.VideoStart

data class ViewerSettings(
    val videoStart: VideoStart = VideoStart.TAP,
    val videoResume: VideoResumePolicy = VideoResumePolicy.UNTIL_EXIT,
    val seekStepSeconds: Int = 5,
    val keepScreenOn: Boolean = true,
    val doubleTapZoom: Float = 2f,
    val animatedAutoplay: Boolean = true,
    val keepSystemBars: Boolean = false,
) {
    fun statusBarVisible(chrome: Boolean): Boolean = chrome || keepSystemBars

    fun keepsScreenOn(video: ViewerVideoState): Boolean =
        keepScreenOn && !video.ended && !video.failed && (video.playing || video.playWhenReady)
}

fun AppPreferences.viewerSettings() = ViewerSettings(
    videoStart = videoStart,
    videoResume = when (videoResume) {
        VideoResume.UNTIL_EXIT -> VideoResumePolicy.UNTIL_EXIT
        VideoResume.RESTART -> VideoResumePolicy.RESTART
        VideoResume.REMEMBER -> VideoResumePolicy.REMEMBER
    },
    seekStepSeconds = seekStep.seconds,
    keepScreenOn = isOn(AppToggle.VIDEO_KEEP_SCREEN_ON),
    doubleTapZoom = doubleTapZoom.scale,
    animatedAutoplay = isOn(AppToggle.ANIMATED_AUTOPLAY),
    keepSystemBars = isOn(AppToggle.VIEWER_SYSTEM_BARS),
)
