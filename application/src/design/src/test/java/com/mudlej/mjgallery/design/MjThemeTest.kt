package com.mudlej.mjgallery.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MjThemeTest {
    @Test
    fun `supported seeds create stable distinct schemes in bright and dim themes`() {
        for (dark in listOf(false, true)) {
            val schemes = supportedSeeds.map { resolvePinnedColorScheme(it, dark) }

            assertEquals(
                schemes.map(::fingerprint),
                supportedSeeds.map { fingerprint(resolvePinnedColorScheme(it, dark)) },
            )
            assertEquals(schemes.size, schemes.map { it.primary.value }.distinct().size)
            assertEquals(schemes.size, schemes.map { it.primaryContainer.value }.distinct().size)
        }

        val violetLight = resolvePinnedColorScheme(supportedSeeds.first(), dark = false)
        val violetDark = resolvePinnedColorScheme(supportedSeeds.first(), dark = true)
        assertNotEquals(violetLight.primary, violetDark.primary)
        assertNotEquals(violetLight.background, violetDark.background)
    }

    @Test
    fun `supported seed schemes keep every content role contrast safe`() {
        supportedSeeds.forEach { seed ->
            listOf(false, true).forEach { dark ->
                val scheme = resolvePinnedColorScheme(seed, dark)
                assertAccessiblePairs(scheme, "seed=${seed.toString(16)}, dark=$dark")
            }
        }
    }

    @Test
    fun `visual preferences retain an exact unsigned seed across recreation`() {
        supportedSeeds.forEach { seed ->
            val original = MjVisualPreferences(
                theme = MjThemeMode.DARK,
                palette = MjPalette.PINNED,
                pinnedPaletteSeedArgb = seed,
                effect = MjEffectMode.FROSTED,
            )

            assertEquals(original, original.copy())
            assertEquals(seed, original.copy().pinnedPaletteSeedArgb)
        }
    }

    private fun fingerprint(scheme: ColorScheme) = listOf(
        scheme.primary.value,
        scheme.onPrimary.value,
        scheme.primaryContainer.value,
        scheme.onPrimaryContainer.value,
        scheme.secondary.value,
        scheme.tertiary.value,
        scheme.background.value,
        scheme.onBackground.value,
    )

    private fun assertAccessiblePairs(scheme: ColorScheme, context: String) {
        val pairs = listOf(
            "primary" to (scheme.primary to scheme.onPrimary),
            "primaryContainer" to (scheme.primaryContainer to scheme.onPrimaryContainer),
            "secondary" to (scheme.secondary to scheme.onSecondary),
            "secondaryContainer" to (scheme.secondaryContainer to scheme.onSecondaryContainer),
            "tertiary" to (scheme.tertiary to scheme.onTertiary),
            "tertiaryContainer" to (scheme.tertiaryContainer to scheme.onTertiaryContainer),
            "background" to (scheme.background to scheme.onBackground),
            "surface" to (scheme.surface to scheme.onSurface),
            "surfaceVariant" to (scheme.surfaceVariant to scheme.onSurfaceVariant),
            "surfaceContainerLowest" to (scheme.surfaceContainerLowest to scheme.onSurface),
            "surfaceContainerLow" to (scheme.surfaceContainerLow to scheme.onSurface),
            "surfaceContainer" to (scheme.surfaceContainer to scheme.onSurface),
            "surfaceContainerHigh" to (scheme.surfaceContainerHigh to scheme.onSurface),
            "surfaceContainerHighest" to (scheme.surfaceContainerHighest to scheme.onSurface),
            "inverseSurface" to (scheme.inverseSurface to scheme.inverseOnSurface),
            "primaryFixed" to (scheme.primaryFixed to scheme.onPrimaryFixed),
            "primaryFixedVariant" to (scheme.primaryFixedDim to scheme.onPrimaryFixedVariant),
            "secondaryFixed" to (scheme.secondaryFixed to scheme.onSecondaryFixed),
            "secondaryFixedVariant" to (scheme.secondaryFixedDim to scheme.onSecondaryFixedVariant),
            "tertiaryFixed" to (scheme.tertiaryFixed to scheme.onTertiaryFixed),
            "tertiaryFixedVariant" to (scheme.tertiaryFixedDim to scheme.onTertiaryFixedVariant),
            "error" to (scheme.error to scheme.onError),
            "errorContainer" to (scheme.errorContainer to scheme.onErrorContainer),
        )
        pairs.forEach { (role, colors) ->
            val ratio = contrastRatio(colors.first, colors.second)
            assertTrue(ratio >= MINIMUM_TEXT_CONTRAST, "$context, role=$role, ratio=$ratio")
        }
    }

    private fun contrastRatio(first: Color, second: Color): Double {
        val light = max(luminance(first), luminance(second))
        val dark = min(luminance(first), luminance(second))
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(color: Color): Double =
        0.2126 * linearize(color.red) + 0.7152 * linearize(color.green) + 0.0722 * linearize(color.blue)

    private fun linearize(component: Float): Double {
        val value = component.toDouble()
        return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }

    private companion object {
        const val MINIMUM_TEXT_CONTRAST = 4.5
        val supportedSeeds = listOf(0xff6750a4L, 0xff006874L, 0xff386a20L, 0xff984061L)
    }
}
