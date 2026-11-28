package com.mudlej.mjgallery

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.BackEventCompat
import androidx.test.uiautomator.By
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationTransitionInstalledTest {
    @Test fun cancelledPredictiveBackDropsAReopenRequestedFromTheRevealedSettingsPage() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            fixture.shell.openSettings()
            ui.findWithScrolling("About") ?: error("About was not reachable")
            ui.clickAccessibilityText("About")
            fixture.shell.waitForPersistedSecondaryRoute(AboutRouteDescriptor)
            ui.waitForNonSelectableTitle("About")
            ui.device.waitForIdle()
            fixture.activity.onActivity { activity ->
                activity.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT))
                activity.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(500f, 500f, .85f, BackEventCompat.EDGE_LEFT))
            }
            ui.waitForText("Settings")
            ui.clickAccessibilityText("About")
            fixture.activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
            ui.waitForNonSelectableTitle("About")
            ui.device.waitForIdle()
            assertEquals(listOf(SettingsRouteDescriptor, AboutRouteDescriptor), fixture.activity.currentPreferences().secondaryRoutes)
            ui.device.pressBack()
            ui.waitForNonSelectableTitle("Settings")
            assertEquals(listOf(SettingsRouteDescriptor), fixture.activity.currentPreferences().secondaryRoutes)
            ui.clickAccessibilityText("About")
            fixture.shell.waitForPersistedSecondaryRoute(AboutRouteDescriptor)
            ui.waitForNonSelectableTitle("About")
        }
    }

    @Test fun tabTappedDuringSwipeReleaseOwnsTheSettledAndPersistedDestination() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val store = fixture.activity.preferenceStore()
            val animated = fixture.activity.currentPreferences().navigationAnimations
            val animatorScale = ui.setting("global", "animator_duration_scale")
            try {
                ui.putSetting("global", "animator_duration_scale", "1")
                runBlocking { store.updateNavigationAnimations(true) }
                ui.clickSelectableText("Timeline")
                fixture.shell.assertRootSurface("Timeline")
                ui.device.waitForIdle()
                val trash = ui.device.findObjects(By.text("Trash")).maxBy { it.visibleBounds.bottom }.visibleBounds
                val width = ui.device.displayWidth
                val y = ui.device.displayHeight / 2
                val swipeDown = SystemClock.uptimeMillis()
                inject(ui, swipeDown, MotionEvent.ACTION_DOWN, width * .75f, y.toFloat())
                repeat(4) { step ->
                    SystemClock.sleep(24)
                    inject(ui, swipeDown, MotionEvent.ACTION_MOVE, width * (.75f - .0625f * (step + 1)), y.toFloat())
                }
                inject(ui, swipeDown, MotionEvent.ACTION_UP, width * .5f, y.toFloat())
                val tapDown = SystemClock.uptimeMillis()
                inject(ui, tapDown, MotionEvent.ACTION_DOWN, trash.centerX().toFloat(), trash.centerY().toFloat())
                inject(ui, tapDown, MotionEvent.ACTION_UP, trash.centerX().toFloat(), trash.centerY().toFloat())
                try {
                    ui.waitUntilSelected("Trash")
                } catch (failure: AssertionError) {
                    throw AssertionError("Trash tap did not settle; persisted=${fixture.activity.currentPreferences().selectedRoot}", failure)
                }
                fixture.shell.assertRootSurface("Trash")
                ui.device.waitForIdle()
                assertEquals(RootDestination.TRASH, fixture.activity.currentPreferences().selectedRoot)
                fixture.activity.recreate()
                ui.waitUntilSelected("Trash")
                fixture.shell.assertRootSurface("Trash")
            } finally {
                runBlocking { store.updateNavigationAnimations(animated) }
                ui.putSetting("global", "animator_duration_scale", animatorScale)
            }
        }
    }

    @Test fun aFingerCatchesASettlingSwipeAndCarriesItBack() = withAnimatedSwipes { fixture, ui ->
        fling(ui, from = .75f, to = .5f)
        SystemClock.sleep(40)
        fling(ui, from = .3f, to = .9f)
        ui.device.waitForIdle()
        fixture.shell.assertRootSurface("Timeline")
        SystemClock.sleep(400)
        fixture.shell.assertRootSurface("Timeline")
        assertEquals(RootDestination.TIMELINE, fixture.activity.currentPreferences().selectedRoot)
    }

    @Test fun aCaughtSwipeCanBeFlungOnAndTheNextSwipeStartsWithoutWaiting() = withAnimatedSwipes { fixture, ui ->
        fling(ui, from = .75f, to = .5f)
        SystemClock.sleep(40)
        fling(ui, from = .7f, to = .4f)
        ui.waitUntilSelected("Albums")
        fling(ui, from = .75f, to = .4f)
        ui.device.waitForIdle()
        fixture.shell.assertRootSurface("Folders")
        assertEquals(RootDestination.FOLDERS, fixture.activity.currentPreferences().selectedRoot)
    }

    private fun withAnimatedSwipes(body: (InstalledShellScenarioFixture, InstalledUiFixture) -> Unit) {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val store = fixture.activity.preferenceStore()
            val animated = fixture.activity.currentPreferences().navigationAnimations
            val animatorScale = ui.setting("global", "animator_duration_scale")
            try {
                ui.putSetting("global", "animator_duration_scale", "1")
                runBlocking { store.updateNavigationAnimations(true) }
                ui.clickSelectableText("Timeline")
                fixture.shell.assertRootSurface("Timeline")
                ui.device.waitForIdle()
                body(fixture, ui)
            } finally {
                runBlocking { store.updateNavigationAnimations(animated) }
                ui.putSetting("global", "animator_duration_scale", animatorScale)
            }
        }
    }

    private fun fling(ui: InstalledUiFixture, from: Float, to: Float) {
        val width = ui.device.displayWidth
        val y = ui.device.displayHeight / 2f
        val down = SystemClock.uptimeMillis()
        inject(ui, down, MotionEvent.ACTION_DOWN, width * from, y)
        repeat(4) { step ->
            SystemClock.sleep(16)
            inject(ui, down, MotionEvent.ACTION_MOVE, width * (from + (to - from) * (step + 1) / 4f), y)
        }
        inject(ui, down, MotionEvent.ACTION_UP, width * to, y)
    }

    private fun inject(ui: InstalledUiFixture, downTime: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            assertTrue("Pointer injection failed for action $action", ui.automation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }
}
