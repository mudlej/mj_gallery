package com.mudlej.mjgallery

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.*
import org.junit.Test

@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
class TransferOriginalAccessInstalledTest {
    @Test fun a_refusedAccessLeavesTheDraftWithoutCreatingFiles() = checkAccess(denied = true)
    @Test fun b_firstOriginalAccessGrantStartsCopyAfterAuthorityRefresh() = checkAccess(denied = false)

    private fun checkAccess(denied: Boolean) {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val context = ui.instrumentation.targetContext
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION))
            if (denied) ui.shell("pm set-permission-flags $DEBUG_PACKAGE android.permission.ACCESS_MEDIA_LOCATION user-set user-fixed")
            val files = TransferTestFiles(fixture, grantOriginal = false)
            try {
                val name = "${files.token}.png"
                files.seed(files.sourcePath, name, 0xff2979cc.toInt())
                ui.clickSelectableText("Timeline")
                val tile = requireNotNull(ui.device.wait(Until.findObject(By.descContains(name)), 8000))
                (ui.clickableAncestor(tile) ?: tile).longClick()
                ui.waitForText("1 selected")
                requireNotNull(ui.device.wait(Until.findObject(By.desc("More options")), 3000)).click()
                ui.waitForText("Copy").click()
                assertTrue(ui.device.wait(Until.hasObject(By.res("transfer-bar")), 5000))
                assertFalse(ui.device.hasObject(By.text("Preserve original files")))
                ui.clickSelectableText("Folders")
                requireNotNull(ui.device.wait(Until.findObject(By.descStartsWith("Folder Pictures,")), 5000)).click()
                ui.nameNewTransferFolder(files.destinationName)
                ui.waitForText("Create").click()
                requireNotNull(ui.device.wait(Until.findObject(By.res("transfer-submit").enabled(true)), 3000)).click()
                ui.waitForText("Preserve original files")
                ui.waitForText("Continue").click()
                if (denied) {
                    ui.waitForText("Original-file access is needed for this transfer.")
                    assertTrue(ui.device.hasObject(By.res("transfer-bar")))
                    assertTrue(files.rows(files.destinationPath).isEmpty())
                    assertTrue("Denied access must not allocate pending transfer outputs", files.pendingTransfers().isEmpty())
                    ui.waitForText("Cancel").click()
                    assertTrue(ui.device.wait(Until.gone(By.res("transfer-bar")), 5000))
                } else {
                    val allow = ui.device.wait(Until.findObject(By.res(Pattern.compile(".*:id/permission_allow_button"))), 1000)
                    allow?.click()
                    files.awaitRows(files.destinationPath, 1)
                    assertTrue(ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                }
                assertEquals(1, files.rows(files.sourcePath).size)
            } finally {
                files.close()
                if (denied) ui.shell("pm clear-permission-flags $DEBUG_PACKAGE android.permission.ACCESS_MEDIA_LOCATION user-set user-fixed")
            }
        }
    }
}
