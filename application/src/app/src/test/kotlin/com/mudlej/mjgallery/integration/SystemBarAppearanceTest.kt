package com.mudlej.mjgallery.integration

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SystemBarAppearanceTest {
    @Test fun `light and dark app surfaces select contrasting system icons`() {
        assertEquals(SystemBarAppearance(true, true), systemBarAppearance(lightColorScheme()))
        assertEquals(SystemBarAppearance(false, false), systemBarAppearance(darkColorScheme()))
    }

    @Test fun `status and navigation icons follow their own painted surface`() {
        val colors = lightColorScheme(
            surface = Color.Black,
            onSurface = Color.White,
            background = Color.White,
            onBackground = Color.Black,
        )
        assertEquals(SystemBarAppearance(false, true), systemBarAppearance(colors))
        assertEquals(SystemBarAppearance(true, false), systemBarAppearance(colors.copy(
            surface = Color.White,
            onSurface = Color.Black,
            background = Color.Black,
            onBackground = Color.White,
        )))
    }
}
