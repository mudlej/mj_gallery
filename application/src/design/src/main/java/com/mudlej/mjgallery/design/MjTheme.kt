package com.mudlej.mjgallery.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class MjPalette { DYNAMIC, PINNED }

enum class MjThemeMode { SYSTEM, LIGHT, DARK }

enum class MjEffectMode { LIVE, FROSTED }

@Immutable
data class MjVisualPreferences(
    val theme: MjThemeMode = MjThemeMode.SYSTEM,
    val palette: MjPalette = MjPalette.DYNAMIC,
    val pinnedPaletteSeedArgb: Long = DEFAULT_PINNED_PALETTE_SEED_ARGB,
    val effect: MjEffectMode = MjEffectMode.LIVE,
) {
    init {
        require(pinnedPaletteSeedArgb in 0L..MAX_ARGB) {
            "A pinned palette seed must be an unsigned 32-bit ARGB value"
        }
    }
}

const val DEFAULT_PINNED_PALETTE_SEED_ARGB = 0xff6750a4L
private const val MAX_ARGB = 0xffff_ffffL

internal fun resolvePinnedColorScheme(seedArgb: Long, dark: Boolean): ColorScheme {
    require(seedArgb in 0L..MAX_ARGB) { "A pinned palette seed must be an unsigned 32-bit ARGB value" }
    val seed = rgbToHsl(
        red = ((seedArgb shr 16) and 0xff).toFloat() / 255f,
        green = ((seedArgb shr 8) and 0xff).toFloat() / 255f,
        blue = (seedArgb and 0xff).toFloat() / 255f,
    )
    val primarySaturation = seed.saturation.coerceIn(0.38f, 0.62f)
    val secondaryHue = wrapHue(seed.hue + 32f)
    val tertiaryHue = wrapHue(seed.hue + 72f)
    val primaryFixed = hslColor(seed.hue, primarySaturation * 0.48f, 0.90f)
    val primaryFixedDim = hslColor(seed.hue, primarySaturation * 0.58f, 0.80f)
    val onPrimaryFixed = hslColor(seed.hue, primarySaturation * 0.72f, 0.10f)
    val onPrimaryFixedVariant = hslColor(seed.hue, primarySaturation * 0.78f, 0.24f)
    val secondaryFixed = hslColor(secondaryHue, primarySaturation * 0.34f, 0.90f)
    val secondaryFixedDim = hslColor(secondaryHue, primarySaturation * 0.42f, 0.80f)
    val onSecondaryFixed = hslColor(secondaryHue, primarySaturation * 0.44f, 0.10f)
    val onSecondaryFixedVariant = hslColor(secondaryHue, primarySaturation * 0.50f, 0.24f)
    val tertiaryFixed = hslColor(tertiaryHue, primarySaturation * 0.38f, 0.90f)
    val tertiaryFixedDim = hslColor(tertiaryHue, primarySaturation * 0.48f, 0.80f)
    val onTertiaryFixed = hslColor(tertiaryHue, primarySaturation * 0.48f, 0.10f)
    val onTertiaryFixedVariant = hslColor(tertiaryHue, primarySaturation * 0.56f, 0.24f)

    return if (dark) {
        val primary = hslColor(seed.hue, primarySaturation, 0.78f)
        darkColorScheme(
            primary = primary,
            onPrimary = hslColor(seed.hue, primarySaturation * 0.45f, 0.10f),
            primaryContainer = hslColor(seed.hue, primarySaturation * 0.86f, 0.25f),
            onPrimaryContainer = hslColor(seed.hue, primarySaturation * 0.48f, 0.92f),
            inversePrimary = hslColor(seed.hue, primarySaturation, 0.29f),
            secondary = hslColor(secondaryHue, primarySaturation * 0.58f, 0.78f),
            onSecondary = hslColor(secondaryHue, primarySaturation * 0.32f, 0.10f),
            secondaryContainer = hslColor(secondaryHue, primarySaturation * 0.50f, 0.25f),
            onSecondaryContainer = hslColor(secondaryHue, primarySaturation * 0.30f, 0.92f),
            tertiary = hslColor(tertiaryHue, primarySaturation * 0.66f, 0.78f),
            onTertiary = hslColor(tertiaryHue, primarySaturation * 0.36f, 0.10f),
            tertiaryContainer = hslColor(tertiaryHue, primarySaturation * 0.56f, 0.25f),
            onTertiaryContainer = hslColor(tertiaryHue, primarySaturation * 0.32f, 0.92f),
            background = Color(0xFF0F1013),
            onBackground = Color(0xFFE8E5EA),
            surface = Color(0xFF0F1013),
            onSurface = Color(0xFFE8E5EA),
            surfaceVariant = Color(0xFF45464E),
            onSurfaceVariant = Color(0xFFC7C6CF),
            surfaceTint = primary,
            inverseSurface = Color(0xFFE8E5EA),
            inverseOnSurface = Color(0xFF303035),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005),
            errorContainer = Color(0xFF93000A),
            onErrorContainer = Color(0xFFFFDAD6),
            outline = Color(0xFF909099),
            outlineVariant = Color(0xFF45464E),
            scrim = Color.Black,
            surfaceBright = Color(0xFF37383D),
            surfaceDim = Color(0xFF0F1013),
            surfaceContainer = Color(0xFF1C1D21),
            surfaceContainerHigh = Color(0xFF26272C),
            surfaceContainerHighest = Color(0xFF313238),
            surfaceContainerLow = Color(0xFF17181C),
            surfaceContainerLowest = Color(0xFF0A0B0E),
            primaryFixed = primaryFixed,
            primaryFixedDim = primaryFixedDim,
            onPrimaryFixed = onPrimaryFixed,
            onPrimaryFixedVariant = onPrimaryFixedVariant,
            secondaryFixed = secondaryFixed,
            secondaryFixedDim = secondaryFixedDim,
            onSecondaryFixed = onSecondaryFixed,
            onSecondaryFixedVariant = onSecondaryFixedVariant,
            tertiaryFixed = tertiaryFixed,
            tertiaryFixedDim = tertiaryFixedDim,
            onTertiaryFixed = onTertiaryFixed,
            onTertiaryFixedVariant = onTertiaryFixedVariant,
        )
    } else {
        val primary = hslColor(seed.hue, primarySaturation, 0.27f)
        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = hslColor(seed.hue, primarySaturation * 0.48f, 0.90f),
            onPrimaryContainer = hslColor(seed.hue, primarySaturation * 0.72f, 0.14f),
            inversePrimary = hslColor(seed.hue, primarySaturation, 0.78f),
            secondary = hslColor(secondaryHue, primarySaturation * 0.58f, 0.27f),
            onSecondary = Color.White,
            secondaryContainer = hslColor(secondaryHue, primarySaturation * 0.34f, 0.90f),
            onSecondaryContainer = hslColor(secondaryHue, primarySaturation * 0.44f, 0.14f),
            tertiary = hslColor(tertiaryHue, primarySaturation * 0.66f, 0.27f),
            onTertiary = Color.White,
            tertiaryContainer = hslColor(tertiaryHue, primarySaturation * 0.38f, 0.90f),
            onTertiaryContainer = hslColor(tertiaryHue, primarySaturation * 0.48f, 0.14f),
            background = Color(0xFFFAF8FC),
            onBackground = Color(0xFF1C1B1F),
            surface = Color(0xFFFAF8FC),
            onSurface = Color(0xFF1C1B1F),
            surfaceVariant = Color(0xFFE6E1E8),
            onSurfaceVariant = Color(0xFF48464E),
            surfaceTint = primary,
            inverseSurface = Color(0xFF313034),
            inverseOnSurface = Color(0xFFF4F0F5),
            error = Color(0xFFBA1A1A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF410002),
            outline = Color(0xFF79767F),
            outlineVariant = Color(0xFFCAC5CD),
            scrim = Color.Black,
            surfaceBright = Color(0xFFFAF8FC),
            surfaceDim = Color(0xFFDBD8DD),
            surfaceContainer = Color(0xFFEEEBF0),
            surfaceContainerHigh = Color(0xFFE8E5EA),
            surfaceContainerHighest = Color(0xFFE2DFE4),
            surfaceContainerLow = Color(0xFFF4F1F6),
            surfaceContainerLowest = Color.White,
            primaryFixed = primaryFixed,
            primaryFixedDim = primaryFixedDim,
            onPrimaryFixed = onPrimaryFixed,
            onPrimaryFixedVariant = onPrimaryFixedVariant,
            secondaryFixed = secondaryFixed,
            secondaryFixedDim = secondaryFixedDim,
            onSecondaryFixed = onSecondaryFixed,
            onSecondaryFixedVariant = onSecondaryFixedVariant,
            tertiaryFixed = tertiaryFixed,
            tertiaryFixedDim = tertiaryFixedDim,
            onTertiaryFixed = onTertiaryFixed,
            onTertiaryFixedVariant = onTertiaryFixedVariant,
        )
    }
}

