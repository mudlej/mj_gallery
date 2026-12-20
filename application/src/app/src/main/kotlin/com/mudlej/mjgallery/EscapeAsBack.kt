package com.mudlej.mjgallery

import android.view.KeyEvent
import androidx.activity.ComponentActivity

internal fun escapeActsAsBack(
    keyCode: Int,
    action: Int,
    repeatCount: Int,
    canceled: Boolean,
    hasCallbacks: Boolean,
    dispatchWithoutCallbacks: Boolean,
): Boolean =
    keyCode == KeyEvent.KEYCODE_ESCAPE &&
        action == KeyEvent.ACTION_UP &&
        repeatCount == 0 &&
        !canceled &&
        (dispatchWithoutCallbacks || hasCallbacks)

internal fun ComponentActivity.dispatchEscapeAsBack(event: KeyEvent, dispatchWithoutCallbacks: Boolean = true): Boolean {
    if (!escapeActsAsBack(
            event.keyCode,
            event.action,
            event.repeatCount,
            event.isCanceled,
            onBackPressedDispatcher.hasEnabledCallbacks(),
            dispatchWithoutCallbacks,
        )
    ) return false
    onBackPressedDispatcher.onBackPressed()
    return true
}
