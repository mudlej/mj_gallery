package com.mudlej.mjgallery.design

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

class HorizontalNavigationGesture {
    private var exclusions = 0
    val excluded: Boolean get() = exclusions > 0

    fun excludeTouches(modifier: Modifier): Modifier = modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            exclusions++
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                } while (event.changes.any { it.pressed })
            } finally {
                exclusions--
            }
        }
    }
}

val LocalHorizontalNavigationGesture = staticCompositionLocalOf<HorizontalNavigationGesture?> { null }

fun Modifier.excludeHorizontalNavigation(gesture: HorizontalNavigationGesture?): Modifier =
    gesture?.excludeTouches(this) ?: this