private data class Hsl(val hue: Float, val saturation: Float)

private fun rgbToHsl(red: Float, green: Float, blue: Float): Hsl {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val delta = max - min
    val lightness = (max + min) / 2f
    if (delta == 0f) return Hsl(0f, 0f)
    val saturation = delta / (1f - kotlin.math.abs(2f * lightness - 1f))
    val hue = when (max) {
        red -> 60f * (((green - blue) / delta) % 6f)
        green -> 60f * (((blue - red) / delta) + 2f)
        else -> 60f * (((red - green) / delta) + 4f)
    }
    return Hsl(wrapHue(hue), saturation)
}

private fun hslColor(hue: Float, saturation: Float, lightness: Float): Color {
    val chroma = (1f - kotlin.math.abs(2f * lightness - 1f)) * saturation
    val segment = wrapHue(hue) / 60f
    val intermediate = chroma * (1f - kotlin.math.abs(segment % 2f - 1f))
    val match = lightness - chroma / 2f
    return when (segment.toInt()) {
        0 -> Color(chroma + match, intermediate + match, match)
        1 -> Color(intermediate + match, chroma + match, match)
        2 -> Color(match, chroma + match, intermediate + match)
        3 -> Color(match, intermediate + match, chroma + match)
        4 -> Color(intermediate + match, match, chroma + match)
        else -> Color(chroma + match, match, intermediate + match)
    }
}

