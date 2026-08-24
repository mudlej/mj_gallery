package com.mudlej.mjgallery.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp

enum class MjPalette { DYNAMIC, VIOLET, INDIGO, BLUE, OCEAN, TEAL, FOREST, LIME, AMBER, ORANGE, RED, ROSE }

enum class MjThemeMode { SYSTEM, LIGHT, DARK }

internal fun resolveDarkTheme(themeMode: MjThemeMode, systemDark: Boolean): Boolean = when (themeMode) {
    MjThemeMode.SYSTEM -> systemDark
    MjThemeMode.LIGHT -> false
    MjThemeMode.DARK -> true
}

internal fun resolveStaticPalette(palette: MjPalette, sdkInt: Int): MjPalette? = when {
    palette != MjPalette.DYNAMIC -> palette
    sdkInt >= Build.VERSION_CODES.S -> null
    else -> MjPalette.VIOLET
}

internal fun resolveNamedColorScheme(palette: MjPalette, dark: Boolean): ColorScheme = when (palette) {
    MjPalette.DYNAMIC -> error("Dynamic does not have a static named scheme")
    MjPalette.VIOLET -> if (dark) VioletDarkColorScheme else VioletLightColorScheme
    MjPalette.INDIGO -> if (dark) IndigoDarkColorScheme else IndigoLightColorScheme
    MjPalette.BLUE -> if (dark) BlueDarkColorScheme else BlueLightColorScheme
    MjPalette.OCEAN -> if (dark) OceanDarkColorScheme else OceanLightColorScheme
    MjPalette.TEAL -> if (dark) TealDarkColorScheme else TealLightColorScheme
    MjPalette.FOREST -> if (dark) ForestDarkColorScheme else ForestLightColorScheme
    MjPalette.LIME -> if (dark) LimeDarkColorScheme else LimeLightColorScheme
    MjPalette.AMBER -> if (dark) AmberDarkColorScheme else AmberLightColorScheme
    MjPalette.ORANGE -> if (dark) OrangeDarkColorScheme else OrangeLightColorScheme
    MjPalette.RED -> if (dark) RedDarkColorScheme else RedLightColorScheme
    MjPalette.ROSE -> if (dark) RoseDarkColorScheme else RoseLightColorScheme
}


private val DefaultTypography = Typography()
private val ArabicTypography = Typography(
    displayLarge = DefaultTypography.displayLarge.copy(letterSpacing = 0.sp),
    displayMedium = DefaultTypography.displayMedium.copy(letterSpacing = 0.sp),
    displaySmall = DefaultTypography.displaySmall.copy(letterSpacing = 0.sp),
    headlineLarge = DefaultTypography.headlineLarge.copy(letterSpacing = 0.sp),
    headlineMedium = DefaultTypography.headlineMedium.copy(letterSpacing = 0.sp),
    headlineSmall = DefaultTypography.headlineSmall.copy(letterSpacing = 0.sp),
    titleLarge = DefaultTypography.titleLarge.copy(letterSpacing = 0.sp),
    titleMedium = DefaultTypography.titleMedium.copy(letterSpacing = 0.sp),
    titleSmall = DefaultTypography.titleSmall.copy(letterSpacing = 0.sp),
    bodyLarge = DefaultTypography.bodyLarge.copy(letterSpacing = 0.sp),
    bodyMedium = DefaultTypography.bodyMedium.copy(letterSpacing = 0.sp),
    bodySmall = DefaultTypography.bodySmall.copy(letterSpacing = 0.sp),
    labelLarge = DefaultTypography.labelLarge.copy(letterSpacing = 0.sp),
    labelMedium = DefaultTypography.labelMedium.copy(letterSpacing = 0.sp),
    labelSmall = DefaultTypography.labelSmall.copy(letterSpacing = 0.sp),
)
internal fun resolveTypography(language: String): Typography =
    if (language == "ar") ArabicTypography else DefaultTypography
private val StandardShapes = Shapes()

@Composable
fun MjGalleryTheme(
    themeMode: MjThemeMode = MjThemeMode.SYSTEM,
    palette: MjPalette = MjPalette.DYNAMIC,
    content: @Composable () -> Unit,
) {
    val dark = resolveDarkTheme(themeMode, isSystemInDarkTheme())
    val colors = resolveColorScheme(palette, dark)
    val typography = resolveTypography(LocalConfiguration.current.locales[0].language)
    MaterialTheme(
        colorScheme = colors,
        typography = typography,
        shapes = StandardShapes,
        content = content,
    )
}

@Composable
private fun resolveColorScheme(palette: MjPalette, dark: Boolean): ColorScheme {
    return when (val staticPalette = resolveStaticPalette(palette, Build.VERSION.SDK_INT)) {
        null -> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                error("Android dynamic color requires API 31")
            }
            val context = LocalContext.current
            remember(context, dark) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
        }
        else -> resolveNamedColorScheme(staticPalette, dark)
    }
}
