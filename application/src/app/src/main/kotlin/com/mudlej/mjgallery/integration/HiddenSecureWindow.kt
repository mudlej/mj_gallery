package com.mudlej.mjgallery.integration

import android.view.Window
import androidx.activity.ComponentActivity
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle

internal const val SECURE_HIDDEN_WINDOWS = true

internal fun Window.secureForHidden() {
    if (SECURE_HIDDEN_WINDOWS && (attributes.flags and FLAG_SECURE) == 0) addFlags(FLAG_SECURE)
}

@Composable
internal fun HiddenSecureWindow(activity: ComponentActivity, inUse: Boolean) {
    val window = activity.window
    if (inUse) {
        SideEffect { window.secureForHidden() }
        return
    }
    if ((window.attributes.flags and FLAG_SECURE) == 0) return
    val state by activity.lifecycle.currentStateFlow.collectAsState()
    if (state.isAtLeast(Lifecycle.State.RESUMED)) SideEffect { window.clearFlags(FLAG_SECURE) }
}
