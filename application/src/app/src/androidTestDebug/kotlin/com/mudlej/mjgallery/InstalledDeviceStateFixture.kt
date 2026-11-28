package com.mudlej.mjgallery

import android.os.Build
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal class InstalledDeviceStateFixture(
    private val ui: InstalledUiFixture,
) : AutoCloseable {
    private val originalFontScale = ui.setting("system", "font_scale")
    private val originalAnimationScales = ANIMATION_KEYS.associateWith { ui.setting("global", it) }
    private val originalAccelerometerRotation = ui.setting("system", "accelerometer_rotation")
    private val originalUserRotation = ui.setting("system", "user_rotation")
    private val originalAccessibilityEnabled = ui.setting("secure", "accessibility_enabled")
    private val originalAccessibilityServices = ui.setting("secure", "enabled_accessibility_services")
    private val originalAppLocales = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        externalAppLocales()
    } else {
        ""
    }
    private val originalSizeOverride = Regex("""Override size: (\d+x\d+)""")
        .find(ui.shell("wm size"))?.groupValues?.get(1)
    private val originalDensityOverride = Regex("""Override density: (\d+)""")
        .find(ui.shell("wm density"))?.groupValues?.get(1)

    fun setZeroAnimations() {
        ANIMATION_KEYS.forEach { ui.putSetting("global", it, "0") }
    }

    fun externalAppLocales(): String {
        assertTrue("Platform App Languages are unavailable below API 33", Build.VERSION.SDK_INT >= 33)
        val output = ui.shell("cmd locale get-app-locales $DEBUG_PACKAGE --user 0")
        val tags = Regex("""\[([^\]]*)]""").findAll(output).lastOrNull()?.groupValues?.get(1)?.trim()
            ?: throw AssertionError("Could not parse platform App Languages from: $output")
        normalizedLocaleTags(tags)
        return tags
    }

    fun setExternalAppLocales(tags: String) {
        assertTrue("Platform App Languages are unavailable below API 33", Build.VERSION.SDK_INT >= 33)
        val normalized = normalizedLocaleTags(tags)
        val localeArgument = normalized.takeIf(String::isNotEmpty)?.let { " --locales $it" }.orEmpty()
        ui.shell("cmd locale set-app-locales $DEBUG_PACKAGE --user 0$localeArgument")
    }

    fun normalizedLocaleTags(tags: String): String {
        val compact = tags.split(',').map(String::trim).filter(String::isNotEmpty).joinToString(",")
        assertTrue(
            "Unsafe or malformed platform locale list '$tags'",
            compact.matches(Regex("""[A-Za-z0-9-]*(,[A-Za-z0-9-]+)*""")),
        )
        return compact.lowercase(Locale.ROOT)
    }

    override fun close() {
        val failures = mutableListOf<Throwable>()
        fun restore(block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                failures += failure
            }
        }
        restore { ui.shell("wm user-rotation free") }
        restore { ui.putSetting("system", "accelerometer_rotation", originalAccelerometerRotation) }
        restore { ui.putSetting("system", "user_rotation", originalUserRotation) }
        restore { ui.shell(originalSizeOverride?.let { "wm size $it" } ?: "wm size reset") }
        restore { ui.shell(originalDensityOverride?.let { "wm density $it" } ?: "wm density reset") }
        restore { ui.putSetting("system", "font_scale", originalFontScale) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) restore {
            setExternalAppLocales(originalAppLocales)
            assertEquals(
                "Platform App Languages restoration was not authoritative",
                normalizedLocaleTags(originalAppLocales),
                normalizedLocaleTags(externalAppLocales()),
            )
        }
        originalAnimationScales.forEach { (key, value) -> restore { ui.putSetting("global", key, value) } }
        restore { ui.putSetting("secure", "enabled_accessibility_services", originalAccessibilityServices) }
        restore { ui.putSetting("secure", "accessibility_enabled", originalAccessibilityEnabled) }
        if (failures.isNotEmpty()) throw AssertionError("Device state restoration failed").also { combined ->
            failures.forEach(combined::addSuppressed)
        }
    }
}
