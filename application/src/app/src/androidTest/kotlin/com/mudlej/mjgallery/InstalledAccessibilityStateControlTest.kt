package com.mudlej.mjgallery

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledAccessibilityStateControlTest {
    private lateinit var ui: InstalledUiFixture

    @Before
    fun acquireAccessibilityAutomation() {
        ui = InstalledUiFixture(preserveAccessibilityServices = true)
    }

    @After
    fun restoreAccessibilityAutomation() {
        if (::ui.isInitialized) ui.close()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyExactAccessibilityServiceState() {
        val inactiveActivity = InstalledActivityFixture(ui, restorePreferences = false)
        InstalledAccessibilityFixture(InstalledShellFixture(ui, inactiveActivity)).verifyExactServiceState()
    }
}
