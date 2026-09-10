package com.mudlej.mjgallery

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal class InstalledAccessibilityFixture(
    private val shell: InstalledShellFixture,
) {
    private val ui = shell.ui

    fun verifyExactServiceState() {
        val expectedEnabled = expectedAccessibilityComponents(EXPECTED_ENABLED_ACCESSIBILITY_SERVICES_ARGUMENT)
        val expectedBound = expectedAccessibilityComponents(EXPECTED_BOUND_ACCESSIBILITY_SERVICES_ARGUMENT)
        val manager = ui.instrumentation.targetContext.getSystemService(AccessibilityManager::class.java)
            ?: throw AssertionError("AccessibilityManager was unavailable")
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        var observedEnabled = emptySet<ComponentName>()
        var observedBound = emptySet<ComponentName>()
        do {
            observedEnabled = accessibilityComponents(
                ui.setting("secure", "enabled_accessibility_services"),
                "platform enabled accessibility-service setting",
            )
            observedBound = boundAccessibilityComponents(manager)
            if (observedEnabled == expectedEnabled && observedBound == expectedBound) return
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(
            "Accessibility services did not converge: expected enabled=${flattenedComponents(expectedEnabled)}, " +
                "bound=${flattenedComponents(expectedBound)}; observed enabled=${flattenedComponents(observedEnabled)}, " +
                "bound=${flattenedComponents(observedBound)}",
        )
    }

    fun verifyRealServiceIsActive() {
        val expectedComponentName = InstrumentationRegistry.getArguments()
            .getString(EXPECTED_ACCESSIBILITY_SERVICE_ARGUMENT)?.takeIf(String::isNotBlank)
            ?.let(ComponentName::unflattenFromString)
            ?: throw AssertionError("Host did not name a valid accessibility service component under proof")
        val manager = ui.instrumentation.targetContext.getSystemService(AccessibilityManager::class.java)
            ?: throw AssertionError("AccessibilityManager was unavailable")
        assertTrue("Platform accessibility was not enabled", manager.isEnabled)
        assertEquals(
            "The exact service under proof was not the sole configured platform component",
            setOf(expectedComponentName),
            accessibilityComponents(ui.setting("secure", "enabled_accessibility_services"),
                "platform enabled accessibility-service setting"),
        )
        assertEquals(
            "The exact service under proof was not the sole bound platform component",
            setOf(expectedComponentName),
            boundAccessibilityComponents(manager),
        )
        assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, shell.activity.state)
        ui.waitForAnyRootNavigation()
        val rootLabels = if (ui.device.hasObject(androidx.test.uiautomator.By.desc("الوجهات الرئيسية"))) ARABIC_ROOTS else ROOTS
        when (expectedComponentName) {
            ComponentName.unflattenFromString(TALKBACK_SERVICE) -> exerciseTalkBackTraversalAndActivation(rootLabels)
            ComponentName.unflattenFromString(SWITCH_ACCESS_SERVICE) ->
                exerciseSwitchAccessCompatibleNavigationAndActivation(manager, expectedComponentName, rootLabels)
            else -> throw AssertionError("No exact real-service control exists for $expectedComponentName")
        }
    }

    fun assertSpatialTraversal(rootLabels: List<String>, keyCode: Int) {
        ui.clickSelectableText(rootLabels.first())
        focusFirstRoot(rootLabels)
        val visited = mutableListOf<String>()
        repeat(rootLabels.size) {
            visited += waitForFocusedRoot(rootLabels)
            if (it < rootLabels.lastIndex) {
                ui.device.pressKeyCode(keyCode)
                ui.device.waitForIdle()
            }
        }
        assertEquals("D-pad traversal did not follow installed spatial order", rootLabels, visited)
    }

    fun waitForFocusedRoot(rootLabels: List<String>): String {
        repeat(40) {
            focusedRoot(rootLabels)?.let { return it }
            SystemClock.sleep(250)
        }
        throw AssertionError("No root destination exposed deterministic keyboard focus")
    }

    private fun exerciseTalkBackTraversalAndActivation(rootLabels: List<String>) {
        val description = if (rootLabels == ARABIC_ROOTS) "الوجهات الرئيسية" else "Main destinations"
        val navigation = ui.navigationBounds(description)
        val visited = rootLabels.map { expected ->
            val node = waitForAccessibilityActionNode(expected, navigation)
            if (!node.isAccessibilityFocused) {
                assertTrue("Could not place real TalkBack focus on '$expected'",
                    node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
            }
            waitForAccessibilityFocusedRoot(rootLabels, expected, navigation)
        }
        assertEquals("TalkBack did not traverse the real root semantics in order", rootLabels, visited)
        val target = rootLabels.last()
        assertFalse("TalkBack activation target was already selected", selectedRoot(rootLabels) == target)
        val targetNode = waitForAccessibilityActionNode(target, navigation)
        assertTrue("Focused TalkBack root did not expose the platform click action",
            targetNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertTrue("Platform accessibility activation failed for the TalkBack-focused root",
            targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        ui.waitUntilSelected(target)
    }

    private fun exerciseSwitchAccessCompatibleNavigationAndActivation(
        manager: AccessibilityManager,
        expectedComponentName: ComponentName,
        rootLabels: List<String>,
    ) {
        val serviceInfo = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .singleOrNull { info ->
                ComponentName(info.resolveInfo.serviceInfo.packageName, info.resolveInfo.serviceInfo.name) == expectedComponentName
            } ?: throw AssertionError("Switch Access service metadata was unavailable")
        assertTrue("Switch Access cannot retrieve the app accessibility tree",
            serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0)
        assertTrue("Switch Access cannot receive physical switch key events",
            serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0)
        ui.clickSelectableText(rootLabels.first())
        val description = if (rootLabels == ARABIC_ROOTS) "الوجهات الرئيسية" else "Main destinations"
        val navigation = ui.navigationBounds(description)
        val actionableRoots = rootLabels.associateWith { waitForAccessibilityActionNode(it, navigation) }
        val rootBounds = actionableRoots.mapValues { Rect().also(it.value::getBoundsInScreen) }
        assertEquals("Switch Access roots did not expose independent actionable regions",
            rootLabels.size, rootBounds.values.toSet().size)
        actionableRoots.forEach { (label, node) ->
            assertTrue("Switch Access root '$label' was disabled", node.isEnabled)
            if (label != rootLabels.first()) assertTrue("Switch Access root '$label' did not expose the platform click action",
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            assertTrue("Switch Access root '$label' escaped the navigation region",
                Rect.intersects(navigation, rootBounds.getValue(label)))
        }
        val target = rootLabels[1]
        assertTrue("Platform activation failed for the Switch Access-compatible '$target' root",
            actionableRoots.getValue(target).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        ui.waitUntilSelected(target)
        assertEquals("Switch Access-compatible activation selected the wrong root", target, selectedRoot(rootLabels))
    }

    private fun waitForAccessibilityActionNode(text: String, navigation: Rect): AccessibilityNodeInfo {
        repeat(40) {
            ui.accessibilityNodesWithExactText(text).asSequence()
                .mapNotNull { accessibilityActionAncestor(it, navigation) }.firstOrNull()?.let { return it }
            SystemClock.sleep(250)
        }
        val activePackage = ui.automation.rootInActiveWindow?.packageName
        val windowPackages = ui.automation.windows.map { it.root?.packageName }
        throw AssertionError("Could not resolve the TalkBack traversal start node '$text' in $navigation; " +
            "active=$activePackage windows=$windowPackages")
    }

    private fun waitForAccessibilityFocusedRoot(
        rootLabels: List<String>,
        expected: String,
        navigation: Rect,
    ): String {
        var lastFocused: String? = null
        var lastBounds = emptyList<Rect>()
        repeat(40) {
            val focused = rootLabels.firstOrNull { root ->
                ui.accessibilityNodesWithExactText(root).mapNotNull { accessibilityActionAncestor(it, navigation) }
                    .any(AccessibilityNodeInfo::isAccessibilityFocused)
            }
            if (focused == expected) return focused
            if (focused != null) {
                lastFocused = focused
                lastBounds = ui.accessibilityNodesWithExactText(focused)
                    .mapNotNull { accessibilityActionAncestor(it, navigation) }
                    .filter(AccessibilityNodeInfo::isAccessibilityFocused)
                    .map { Rect().also(it::getBoundsInScreen) }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("TalkBack never placed accessibility focus on '$expected'; last focus was '$lastFocused' at $lastBounds")
    }

    private fun accessibilityActionAncestor(node: AccessibilityNodeInfo, navigation: Rect): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        repeat(6) {
            val current = candidate ?: return null
            val bounds = Rect().also(current::getBoundsInScreen)
            if (Rect.intersects(bounds, navigation) && (current.isClickable || current.isFocusable ||
                    current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })) return current
            candidate = current.parent
        }
        return null
    }

    private fun focusFirstRoot(rootLabels: List<String>) {
        if (focusedRoot(rootLabels) == rootLabels.first()) return
        repeat(rootLabels.size + 16) {
            ui.device.pressKeyCode(KeyEvent.KEYCODE_TAB)
            ui.device.waitForIdle()
            if (focusedRoot(rootLabels) == rootLabels.first()) return
        }
        throw AssertionError("Keyboard Tab never reached the first root in the traversal group")
    }

    private fun focusedRoot(rootLabels: List<String>): String? = rootLabels.firstOrNull { root ->
        ui.selectableNodes(root).any { runCatching { it.isFocused }.getOrDefault(false) }
    }

    private fun selectedRoot(rootLabels: List<String>): String? = rootLabels.firstOrNull { root ->
        ui.selectableNodes(root).any { it.isSelected || it.isChecked }
    }

    private fun expectedAccessibilityComponents(argument: String): Set<ComponentName> {
        val raw = InstrumentationRegistry.getArguments().getString(argument)
            ?: throw AssertionError("Host omitted required instrumentation argument $argument")
        return if (raw == NO_ACCESSIBILITY_COMPONENTS_ARGUMENT) emptySet()
            else accessibilityComponents(raw, "instrumentation argument $argument")
    }

    private fun accessibilityComponents(raw: String, source: String): Set<ComponentName> {
        val compact = raw.trim()
        if (compact.isEmpty() || compact == "null") return emptySet()
        val components = compact.split(':').map { value ->
            value.takeIf(String::isNotBlank)?.let(ComponentName::unflattenFromString)
                ?: throw AssertionError("Unparseable accessibility component '$value' in $source")
        }
        val unique = components.toSet()
        assertEquals("Duplicate accessibility components in $source", components.size, unique.size)
        return unique
    }

    private fun boundAccessibilityComponents(manager: AccessibilityManager): Set<ComponentName> {
        val components = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .map { ComponentName(it.resolveInfo.serviceInfo.packageName, it.resolveInfo.serviceInfo.name) }
        val unique = components.toSet()
        assertEquals("Platform returned duplicate bound accessibility components", components.size, unique.size)
        return unique
    }

    private fun flattenedComponents(components: Set<ComponentName>): String =
        components.map(ComponentName::flattenToShortString).sorted().joinToString(prefix = "[", postfix = "]")
}