private fun wrapHue(hue: Float): Float = ((hue % 360f) + 360f) % 360f

val LocalMjEffectMode = staticCompositionLocalOf { MjEffectMode.FROSTED }
val LocalMjMotionEnabled = staticCompositionLocalOf { true }


private val DefaultMjTypography = Typography()
private val MjTypography = Typography(
    headlineSmall = DefaultMjTypography.headlineSmall.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleLarge = DefaultMjTypography.titleLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleMedium = DefaultMjTypography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleSmall = DefaultMjTypography.titleSmall.copy(letterSpacing = 0.sp),
    bodyLarge = DefaultMjTypography.bodyLarge.copy(letterSpacing = 0.sp),
    bodyMedium = DefaultMjTypography.bodyMedium.copy(letterSpacing = 0.sp),
    bodySmall = DefaultMjTypography.bodySmall.copy(letterSpacing = 0.sp),
    labelLarge = DefaultMjTypography.labelLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    labelMedium = DefaultMjTypography.labelMedium.copy(letterSpacing = 0.sp),
    labelSmall = DefaultMjTypography.labelSmall.copy(letterSpacing = 0.sp),
)
@Composable
fun MjGalleryTheme(
    preferences: MjVisualPreferences = MjVisualPreferences(),
    motionEnabled: Boolean = true,
    dynamicColorSchemeOverride: ColorScheme? = null,
    content: @Composable () -> Unit,
) {
    val dark = when (preferences.theme) {
        MjThemeMode.SYSTEM -> isSystemInDarkTheme()
        MjThemeMode.LIGHT -> false
        MjThemeMode.DARK -> true
    }
    val colors = resolveColorScheme(
        palette = preferences.palette,
        pinnedSeedArgb = preferences.pinnedPaletteSeedArgb,
        dark = dark,
        dynamicColorSchemeOverride = dynamicColorSchemeOverride,
    )
    androidx.compose.runtime.CompositionLocalProvider(
        LocalMjEffectMode provides preferences.effect,
        LocalMjMotionEnabled provides motionEnabled,
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = MjTypography,
            shapes = MjShapes,
            content = content,
        )
    }
}

@Composable
private fun resolveColorScheme(
    palette: MjPalette,
    pinnedSeedArgb: Long,
    dark: Boolean,
    dynamicColorSchemeOverride: ColorScheme?,
): ColorScheme {
    if (palette == MjPalette.DYNAMIC) {
        dynamicColorSchemeOverride?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val context = LocalContext.current
            return remember(context, dark) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
        }
    }
    return remember(pinnedSeedArgb, dark) { resolvePinnedColorScheme(pinnedSeedArgb, dark) }
}
