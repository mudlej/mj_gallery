package com.mudlej.mjgallery

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledKeyboardControlTest {
    private lateinit var fixture: InstalledShellScenarioFixture
    private lateinit var accessibility: InstalledAccessibilityFixture

    @Before
    fun launchInstalledShell() {
        fixture = InstalledShellScenarioFixture.launch()
        accessibility = InstalledAccessibilityFixture(fixture.shell)
    }

    @After
    fun restoreInstalledShell() {
        if (::fixture.isInitialized) fixture.close()
    }

    @Test
    fun keyboardDpadFocusAndAccessibilityServicesExposeOneActionableTabPerRoot() {
        fixture.assumeNoInheritedMediaAccess()
        fixture.deviceState.setZeroAnimations()
        fixture.ui.putSetting("system", "font_scale", "1.0")
        fixture.ui.shell("wm density 160")
        fixture.ui.shell("wm size 1000x700")
        fixture.ui.device.setOrientationLandscape()
        fixture.activity.recreate()
        fixture.shell.normalizeEnglish()
        accessibility.assertSpatialTraversal(ROOTS, KeyEvent.KEYCODE_DPAD_RIGHT)
        fixture.ui.device.pressEnter()
        fixture.ui.waitUntilSelected("Trash")
        fixture.shell.assertRootSurface("Trash")
        assertEquals("Activation did not retain focus on the selected destination", "Trash",
            accessibility.waitForFocusedRoot(ROOTS))
        fixture.activity.recreate()
        assertEquals("Configuration recreation did not restore deterministic root focus", "Trash",
            accessibility.waitForFocusedRoot(ROOTS))
        fixture.shell.selectLanguage(ARABIC_CONTROL)
        accessibility.assertSpatialTraversal(ARABIC_ROOTS, KeyEvent.KEYCODE_DPAD_LEFT)
        fixture.ui.device.pressEnter()
        fixture.ui.waitUntilSelected("المهملات")
        assertEquals("RTL activation did not retain focus", "المهملات",
            accessibility.waitForFocusedRoot(ARABIC_ROOTS))
        fixture.shell.normalizeEnglish()
    }
}
