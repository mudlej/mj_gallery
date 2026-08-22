package com.mudlej.mjgallery.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween

object MjMotion {
    const val NavigationPillDurationMillis = 260
    const val ContentFadeDurationMillis = 180
    const val ContentFadeOutDurationMillis = 60
    const val ContentFadeInDelayMillis = ContentFadeOutDurationMillis
    const val ContentFadeInDurationMillis = ContentFadeDurationMillis - ContentFadeInDelayMillis
    const val BoundsDurationMillis = 180
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    enum class ContentFadePhase { OUTGOING, INCOMING }

    fun <T> navigationSpec(enabled: Boolean): FiniteAnimationSpec<T> =
        if (enabled) tween(NavigationPillDurationMillis, easing = EmphasizedDecelerate) else snap()

    fun <T> contentSpec(
        enabled: Boolean,
        phase: ContentFadePhase,
    ): FiniteAnimationSpec<T> = if (!enabled) {
        snap()
    } else {
        when (phase) {
            ContentFadePhase.OUTGOING -> tween(
                durationMillis = ContentFadeOutDurationMillis,
                easing = LinearEasing,
            )
            ContentFadePhase.INCOMING -> tween(
                durationMillis = ContentFadeInDurationMillis,
                delayMillis = ContentFadeInDelayMillis,
                easing = LinearEasing,
            )
        }
    }

    fun <T> boundsSpec(enabled: Boolean): FiniteAnimationSpec<T> =
        if (enabled) tween(BoundsDurationMillis, easing = EmphasizedDecelerate) else snap()
}
