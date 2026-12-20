package com.mudlej.mjgallery

import android.os.SystemClock
import android.view.WindowManager
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenSecureWindowInstalledTest {
    @Test fun hiddenPageSetsSecureFlagAndClearsItAfterLeaving() {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try { InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            ui.clickSelectableText("Trash")
            repeat(10) {
                runCatching { ui.selectableNode("Trash").click() }
                SystemClock.sleep(100)
            }
            assertTrue("Hidden did not open", fresh(ui, 8000) { ui.device.hasObject(By.text("Hidden")) })
            assertTrue("Hidden page window is not FLAG_SECURE", fresh(ui, 5000) { fixture.activity.hasSecureFlag() })
            ui.device.pressBack()
            assertTrue("Hidden page did not close", fresh(ui, 5000) { !ui.device.hasObject(By.text("Hidden")) })
            assertTrue("FLAG_SECURE stayed set after Hidden closed", fresh(ui, 5000) { !fixture.activity.hasSecureFlag() })
        } } finally { config.waitForIdleTimeout = previousIdle }
    }

    private fun InstalledActivityFixture.hasSecureFlag(): Boolean {
        var flags = 0
        onActivity { flags = it.window.attributes.flags }
        return flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    }

    private fun fresh(ui: InstalledUiFixture, timeout: Long, condition: () -> Boolean) =
        ui.automation.awaitFreshTree(timeout, condition)
}
