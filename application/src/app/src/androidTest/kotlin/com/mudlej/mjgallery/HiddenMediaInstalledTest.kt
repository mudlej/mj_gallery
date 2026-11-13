package com.mudlej.mjgallery

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenMediaInstalledTest {
    @Test fun hiddenItemsLeaveTheTimelineAndReturnFromTheHiddenPage() {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try { InstalledShellScenarioFixture.launch().use { fixture ->
            val files = TransferTestFiles(fixture)
            val ui = fixture.ui
            try {
                val first = "${files.token}-a.png"
                val second = "${files.token}-b.png"
                files.seed(files.sourcePath, first, 0xffd03030.toInt())
                files.seed(files.sourcePath, second, 0xff3050d0.toInt())
                ui.clickSelectableText("Timeline")
                select(ui, first, second)
                requireNotNull(ui.device.wait(Until.findObject(By.desc("More options")), 3000)).click()
                ui.waitForText("Hide").click()
                assertTrue(ui.device.wait(Until.gone(By.descContains(first)), 5000))
                assertTrue(ui.device.wait(Until.gone(By.descContains(second)), 5000))

                ui.clickSelectableText("Trash")
                repeat(10) {
                    runCatching { ui.selectableNode("Trash").click() }
                    SystemClock.sleep(100)
                }
                ui.waitForText("Hidden")
                select(ui, first, second)
                requireNotNull(ui.device.wait(Until.findObject(By.desc("Unhide")), 3000)).click()
                ui.waitForText("No hidden items")
                ui.device.pressBack()
                ui.clickSelectableText("Timeline")
                assertTrue(ui.device.wait(Until.hasObject(By.descContains(first)), 5000))
                assertTrue(ui.device.wait(Until.hasObject(By.descContains(second)), 5000))
            } finally { files.close() }
        } } finally { config.waitForIdleTimeout = previousIdle }
    }

    private fun select(ui: InstalledUiFixture, first: String, second: String) {
        tapUntil(ui, first, "1 selected", long = true)
        tapUntil(ui, second, "2 selected", long = false)
    }

    private fun tapUntil(ui: InstalledUiFixture, name: String, text: String, long: Boolean) {
        for (attempt in 0 until 3) {
            runCatching {
                val tile = requireNotNull(ui.device.wait(Until.findObject(By.descContains(name)), 8000))
                val target = ui.clickableAncestor(tile) ?: tile
                if (long) target.longClick() else target.click()
            }
            if (ui.device.wait(Until.hasObject(By.text(text)), 3000)) return
        }
        ui.waitForText(text)
    }
}
