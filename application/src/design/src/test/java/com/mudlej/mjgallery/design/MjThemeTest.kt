package com.mudlej.mjgallery.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Typography
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MjThemeTest {
    @Test
    fun `named schemes match verified official Material role fingerprints`() {
        assertEquals(
            MjPalette.entries.filterNot { it == MjPalette.DYNAMIC },
            ReviewedNamedColorSchemes.keys.toList(),
        )
        expectedFingerprints.forEach { (key, expected) ->
            assertEquals(expected, fingerprint(namedSchemes.getValue(key)), key)
        }
        listOf("Light", "Dark").forEach { mode ->
            assertEquals(
                11,
                namedSchemes.filterKeys { it.endsWith(mode) }.values.map(::fingerprint).distinct().size,
            )
        }
    }

    @Test
    fun `named schemes keep every declared content pair contrast safe`() {
        namedSchemes.forEach { (name, scheme) -> assertAccessiblePairs(scheme, name) }
    }

    @Test
    fun `theme mode resolves system and explicit choices deterministically`() {
        assertEquals(false, resolveDarkTheme(MjThemeMode.SYSTEM, systemDark = false))
        assertEquals(true, resolveDarkTheme(MjThemeMode.SYSTEM, systemDark = true))
        assertEquals(false, resolveDarkTheme(MjThemeMode.LIGHT, systemDark = false))
        assertEquals(false, resolveDarkTheme(MjThemeMode.LIGHT, systemDark = true))
        assertEquals(true, resolveDarkTheme(MjThemeMode.DARK, systemDark = false))
        assertEquals(true, resolveDarkTheme(MjThemeMode.DARK, systemDark = true))
    }

    @Test
    fun `standard typography remains untouched outside Arabic`() {
        val standard = Typography()
        val english = resolveTypography("en")
        val arabic = resolveTypography("ar")

        assertEquals(standard.bodyLarge, english.bodyLarge)
        assertEquals(standard.labelMedium, english.labelMedium)
        assertNotEquals(0.sp, english.bodyLarge.letterSpacing)
        assertEquals(0.sp, arabic.bodyLarge.letterSpacing)
        assertEquals(0.sp, arabic.labelMedium.letterSpacing)
    }

    @Test
    fun `dynamic uses Violet on API 30 and Android dynamic from API 31`() {
        val api30 = requireNotNull(resolveStaticPalette(MjPalette.DYNAMIC, sdkInt = 30))
        assertEquals(MjPalette.VIOLET, api30)
        assertSame(VioletLightColorScheme, resolveNamedColorScheme(api30, dark = false))
        assertSame(VioletDarkColorScheme, resolveNamedColorScheme(api30, dark = true))
        assertNull(resolveStaticPalette(MjPalette.DYNAMIC, sdkInt = 31))

        MjPalette.entries.filterNot { it == MjPalette.DYNAMIC }.forEach { palette ->
            assertEquals(palette, resolveStaticPalette(palette, sdkInt = 30))
            assertEquals(palette, resolveStaticPalette(palette, sdkInt = 31))
        }
    }

    private fun fingerprint(scheme: ColorScheme): String {
        val payload = roles(scheme).joinToString(separator = "") { color ->
            color.toArgb().toUInt().toString(16).uppercase().padStart(8, '0')
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private fun roles(scheme: ColorScheme): List<Color> = listOf(
        scheme.primary,
        scheme.onPrimary,
        scheme.primaryContainer,
        scheme.onPrimaryContainer,
        scheme.inversePrimary,
        scheme.secondary,
        scheme.onSecondary,
        scheme.secondaryContainer,
        scheme.onSecondaryContainer,
        scheme.tertiary,
        scheme.onTertiary,
        scheme.tertiaryContainer,
        scheme.onTertiaryContainer,
        scheme.background,
        scheme.onBackground,
        scheme.surface,
        scheme.onSurface,
        scheme.surfaceVariant,
        scheme.onSurfaceVariant,
        scheme.surfaceTint,
        scheme.inverseSurface,
        scheme.inverseOnSurface,
        scheme.error,
        scheme.onError,
        scheme.errorContainer,
        scheme.onErrorContainer,
        scheme.outline,
        scheme.outlineVariant,
        scheme.scrim,
        scheme.surfaceBright,
        scheme.surfaceDim,
        scheme.surfaceContainer,
        scheme.surfaceContainerHigh,
        scheme.surfaceContainerHighest,
        scheme.surfaceContainerLow,
        scheme.surfaceContainerLowest,
        scheme.primaryFixed,
        scheme.primaryFixedDim,
        scheme.onPrimaryFixed,
        scheme.onPrimaryFixedVariant,
        scheme.secondaryFixed,
        scheme.secondaryFixedDim,
        scheme.onSecondaryFixed,
        scheme.onSecondaryFixedVariant,
        scheme.tertiaryFixed,
        scheme.tertiaryFixedDim,
        scheme.onTertiaryFixed,
        scheme.onTertiaryFixedVariant,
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
        val namedSchemes = linkedMapOf(
            "VioletLight" to VioletLightColorScheme,
            "VioletDark" to VioletDarkColorScheme,
            "IndigoLight" to IndigoLightColorScheme,
            "IndigoDark" to IndigoDarkColorScheme,
            "BlueLight" to BlueLightColorScheme,
            "BlueDark" to BlueDarkColorScheme,
            "OceanLight" to OceanLightColorScheme,
            "OceanDark" to OceanDarkColorScheme,
            "TealLight" to TealLightColorScheme,
            "TealDark" to TealDarkColorScheme,
            "ForestLight" to ForestLightColorScheme,
            "ForestDark" to ForestDarkColorScheme,
            "LimeLight" to LimeLightColorScheme,
            "LimeDark" to LimeDarkColorScheme,
            "AmberLight" to AmberLightColorScheme,
            "AmberDark" to AmberDarkColorScheme,
            "OrangeLight" to OrangeLightColorScheme,
            "OrangeDark" to OrangeDarkColorScheme,
            "RedLight" to RedLightColorScheme,
            "RedDark" to RedDarkColorScheme,
            "RoseLight" to RoseLightColorScheme,
            "RoseDark" to RoseDarkColorScheme,
        )
        val expectedFingerprints = mapOf(
            "VioletLight" to "a039c9b6dac016f2da35cd3cc07af3305cd55fe05737d609d1289788a5d677c4",
            "VioletDark" to "b7ef83dfd9d8ad6b69b82a3bde4d3f6a8610353a993c682de3e4a6dc4eed32b9",
            "IndigoLight" to "fb4e4558b431b0b9d34ad7c1d0929398e404152e0ca7ea8e670bd50bd7e39a3b",
            "IndigoDark" to "492848cb9b64c7c76a6ea8a23ab26a0c97e0bccd8f775ef33dc3b61ee6ff5a9d",
            "BlueLight" to "4c6e8f2a2737745c0003791ff33bb48544cb6221b0ccd920d949d3def30e9892",
            "BlueDark" to "d1b6e9218fdf26eaf8d6f89f22445149056ca26db1ea51c7f4f5c620c1081517",
            "OceanLight" to "3afb59cb08d8399ba59228aa8cf915187e5e989c08912a00cd7148d50b60681c",
            "OceanDark" to "191d00ac41dff628f76725234645afcbecf201d7ed3f5aed91f84407652bd2fd",
            "TealLight" to "f9ec1fd9a5ab0d1663d8c3ae586349d4d1e6bb33b50070371de811e2fbee1ea2",
            "TealDark" to "ef9bc210d5a0a2b8ebadf53af0592b3614df78f89802bcde82df4b036da9d1c5",
            "ForestLight" to "772de0b5a6ca074c6b2d470924d8136d8d39483b39501addde7cd7e6b64df919",
            "ForestDark" to "018c47ce3f69e7cc6a07b90c7547c37ceb44911b3de07c40ec47ee0dac8d3068",
            "LimeLight" to "69053c397a18e5d3d6cd8e7a4f55d758b56cd688f0c2d09eae91f52d08c0a33c",
            "LimeDark" to "953b60cce350c5cb54cfdfbe66f14d5bf89c8585f68076571d03eec5fc11598f",
            "AmberLight" to "4e32cdacec57f94efd2c6787c11947a15bd0fccef828a29b3f673adc1a9a4905",
            "AmberDark" to "ec720070f109b6253a626b3994b4364774fabe8d7f4e2fdd8a4b3c9d17a153e7",
            "OrangeLight" to "c8589c81af0e9656c03b45f90a600568c8b3ba55a1d8a3e3d19b91bb99b9b8a8",
            "OrangeDark" to "50b3f719536db94ff6d996c9739b3e6daef940dc828ff6f5a340ae956f981f09",
            "RedLight" to "9fa3d8546e025313cc299f621143069e33eef390c652cc6496a2c45f7639b6d0",
            "RedDark" to "4f6ebbd59ba810a05994878e72324aad30f508325b8d335fee39a1e6b217682e",
            "RoseLight" to "6909ab8c533fa9c2b50337b947601dd20c084f5655bb6f3579eff508bbd69254",
            "RoseDark" to "5bc67608517fa1a03c1b06029c5aee69a41387d816b0ffff7af3c2b00549c4eb",
        )
    }
}
