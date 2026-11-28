package com.mudlej.mjgallery

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

internal class InstalledUiFixture(
    preserveAccessibilityServices: Boolean = false,
) : AutoCloseable {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val configurator = Configurator.getInstance()
    private val originalFlags = configurator.uiAutomationFlags
    private val flags = if (preserveAccessibilityServices) {
        originalFlags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
    } else {
        originalFlags
    }
    val automation: UiAutomation
    val device: UiDevice

    init {
        configurator.setUiAutomationFlags(flags)
        automation = instrumentation.getUiAutomation(flags)
        device = UiDevice.getInstance(instrumentation)
    }

    fun shell(command: String): String {
        val output = device.executeShellCommand(command)
        check(!output.contains("error", ignoreCase = true) && !output.contains("denied", ignoreCase = true)) {
            "Device rejected '$command': $output"
        }
        return output
    }

    fun setting(namespace: String, key: String): String = shell("settings get $namespace $key").trim()

    fun putSetting(namespace: String, key: String, value: String) {
        shell(if (value == "null" || value.isEmpty()) {
            "settings delete $namespace $key"
        } else {
            "settings put $namespace $key $value"
        })
    }

    fun waitForText(text: String, timeout: Long = CONTROL_TIMEOUT_MILLIS): UiObject2 =
        device.wait(Until.findObject(By.text(text)), timeout)
            ?: throw AssertionError("Text '$text' did not become visible")

    fun waitForAnyText(vararg labels: String): UiObject2 {
        repeat(40) {
            labels.forEach { label -> device.findObject(By.text(label))?.let { return it } }
            SystemClock.sleep(250)
        }
        throw AssertionError("None of ${labels.toList()} became visible")
    }

    fun waitForNonSelectableTitle(text: String): UiObject2 {
        repeat(40) {
            device.findObjects(By.text(text)).firstOrNull { node ->
                runCatching { selectableAncestor(node) == null && !node.visibleBounds.isEmpty }.getOrDefault(false)
            }?.let { return it }
            SystemClock.sleep(250)
        }
        throw AssertionError("Non-selectable title '$text' did not become visible")
    }

    fun waitForAnyActionableText(vararg labels: String): UiObject2 =
        findAnyActionableText(CONTROL_TIMEOUT_MILLIS, *labels)
            ?: throw AssertionError("None of ${labels.toList()} exposed an actionable parent")

    fun waitForAnySelectableText(vararg labels: String): UiObject2 {
        repeat(40) {
            labels.forEach { label ->
                device.findObjects(By.text(label)).forEach { node ->
                    selectableAncestor(node)?.let { return it }
                }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("None of ${labels.toList()} exposed selectable semantics")
    }

    fun findAnyActionableText(timeout: Long, vararg labels: String): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            labels.forEach { label ->
                device.findObjects(By.text(label)).forEach { node ->
                    clickableAncestor(node)?.let { return it }
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    fun clickableAncestor(node: UiObject2): UiObject2? {
        var candidate: UiObject2? = node
        repeat(6) {
            val current = candidate ?: return null
            if (runCatching { current.isClickable }.getOrDefault(false)) return current
            candidate = runCatching { current.parent }.getOrNull()
        }
        return null
    }

    fun selectableAncestor(node: UiObject2): UiObject2? {
        var candidate: UiObject2? = node
        repeat(5) {
            val current = candidate ?: return null
            val selectable = runCatching {
                current.isFocusable && (current.isClickable || current.isSelected || current.isChecked)
            }.getOrElse { return null }
            if (selectable) return current
            candidate = runCatching { current.parent }.getOrElse { return null }
        }
        return null
    }

    fun selectableNodes(text: String): List<UiObject2> = device.findObjects(By.text(text))
        .mapNotNull(::selectableAncestor)
        .distinctBy { it.visibleBounds }

    fun selectableNode(text: String): UiObject2 = selectableNodes(text).firstOrNull()
        ?: throw AssertionError("Selectable parent for '$text' did not become visible")

    fun waitUntilSelected(text: String) {
        repeat(40) {
            if (selectableNodes(text).any { it.isSelected || it.isChecked }) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Node '$text' never exposed selected/checked semantics")
    }

    fun clickSelectableText(text: String) {
        repeat(40) {
            val nodes = selectableNodes(text)
            if (nodes.any { runCatching { it.isSelected || it.isChecked }.getOrDefault(false) }) return
            nodes.firstOrNull { runCatching { it.isClickable }.getOrDefault(false) }?.let { node ->
                node.click()
                device.waitForIdle()
                waitUntilSelected(text)
                return
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Selectable node '$text' did not become visible")
    }

    fun clickText(text: String) {
        val node = findVisible(text, 1_000) ?: findWithScrolling(text)
        assertNotNull("Text '$text' was not visible or reachable", node)
        clickTarget(requireNotNull(node)).click()
        device.waitForIdle()
    }

    fun clickTextAfterScrollSettles(text: String) {
        assertNotNull("Text '$text' was not visible or reachable", findVisible(text, 1_000) ?: findWithScrolling(text))
        device.waitForIdle()
        SystemClock.sleep(400)
        val node = findVisible(text, 2_000)
        assertNotNull("Text '$text' left the screen while the list settled", node)
        clickTarget(requireNotNull(node)).click()
        device.waitForIdle()
    }

    fun clickAnyText(vararg labels: String) {
        labels.forEach { label ->
            findVisible(label, 500)?.let { clickTarget(it).click(); device.waitForIdle(); return }
        }
        labels.forEach { label ->
            findWithScrolling(label)?.let { clickTarget(it).click(); device.waitForIdle(); return }
        }
        throw AssertionError("None of ${labels.toList()} was visible or reachable")
    }

    fun clickTarget(node: UiObject2): UiObject2 {
        var candidate: UiObject2? = node
        repeat(5) {
            val current = candidate ?: return node
            if (current.isClickable) return current
            candidate = current.parent
        }
        return node
    }

    fun findVisible(text: String, timeout: Long): UiObject2? =
        device.wait(Until.findObject(By.text(text)), timeout)

    fun findWithScrolling(text: String): UiObject2? {
        device.findObject(By.text(text))?.let { return it }
        runCatching {
            UiScrollable(UiSelector().scrollable(true)).apply { setAsVerticalList() }
                .scrollIntoView(UiSelector().text(text))
        }
        device.findObject(By.text(text))?.let { return it }
        repeat(16) {
            val bounds = largestScrollable()?.visibleBounds ?: return null
            if (!bounds.isEmpty) {
                device.swipe(bounds.centerX(), bounds.bottom - 2, bounds.centerX(), bounds.top + 2, 20)
                device.waitForIdle()
                device.findObject(By.text(text))?.let { return it }
            }
        }
        repeat(16) {
            val bounds = largestScrollable()?.visibleBounds ?: return null
            if (!bounds.isEmpty) {
                device.swipe(bounds.centerX(), bounds.top + 2, bounds.centerX(), bounds.bottom - 2, 20)
                device.waitForIdle()
                device.findObject(By.text(text))?.let { return it }
            }
        }
        return null
    }

    fun largestScrollable(): UiObject2? = device.findObjects(By.scrollable(true)).maxByOrNull { node ->
        runCatching { node.visibleBounds.let { it.width() * it.height() } }.getOrDefault(-1)
    }

    fun waitForOptionalTextToDisappear(text: String): Boolean {
        val appeared = device.wait(Until.hasObject(By.text(text)), 1_000)
        if (!appeared) return false
        assertTrue("Text '$text' did not disappear", device.wait(Until.gone(By.text(text)), EXPORT_TIMEOUT_MILLIS))
        return device.hasObject(By.text(text))
    }

    fun assertTextsReachableInCurrentScroll(labels: List<String>) {
        val remaining = labels.toMutableSet()
        repeat(24) {
            remaining.removeAll { label -> device.hasObject(By.text(label)) }
            if (remaining.isEmpty()) return
            val scrollable = largestScrollable()
                ?: throw AssertionError("Scrollable content disappeared while seeking $remaining")
            val bounds = runCatching { scrollable.visibleBounds }.getOrElse {
                throw AssertionError("Scrollable content became stale while seeking $remaining")
            }
            if (bounds.isEmpty) throw AssertionError("Scrollable content had invalid bounds $bounds while seeking $remaining")
            runCatching { scrollable.scroll(Direction.DOWN, 0.25f) }
            device.waitForIdle()
        }
        val visibleText = device.findObjects(By.clazz("android.widget.TextView"))
            .mapNotNull { node -> runCatching { node.text }.getOrNull() }
        throw AssertionError("Diagnostic export contract rows were not reachable: $remaining; visible=$visibleText")
    }

    fun navigationBounds(description: String = "Main destinations"): Rect =
        device.wait(Until.findObject(By.desc(description)), CONTROL_TIMEOUT_MILLIS)?.visibleBounds
            ?: throw AssertionError("Installed navigation region '$description' did not expose bounds")

    fun waitForRootNavigation(description: String = "Main destinations") {
        device.wait(Until.findObject(By.desc(description)), CONTROL_TIMEOUT_MILLIS)
            ?: throw AssertionError("Root navigation '$description' did not become actionable")
    }

    fun waitForAnyRootNavigation() {
        repeat(40) {
            if (device.hasObject(By.desc("Main destinations")) || device.hasObject(By.desc("الوجهات الرئيسية"))) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Installed root navigation did not become visible in either locale")
    }

    fun accessibilityAppRoot(): AccessibilityNodeInfo? {
        val activeRoot = automation.rootInActiveWindow
        return activeRoot?.takeIf { it.packageName?.toString() == DEBUG_PACKAGE }
            ?: automation.windows.asSequence().mapNotNull { it.root }
                .firstOrNull { it.packageName?.toString() == DEBUG_PACKAGE }
    }

    fun accessibilityNodesWithExactText(text: String): List<AccessibilityNodeInfo> {
        val root = accessibilityAppRoot() ?: return emptyList()
        val matches = mutableListOf<AccessibilityNodeInfo>()
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.text?.toString() == text) matches += node
            repeat(node.childCount) { index -> node.getChild(index)?.let(pending::addLast) }
        }
        return matches
    }

    fun clickAccessibilityText(text: String) {
        repeat(40) {
            accessibilityNodesWithExactText(text).forEach { node ->
                var candidate: AccessibilityNodeInfo? = node
                repeat(6) {
                    val current = candidate ?: return@repeat
                    if (current.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }) {
                        assertTrue("Accessibility click failed for '$text'", current.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        device.waitForIdle()
                        return
                    }
                    candidate = current.parent
                }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Text '$text' did not expose an accessibility click action")
    }

    fun waitForSettingsAction(): UiObject2 {
        val described = device.wait(
            Until.findObject(By.desc(Pattern.compile("^(?:Settings|الإعدادات)$"))),
            5_000,
        )
        return described?.let(::clickableAncestor) ?: waitForAnyActionableText("Settings", "الإعدادات")
    }

    override fun close() {
        configurator.setUiAutomationFlags(originalFlags)
    }
}

internal fun closeInstalledFixtures(vararg fixtures: Pair<String, AutoCloseable>) {
    val failures = mutableListOf<Throwable>()
    fixtures.forEach { (label, fixture) ->
        try {
            fixture.close()
        } catch (failure: Throwable) {
            failures += AssertionError("Failed to restore $label").apply { initCause(failure) }
        }
    }
    if (failures.isNotEmpty()) {
        throw AssertionError(
            failures.joinToString(prefix = "Fixture cleanup failed: ", separator = "; ") { it.message.orEmpty() },
        ).also { combined -> failures.forEach(combined::addSuppressed) }
    }
}
