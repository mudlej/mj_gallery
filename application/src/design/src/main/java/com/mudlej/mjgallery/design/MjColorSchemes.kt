package com.mudlej.mjgallery.design

import androidx.compose.material3.ColorScheme

internal class ReviewedColorSchemePair(
    val light: ColorScheme,
    val dark: ColorScheme,
) {
    fun resolve(dark: Boolean): ColorScheme = if (dark) this.dark else light
}

internal val ReviewedNamedColorSchemes = linkedMapOf(
    MjPalette.VIOLET to ReviewedColorSchemePair(VioletLightColorScheme, VioletDarkColorScheme),
    MjPalette.INDIGO to ReviewedColorSchemePair(IndigoLightColorScheme, IndigoDarkColorScheme),
    MjPalette.BLUE to ReviewedColorSchemePair(BlueLightColorScheme, BlueDarkColorScheme),
    MjPalette.OCEAN to ReviewedColorSchemePair(OceanLightColorScheme, OceanDarkColorScheme),
    MjPalette.TEAL to ReviewedColorSchemePair(TealLightColorScheme, TealDarkColorScheme),
    MjPalette.FOREST to ReviewedColorSchemePair(ForestLightColorScheme, ForestDarkColorScheme),
    MjPalette.LIME to ReviewedColorSchemePair(LimeLightColorScheme, LimeDarkColorScheme),
    MjPalette.AMBER to ReviewedColorSchemePair(AmberLightColorScheme, AmberDarkColorScheme),
    MjPalette.ORANGE to ReviewedColorSchemePair(OrangeLightColorScheme, OrangeDarkColorScheme),
    MjPalette.RED to ReviewedColorSchemePair(RedLightColorScheme, RedDarkColorScheme),
    MjPalette.ROSE to ReviewedColorSchemePair(RoseLightColorScheme, RoseDarkColorScheme),
)
