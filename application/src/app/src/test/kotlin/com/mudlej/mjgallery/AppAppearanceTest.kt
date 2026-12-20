package com.mudlej.mjgallery

import android.app.UiModeManager
import com.mudlej.mjgallery.preferences.AppTheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppAppearanceTest {
    @Test fun eachThemeMapsToItsPlatformNightMode() {
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, applicationNightMode(AppTheme.SYSTEM))
        assertEquals(UiModeManager.MODE_NIGHT_NO, applicationNightMode(AppTheme.LIGHT))
        assertEquals(UiModeManager.MODE_NIGHT_YES, applicationNightMode(AppTheme.DARK))
    }
}
