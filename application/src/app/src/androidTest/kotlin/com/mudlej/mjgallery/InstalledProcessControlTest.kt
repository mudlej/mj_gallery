package com.mudlej.mjgallery

import android.app.ActivityManager
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledProcessControlTest {
    private lateinit var ui: InstalledUiFixture
    private lateinit var activity: InstalledActivityFixture

    @Before
    fun acquireInstalledProcessFixtures() {
        ui = InstalledUiFixture()
        activity = InstalledActivityFixture(ui, restorePreferences = false)
    }

    @After
    fun closeInstalledProcessFixtures() {
        if (::activity.isInitialized && ::ui.isInitialized) {
            closeInstalledFixtures("ActivityScenario" to activity, "UiAutomator automation flags" to ui)
        } else if (::ui.isInitialized) {
            ui.close()
        }
    }

    @Test
    @BackupRestoreDeviceControl
    fun finishAndRemoveTargetTaskPreservingData() {
        activity.launch()
        activity.onActivity { running ->
            val appTasks = running.getSystemService(ActivityManager::class.java).appTasks
            assertTrue("No target app task existed before finishAndRemoveTask", appTasks.isNotEmpty())
            appTasks.forEach { it.finishAndRemoveTask() }
        }
        assertTrue("Target activity did not leave the foreground after finishAndRemoveTask",
            ui.device.wait(Until.gone(By.pkg(DEBUG_PACKAGE)), CONTROL_TIMEOUT_MILLIS))
        assertEquals(Lifecycle.State.DESTROYED, activity.state)
    }
}
