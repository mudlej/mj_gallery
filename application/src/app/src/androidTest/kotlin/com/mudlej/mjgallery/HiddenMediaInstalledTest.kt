package com.mudlej.mjgallery

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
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
                click(ui, By.desc("More options"))
                click(ui, By.text("Hide"))
                assertTrue(fresh(ui, 5000) { !ui.device.hasObject(By.descContains(first)) })
                assertTrue(fresh(ui, 5000) { !ui.device.hasObject(By.descContains(second)) })

                openHidden(ui)
                select(ui, first, second)
                click(ui, By.res("hidden-unhide"))
                awaitText(ui, "Unhide 2 items?")
                click(ui, By.res("unhide-confirm"))
                awaitText(ui, "No hidden items")
                ui.device.pressBack()
                ui.clickSelectableText("Timeline")
                assertTrue(fresh(ui, 5000) { ui.device.hasObject(By.descContains(first)) })
                assertTrue(fresh(ui, 5000) { ui.device.hasObject(By.descContains(second)) })
            } finally { files.close() }
        } } finally { config.waitForIdleTimeout = previousIdle }
    }

    @Test fun aHiddenAlbumKeepsNewArrivalsAndReturnsWhenUnhidden() {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try { InstalledShellScenarioFixture.launch().use { fixture ->
            val files = TransferTestFiles(fixture)
            val ui = fixture.ui
            try {
                val first = "${files.token}-a.png"
                val second = "${files.token}-b.png"
                val arrival = "${files.token}-c.png"
                files.seed(files.sourcePath, first, 0xffd03030.toInt())
                files.seed(files.sourcePath, second, 0xff3050d0.toInt())
                ui.clickSelectableText("Albums")
                val album = By.descContains(files.sourceName)
                assertTrue(fresh(ui, 8000) { ui.device.hasObject(album) })
                val tile = requireNotNull(ui.device.findObject(album))
                (ui.clickableAncestor(tile) ?: tile).longClick()
                click(ui, By.text("Hide album"))
                awaitText(ui, "Its 2 items, and anything added to it later, will only be visible in Hidden.")
                click(ui, By.res("hide-album-confirm"))
                assertTrue(fresh(ui, 5000) { !ui.device.hasObject(album) })
                ui.clickSelectableText("Timeline")
                assertTrue(fresh(ui, 5000) { !ui.device.hasObject(By.descContains(first)) })

                openHidden(ui)
                awaitText(ui, "Albums")
                click(ui, By.res(hiddenAlbumTag(files.sourcePath)))
                assertTrue(fresh(ui, 8000) { ui.device.hasObject(By.res("hidden-unhide-album")) })
                click(ui, By.descContains(first))
                assertTrue(fresh(ui, 8000) { ui.device.hasObject(By.desc("Close viewer")) })
                assertTrue(fresh(ui, 0) { !ui.device.hasObject(By.desc("Unhide")) })
                ui.device.pressBack()
                assertTrue(fresh(ui, 8000) { ui.device.hasObject(By.res("hidden-unhide-album")) })
                assertTrue(fresh(ui, 0) { ui.device.hasObject(By.descContains(first)) })

                files.seed(files.sourcePath, arrival, 0xff30a050.toInt())
                assertTrue(fresh(ui, 8000) { ui.device.hasObject(By.descContains(arrival)) })
                ui.device.pressBack()
                assertTrue(fresh(ui, 5000) { ui.device.hasObject(By.res(hiddenAlbumTag(files.sourcePath))) })
                ui.device.pressBack()
                ui.clickSelectableText("Timeline")
                assertTrue(fresh(ui, 3000) { ui.device.hasObject(By.text("Timeline")) })
                assertTrue(!fresh(ui, 2000) { ui.device.hasObject(By.descContains(arrival)) })

                openHidden(ui)
                click(ui, By.res(hiddenAlbumTag(files.sourcePath)))
                click(ui, By.res("hidden-unhide-album"))
                awaitText(ui, "Its 3 items show again in the Timeline and Albums.")
                click(ui, By.res("unhide-album-confirm"))
                awaitText(ui, "No hidden items")
                ui.device.pressBack()
                ui.clickSelectableText("Timeline")
                listOf(first, second, arrival).forEach { name ->
                    assertTrue(fresh(ui, 5000) { ui.device.hasObject(By.descContains(name)) })
                }
                ui.clickSelectableText("Albums")
                assertTrue(fresh(ui, 5000) { ui.device.hasObject(album) })
            } finally { files.close() }
        } } finally { config.waitForIdleTimeout = previousIdle }
    }

    private fun hiddenAlbumTag(path: String) = "hidden-album:16:external_primary:${path.length}:$path"

    private fun openHidden(ui: InstalledUiFixture) {
        ui.clickSelectableText("Trash")
        repeat(10) {
            runCatching { ui.selectableNode("Trash").click() }
            SystemClock.sleep(100)
        }
        awaitText(ui, "Hidden")
    }

    private fun select(ui: InstalledUiFixture, first: String, second: String) {
        tapUntil(ui, first, "1 selected", long = true)
        tapUntil(ui, second, "2 selected", long = false)
    }

    private fun tapUntil(ui: InstalledUiFixture, name: String, text: String, long: Boolean) {
        for (attempt in 0 until 3) {
            if (fresh(ui, 0) { ui.device.hasObject(By.text(text)) }) return
            runCatching {
                fresh(ui, 8000) { ui.device.hasObject(By.descContains(name)) }
                val tile = requireNotNull(ui.device.findObject(By.descContains(name)))
                val target = ui.clickableAncestor(tile) ?: tile
                if (long) target.longClick() else target.click()
            }
            if (fresh(ui, 3000) { ui.device.hasObject(By.text(text)) }) return
        }
        awaitText(ui, text)
    }

    private fun fresh(ui: InstalledUiFixture, timeout: Long, condition: () -> Boolean) =
        ui.automation.awaitFreshTree(timeout, condition)

    private fun awaitText(ui: InstalledUiFixture, text: String) =
        assertTrue("Text '$text' did not become visible", fresh(ui, 8000) { ui.device.hasObject(By.text(text)) })

    private fun click(ui: InstalledUiFixture, selector: BySelector) {
        if (!fresh(ui, 3000) { ui.device.hasObject(selector) }) {
            ui.device.dumpWindowHierarchy(System.out)
            throw AssertionError("Missing $selector")
        }
        requireNotNull(ui.device.findObject(selector)).click()
    }
}
