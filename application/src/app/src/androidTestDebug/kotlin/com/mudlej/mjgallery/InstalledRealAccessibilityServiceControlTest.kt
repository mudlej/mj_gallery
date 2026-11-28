package com.mudlej.mjgallery

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledRealAccessibilityServiceControlTest {
    private lateinit var ui: InstalledUiFixture
    private lateinit var activity: InstalledActivityFixture
    private lateinit var accessibility: InstalledAccessibilityFixture

    @Before
    fun launchWithAccessibilityServicesPreserved() {
        ui = InstalledUiFixture(preserveAccessibilityServices = true)
        activity = InstalledActivityFixture(ui, restorePreferences = false)
        activity.launch()
        accessibility = InstalledAccessibilityFixture(InstalledShellFixture(ui, activity))
    }

    @After
    fun closeActivityAndRestoreAutomation() {
        if (::activity.isInitialized && ::ui.isInitialized) {
            closeInstalledFixtures("ActivityScenario" to activity, "UiAutomator automation flags" to ui)
        } else if (::ui.isInitialized) {
            ui.close()
        }
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyRealAccessibilityServiceIsActive() {
        accessibility.verifyRealServiceIsActive()
    }
}
