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
    fun `every text style uses the bundled face and Arabic drops letter spacing`() {
        val standard = Typography()
        val english = resolveTypography("en")
        val arabic = resolveTypography("ar")
        val styles: List<(Typography) -> androidx.compose.ui.text.TextStyle> = listOf(
            { it.displayLarge }, { it.displayMedium }, { it.displaySmall },
            { it.headlineLarge }, { it.headlineMedium }, { it.headlineSmall },
            { it.titleLarge }, { it.titleMedium }, { it.titleSmall },
            { it.bodyLarge }, { it.bodyMedium }, { it.bodySmall },
            { it.labelLarge }, { it.labelMedium }, { it.labelSmall },
            { it.displayLargeEmphasized }, { it.displayMediumEmphasized }, { it.displaySmallEmphasized },
            { it.headlineLargeEmphasized }, { it.headlineMediumEmphasized }, { it.headlineSmallEmphasized },
            { it.titleLargeEmphasized }, { it.titleMediumEmphasized }, { it.titleSmallEmphasized },
            { it.bodyLargeEmphasized }, { it.bodyMediumEmphasized }, { it.bodySmallEmphasized },
            { it.labelLargeEmphasized }, { it.labelMediumEmphasized }, { it.labelSmallEmphasized },
        )
        styles.forEach { style ->
            assertSame(MjDisplayFont, style(english).fontFamily)
            assertSame(MjDisplayFont, style(arabic).fontFamily)
            assertEquals(style(standard).fontSize, style(english).fontSize)
            assertEquals(style(standard).lineHeight, style(english).lineHeight)
            assertEquals(0.sp, style(arabic).letterSpacing)
        }
        val stripEnglish = navigationLabelStyle(english)
        val stripArabic = navigationLabelStyle(arabic)
        assertSame(MjDisplayFont, stripEnglish.fontFamily)
        assertSame(MjDisplayFont, stripArabic.fontFamily)
        assertEquals(0.sp, stripArabic.letterSpacing)
        assertEquals(english.labelMedium.letterSpacing, stripEnglish.letterSpacing)
        assertNotEquals(0.sp, english.bodyLarge.letterSpacing)
        assertTrue(english.displaySmallEmphasized.fontWeight!!.weight > english.displaySmall.fontWeight!!.weight)
    }

    @Test
    fun `seek bar inactive tracks keep three to one contrast`() {
        namedSchemes.forEach { (name, scheme) ->
            val track = compositeOver(scheme.primary.copy(alpha = MjSeekTrackInactiveAlpha), scheme.surface)
            val ratio = contrastRatio(track, scheme.surface)
            assertTrue(ratio >= MINIMUM_NON_TEXT_CONTRAST, "$name inactive seek track ratio=$ratio")
        }
        val scrim = compositeOver(Color.Black.copy(alpha = 0.6f), Color.White)
        val track = compositeOver(Color.White.copy(alpha = MjSeekScrimTrackInactiveAlpha), scrim)
        val ratio = contrastRatio(track, scrim)
        assertTrue(ratio >= MINIMUM_NON_TEXT_CONTRAST, "viewer scrim seek track ratio=$ratio")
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

    private fun compositeOver(foreground: Color, background: Color): Color {
        val alpha = foreground.alpha
        return Color(
            red = foreground.red * alpha + background.red * (1f - alpha),
            green = foreground.green * alpha + background.green * (1f - alpha),
            blue = foreground.blue * alpha + background.blue * (1f - alpha),
            alpha = 1f,
        )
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
        const val MINIMUM_NON_TEXT_CONTRAST = 3.0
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
            "VioletLight" to "cdc429bde127a245a7f4105efbe2e097d85fd6f7a72d576946ea584d80d04d36",
            "VioletDark" to "cf0683539383682c0e3abf5e42f4e05d5ff3ec946d00d37077219ac32fdb9931",
            "IndigoLight" to "15a6dc1ba351d464511463da43e3ebaeec617abcfa76e4562e2e63369314ec7e",
            "IndigoDark" to "8d1694a9c92900922d0e0babcb1e38f6a1fdc84d59860f5df9238bad5327c535",
            "BlueLight" to "f317d021b96e9949e7a682901672f96f5cfbf54cd8724ca6deb6aa85b25aea4f",
            "BlueDark" to "7df4da75f5c1ee066a19862d1a39efbe9b094f3f3d73f2f0b0c52b10f9669f73",
            "OceanLight" to "832687e84641c0fc290027d1a4f691cc24d9011486bb84b359cbdf141e5a35f4",
            "OceanDark" to "e6dc5b352ce8a2b22f4a0527219e82300b85f482748064a96c6ccdfaf286bfa9",
            "TealLight" to "f390d42cbdbed75f94a07efd2fa96c6b1f6c5f3e494f5baa67cc8178dba779ad",
            "TealDark" to "343d37ec4dcf64897f1fe45cf6090cfd6458c4db5a66d3e97ac2177e081a85bd",
            "ForestLight" to "0fc1cc8a5f475af39af63482a57ed286a910b948315513723401ae1b01028abd",
            "ForestDark" to "f3db8275e2f758861f76631dc16e07495e901fe8deec465ab66cfda9fbdbd333",
            "LimeLight" to "2ec8dd4a0a8e785c35739b760407b182df599e9d162d64c1d27a6632b1e80315",
            "LimeDark" to "cc65cb2b847517a33a1358f6c1c87b5b956c2a08ca3c0756607eaf457ecd8b7e",
            "AmberLight" to "1b22ed2cb7e7d76d02025ff6b34f2b7f0ff345609891b9deff45d4653d2768a0",
            "AmberDark" to "148b7f5c56625a2785b39151b5180d254e4ee01d8c36d20a4bd57f73d710754c",
            "OrangeLight" to "2f7ea54a58c4be59e0dd89318534f8b9a9fbd44754a5c64e1795ceab08fb892e",
            "OrangeDark" to "285d3d2d332faf189f70bc7af6833470b5d509c71de70503d4b8ef25a72c4e13",
            "RedLight" to "de8ef76094253bbec8d3924e26a0c2463151b9609a728cc6ef1a684149420aee",
            "RedDark" to "4d0ac54826ccf7d14e6a58dde55183fd645cc5b8a717d04c6f124024ed4c6868",
            "RoseLight" to "d7e709be3fc53eaa5059cad596a48e6abed565804168ae73621ca5c32cb40235",
            "RoseDark" to "8b2698165a7320b99d68b4cc90f187dedd5f398c3e81be017e765980ec537534",
        )
    }
}
