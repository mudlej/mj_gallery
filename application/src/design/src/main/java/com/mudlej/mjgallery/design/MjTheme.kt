package com.mudlej.mjgallery.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

internal fun resolveNamedColorScheme(palette: MjPalette, dark: Boolean): ColorScheme =
    requireNotNull(ReviewedNamedColorSchemes[palette]) {
        "Dynamic does not have a static named scheme"
    }.resolve(dark)

@OptIn(ExperimentalTextApi::class)
private val Rubik = FontFamily(
    listOf(
        FontWeight.Normal,
        FontWeight.Medium,
        FontWeight.SemiBold,
        FontWeight.Bold,
    ).map { weight ->
        Font(R.font.rubik, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    },
)

private fun TextStyle.rubik(weight: FontWeight) = copy(fontFamily = Rubik, fontWeight = weight)

private val DefaultTypography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.rubik(FontWeight.Medium),
        displayMedium = base.displayMedium.rubik(FontWeight.Medium),
        displaySmall = base.displaySmall.rubik(FontWeight.Medium),
        headlineLarge = base.headlineLarge.rubik(FontWeight.Medium),
        headlineMedium = base.headlineMedium.rubik(FontWeight.Medium),
        headlineSmall = base.headlineSmall.rubik(FontWeight.Medium),
        titleLarge = base.titleLarge.rubik(FontWeight.Medium),
        titleMedium = base.titleMedium.rubik(FontWeight.Medium),
        titleSmall = base.titleSmall.rubik(FontWeight.Medium),
        bodyLarge = base.bodyLarge.rubik(FontWeight.Normal),
        bodyMedium = base.bodyMedium.rubik(FontWeight.Normal),
        bodySmall = base.bodySmall.rubik(FontWeight.Normal),
        labelLarge = base.labelLarge.rubik(FontWeight.Medium),
        labelMedium = base.labelMedium.rubik(FontWeight.Medium),
        labelSmall = base.labelSmall.rubik(FontWeight.Medium),
        displayLargeEmphasized = base.displayLargeEmphasized.rubik(FontWeight.SemiBold),
        displayMediumEmphasized = base.displayMediumEmphasized.rubik(FontWeight.SemiBold),
        displaySmallEmphasized = base.displaySmallEmphasized.rubik(FontWeight.SemiBold),
        headlineLargeEmphasized = base.headlineLargeEmphasized.rubik(FontWeight.SemiBold),
        headlineMediumEmphasized = base.headlineMediumEmphasized.rubik(FontWeight.SemiBold),
        headlineSmallEmphasized = base.headlineSmallEmphasized.rubik(FontWeight.SemiBold),
        titleLargeEmphasized = base.titleLargeEmphasized.rubik(FontWeight.SemiBold),
        titleMediumEmphasized = base.titleMediumEmphasized.rubik(FontWeight.SemiBold),
        titleSmallEmphasized = base.titleSmallEmphasized.rubik(FontWeight.SemiBold),
        bodyLargeEmphasized = base.bodyLargeEmphasized.rubik(FontWeight.Medium),
        bodyMediumEmphasized = base.bodyMediumEmphasized.rubik(FontWeight.Medium),
        bodySmallEmphasized = base.bodySmallEmphasized.rubik(FontWeight.Medium),
        labelLargeEmphasized = base.labelLargeEmphasized.rubik(FontWeight.SemiBold),
        labelMediumEmphasized = base.labelMediumEmphasized.rubik(FontWeight.SemiBold),
        labelSmallEmphasized = base.labelSmallEmphasized.rubik(FontWeight.SemiBold),
    )
}

private fun TextStyle.unspaced() = copy(letterSpacing = 0.sp)

private val ArabicTypography = DefaultTypography.let { base ->
    base.copy(
        displayLarge = base.displayLarge.unspaced(),
        displayMedium = base.displayMedium.unspaced(),
        displaySmall = base.displaySmall.unspaced(),
        headlineLarge = base.headlineLarge.unspaced(),
        headlineMedium = base.headlineMedium.unspaced(),
        headlineSmall = base.headlineSmall.unspaced(),
        titleLarge = base.titleLarge.unspaced(),
        titleMedium = base.titleMedium.unspaced(),
        titleSmall = base.titleSmall.unspaced(),
        bodyLarge = base.bodyLarge.unspaced(),
        bodyMedium = base.bodyMedium.unspaced(),
        bodySmall = base.bodySmall.unspaced(),
        labelLarge = base.labelLarge.unspaced(),
        labelMedium = base.labelMedium.unspaced(),
        labelSmall = base.labelSmall.unspaced(),
        displayLargeEmphasized = base.displayLargeEmphasized.unspaced(),
        displayMediumEmphasized = base.displayMediumEmphasized.unspaced(),
        displaySmallEmphasized = base.displaySmallEmphasized.unspaced(),
        headlineLargeEmphasized = base.headlineLargeEmphasized.unspaced(),
        headlineMediumEmphasized = base.headlineMediumEmphasized.unspaced(),
        headlineSmallEmphasized = base.headlineSmallEmphasized.unspaced(),
        titleLargeEmphasized = base.titleLargeEmphasized.unspaced(),
        titleMediumEmphasized = base.titleMediumEmphasized.unspaced(),
        titleSmallEmphasized = base.titleSmallEmphasized.unspaced(),
        bodyLargeEmphasized = base.bodyLargeEmphasized.unspaced(),
        bodyMediumEmphasized = base.bodyMediumEmphasized.unspaced(),
        bodySmallEmphasized = base.bodySmallEmphasized.unspaced(),
        labelLargeEmphasized = base.labelLargeEmphasized.unspaced(),
        labelMediumEmphasized = base.labelMediumEmphasized.unspaced(),
        labelSmallEmphasized = base.labelSmallEmphasized.unspaced(),
    )
}

internal fun resolveTypography(language: String): Typography =
    if (language == "ar") ArabicTypography else DefaultTypography

internal val MjDisplayFont: FontFamily get() = Rubik

internal val MjExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun MjGalleryTheme(
    themeMode: MjThemeMode = MjThemeMode.SYSTEM,
    palette: MjPalette = MjPalette.DYNAMIC,
    content: @Composable () -> Unit,
) {
    val dark = resolveDarkTheme(themeMode, isSystemInDarkTheme())
    val colors = resolveColorScheme(palette, dark)
    val typography = resolveTypography(LocalConfiguration.current.locales.takeIf { !it.isEmpty }?.get(0)?.language ?: "en")
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        shapes = MjExpressiveShapes,
        typography = typography,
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
