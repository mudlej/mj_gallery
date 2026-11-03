package com.mudlej.mjgallery.integration

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat

internal data class SystemBarAppearance(val lightStatusBars: Boolean, val lightNavigationBars: Boolean)

internal fun systemBarAppearance(colors: ColorScheme): SystemBarAppearance = SystemBarAppearance(
    lightStatusBars = colors.surface.luminance() > colors.onSurface.luminance(),
    lightNavigationBars = colors.background.luminance() > colors.onBackground.luminance(),
)

@Composable
internal fun ApplySystemBarAppearance(activity: Activity) {
    val appearance = systemBarAppearance(MaterialTheme.colorScheme)
    SideEffect {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = appearance.lightStatusBars
        controller.isAppearanceLightNavigationBars = appearance.lightNavigationBars
    }
}
