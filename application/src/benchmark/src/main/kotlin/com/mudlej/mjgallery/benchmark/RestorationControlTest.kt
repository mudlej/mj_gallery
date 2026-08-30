package com.mudlej.mjgallery.benchmark

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
internal annotation class RestorationDeviceControl

@RestorationDeviceControl
@RunWith(AndroidJUnit4::class)
class RestorationControlTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var targetPackage: String

    @Before
    fun readTargetPackage() {
        targetPackage = InstrumentationRegistry.getArguments()
            .getString(TARGET_PACKAGE_ARGUMENT)
            ?.takeIf(TARGET_PACKAGE_PATTERN::matches)
            ?: throw AssertionError("Host did not provide a valid restoration target package")
    }

    @Test
    fun seedSettingsOverMemoriesAndBackgroundTask() {
        assertEquals("Success", device.executeShellCommand("pm clear $targetPackage").trim())
        device.executeShellCommand("cmd locale set-app-locales $targetPackage --user 0 --locales en")
        startTarget()
        click(MEMORIES)
        waitUntilSelected(MEMORIES)
        click(SETTINGS)
        waitFor(SETTINGS)
        click(APPEARANCE)
        waitFor(APPEARANCE)
        click(DARK)
        waitUntilSelected(DARK)
        click(FOREST)
        waitUntilSelected(FOREST)
        click(ARABIC)
        waitForArabicAppearanceTitle()
        listOf(ARABIC, DARK, FOREST).forEach(::waitUntilSelected)

        device.pressHome()
        assertTrue(
            "Seeded target task did not reach the background",
            device.wait(Until.gone(By.pkg(targetPackage)), TIMEOUT_MILLIS),
        )
    }

    @Test
    fun verifySettingsOverMemoriesRestored() {
        val expectedMinimum = InstrumentationRegistry.getArguments()
            .getString(EXPECTED_MIN_VERSION_ARGUMENT)
            ?.toLongOrNull()
            ?: 1L
        val installedVersion = instrumentation.context.packageManager
            .getPackageInfo(targetPackage, 0)
            .longVersionCode
        assertTrue(
            "Installed target version $installedVersion is below $expectedMinimum",
            installedVersion >= expectedMinimum,
        )

        startTarget()
        waitForArabicAppearanceTitle()
        listOf(ARABIC, DARK, FOREST).forEach(::waitUntilSelected)
        device.pressBack()
        waitFor(SETTINGS)
        device.pressBack()
        waitForRootNavigation()
        waitUntilSelected(MEMORIES)
        assertEquals(targetPackage, device.currentPackageName)
    }

    private fun startTarget() {
        val launchIntent = instrumentation.context.packageManager
            .getLaunchIntentForPackage(targetPackage)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        assertNotNull("Target package did not expose a launcher Activity", launchIntent)
        instrumentation.context.startActivity(launchIntent)
        assertTrue(
            "Target package did not reach the foreground",
            device.wait(Until.hasObject(By.pkg(targetPackage)), TIMEOUT_MILLIS),
        )
        device.waitForIdle()
    }

    private fun click(text: LocalizedText) {
        val node = findWithScrolling(text)
        assertNotNull("Target did not expose ${text.english} / ${text.arabic}", node)
        val target = clickableAncestor(node!!)
        assertNotNull("${text.english} / ${text.arabic} did not expose a click action", target)
        target!!.click()
        device.waitForIdle()
    }

    private fun waitFor(text: LocalizedText) {
        assertNotNull(
            "Target did not expose ${text.english} / ${text.arabic}",
            device.wait(Until.findObject(text.selector), TIMEOUT_MILLIS),
        )
    }

    private fun waitForArabicAppearanceTitle() {
        assertTrue(
            "Target did not apply its Arabic locale to Appearance chrome",
            device.wait(Until.hasObject(By.text(ARABIC_APPEARANCE_TITLE)), TIMEOUT_MILLIS),
        )
    }

    private fun waitForRootNavigation() {
        assertTrue(
            "Target did not restore its root navigation",
            device.wait(Until.hasObject(ROOT_NAVIGATION_SELECTOR), TIMEOUT_MILLIS),
        )
    }

    private fun waitUntilSelected(text: LocalizedText) {
        findWithScrolling(text)
        repeat(40) {
            if (device.findObjects(text.selector)
                    .mapNotNull(::selectableAncestor)
                    .any { it.isSelected || it.isChecked }
            ) {
                return
            }
            Thread.sleep(250)
        }
        throw AssertionError("${text.english} / ${text.arabic} never exposed selected semantics")
    }

    private fun findWithScrolling(text: LocalizedText): UiObject2? {
        device.findObject(text.selector)?.let { return it }
        val initialScrollables = device.findObjects(By.scrollable(true))
        repeat(8) {
            initialScrollables.forEach { runCatching { it.scroll(Direction.UP, 0.9f) } }
            device.waitForIdle()
        }
        repeat(12) {
            device.findObject(text.selector)?.let { return it }
            val scrollables = device.findObjects(By.scrollable(true))
            if (scrollables.isEmpty()) return null
            scrollables.forEach { runCatching { it.scroll(Direction.DOWN, 0.75f) } }
            device.waitForIdle()
        }
        return device.findObject(text.selector)
    }

    private fun clickableAncestor(node: UiObject2): UiObject2? {
        var current: UiObject2? = node
        repeat(6) {
            if (current?.isClickable == true) return current
            current = runCatching { current?.parent }.getOrNull()
        }
        return null
    }

    private fun selectableAncestor(node: UiObject2): UiObject2? {
        var current: UiObject2? = node
        repeat(6) {
            val candidate = current ?: return null
            if (candidate.isFocusable && (candidate.isClickable || candidate.isSelected || candidate.isChecked)) {
                return candidate
            }
            current = runCatching { candidate.parent }.getOrNull()
        }
        return null
    }

    private class LocalizedText(val english: String, val arabic: String) {
        val selector = By.text(Pattern.compile("^(?:${Pattern.quote(english)}|${Pattern.quote(arabic)})$"))
    }

    private companion object {
        const val TARGET_PACKAGE_ARGUMENT = "mjTargetPackage"
        const val EXPECTED_MIN_VERSION_ARGUMENT = "mjExpectedMinVersionCode"
        const val TIMEOUT_MILLIS = 10_000L
        val TARGET_PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
        val ROOT_NAVIGATION_SELECTOR = By.desc(
            Pattern.compile("^(?:Main destinations|الوجهات الرئيسية)$"),
        )
        val MEMORIES = LocalizedText("Memories", "الذكريات")
        val SETTINGS = LocalizedText("Settings", "الإعدادات")
        val APPEARANCE = LocalizedText("Appearance", "المظهر")
        const val ARABIC_APPEARANCE_TITLE = "المظهر"
        val DARK = LocalizedText("Dark", "داكن")
        val FOREST = LocalizedText("Forest", "غابي")
        val ARABIC = LocalizedText("العربية", "العربية")
    }
}
