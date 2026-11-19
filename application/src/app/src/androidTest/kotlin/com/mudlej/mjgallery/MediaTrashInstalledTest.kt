package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class MediaTrashInstalledTest {
    @Test fun singleTrashCompletesWithoutSuccessDialog() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 1)
            try {
                fixture.ui.clickSelectableText("Timeline")
                tile(fixture, sources.single()).longClick()
                fixture.ui.waitForText("1 selected")
                clickDescription(fixture, "Trash")
                fixture.ui.waitForText("Move to Trash?")
                fixture.ui.waitForText(sources.single().name)
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, true)
                fixture.ui.waitForRootNavigation()
                assertFalse("Successful trash must not require Done", fixture.ui.device.hasObject(By.text("Done")))
            } finally { cleanup(fixture, sources) }
        }
    }

    @Test fun dontAskAgainTrashesLaterItemsWithoutAsking() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 3)
            val ui = fixture.ui
            try {
                ui.clickSelectableText("Timeline")
                tile(fixture, sources[0]).longClick()
                ui.waitForText("1 selected")
                clickDescription(fixture, "Trash")
                clickRes(fixture, "mutation-dont-ask")
                ui.device.pressBack()
                awaitState(fixture, listOf(sources[0]), false)
                assertTrue(fixture.activity.currentPreferences().confirmTrash)
                clickDescription(fixture, "Trash")
                assertFalse("The box starts unticked", requireNotNull(ui.device.wait(
                    Until.findObject(By.res("mutation-dont-ask")), 5000)).isChecked)
                clickRes(fixture, "mutation-dont-ask")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, listOf(sources[0]), true)
                ui.waitForRootNavigation()
                assertFalse(fixture.activity.currentPreferences().confirmTrash)
                tile(fixture, sources[1]).longClick()
                tile(fixture, sources[2]).click()
                ui.waitForText("2 selected")
                clickDescription(fixture, "Trash")
                consent(fixture, true)
                awaitState(fixture, sources.drop(1), true)
                assertFalse("Opted-out Trash must not ask", ui.device.hasObject(By.res("mutation-confirm")))
            } finally {
                runBlocking { fixture.activity.preferenceStore().updateConfirmTrash(true) }
                cleanup(fixture, sources)
            }
        }
    }

    @Test fun viewerTrashAdvancesNextThenPreviousAndClosesEmptyAlbum() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 3)
            val ui = fixture.ui
            try {
                ui.clickSelectableText("Albums")
                ui.waitForText(sources[0].name.substringBefore('-')).click()
                tile(fixture, sources[1]).click()
                assertTrue(ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                for ((removed, next) in listOf(1 to 0, 0 to 2, 2 to null)) {
                    if (!ui.device.wait(Until.hasObject(By.desc("Move to Trash")), 1500)) {
                        requireNotNull(ui.device.findObject(By.res("media-viewer"))).click()
                    }
                    clickDescription(fixture, "Move to Trash")
                    confirm(fixture)
                    consent(fixture, true)
                    awaitState(fixture, listOf(sources[removed]), true)
                    if (next != null) {
                        assertTrue("Viewer must advance to ${sources[next].name}", ui.device.wait(
                            Until.hasObject(By.descContains(sources[next].name)), 8000))
                        assertFalse(ui.device.hasObject(By.text("Done")))
                        assertFalse(ui.device.hasObject(By.text("Retry")))
                        if (removed == 1) screenshot(fixture, "mj-removal-next.png")
                    } else {
                        assertTrue("Last removal must exit viewer", ui.device.wait(
                            Until.gone(By.res("media-viewer")), 8000))
                    }
                }
            } finally { cleanup(fixture, sources) }
        }
    }

    @Test fun arabicTrashSearchUnknownDateAndDeleteCountdownRecreation() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 1)
            val ui = fixture.ui
            val resolver = ui.instrumentation.targetContext.contentResolver
            try {
                assertEquals(1, resolver.update(sources.single().uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_TRASHED, 1)
                }, null, null))
                fixture.shell.selectLanguage(ARABIC_CONTROL)
                ui.clickSelectableText("المهملات")
                tile(fixture, sources.single())
                ui.waitForText("تاريخ الحذف غير معروف")
                requireNotNull(ui.device.wait(Until.findObject(By.res("trash-search-open")), 3000)).click()
                val search = requireNotNull(ui.device.wait(Until.findObject(By.res("trash-search")), 3000))
                search.text = sources.single().name
                tile(fixture, sources.single())
                ui.device.pressBack()
                screenshot(fixture, "mj-trash-ar.png")
                tile(fixture, sources.single()).longClick()
                clickRes(fixture, "trash-delete-forever")
                assertDeleteCountdown(fixture, 1)
                fixture.activity.recreate()
                assertDeleteCountdown(fixture, 1)
                screenshot(fixture, "mj-trash-delete-ar.png")
                ui.device.pressBack()
                awaitState(fixture, sources, true)
            } finally { cleanup(fixture, sources) }
        }
    }

    @Test fun batchTrashRestoreAndPermanentDeleteRoundTripThroughConsent() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 2)
            val ui = fixture.ui
            try {
                ui.clickSelectableText("Timeline")
                tile(fixture, sources[0]).longClick()
                tile(fixture, sources[1]).click()
                ui.waitForText("2 selected")
                clickDescription(fixture, "Trash")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, true)
                ui.waitForRootNavigation()
                ui.waitForRootNavigation()
                ui.clickSelectableText("Trash")
                tile(fixture, sources[0])
                screenshot(fixture, "mj-trash-en.png")
                tile(fixture, sources[0]).longClick()
                tile(fixture, sources[1]).click()
                ui.waitForText("2 selected")
                clickRes(fixture, "trash-restore")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, false)
                ui.waitForRootNavigation()
                ui.clickSelectableText("Timeline")
                tile(fixture, sources[0]).longClick()
                tile(fixture, sources[1]).click()
                ui.waitForText("2 selected")
                clickDescription(fixture, "Trash")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, true)
                ui.waitForRootNavigation()
                ui.clickSelectableText("Trash")
                tile(fixture, sources[0]).longClick()
                tile(fixture, sources[1]).click()
                ui.waitForText("2 selected")
                clickRes(fixture, "trash-delete-forever")
                confirm(fixture, deleteCount = sources.size)
                consent(fixture, true)
                awaitState(fixture, sources, null)
                ui.waitForRootNavigation()
            } finally { cleanup(fixture, sources) }
        }
    }

    @Test fun elevenItemPermanentDeleteKeepsTheSixSecondGate() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 11)
            val ui = fixture.ui
            try {
                sources.forEach { source ->
                    assertEquals(1, ui.instrumentation.targetContext.contentResolver.update(source.uri,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null))
                }
                ui.clickSelectableText("Trash")
                tile(fixture, sources.first()).longClick()
                sources.drop(1).forEach { tile(fixture, it).click() }
                ui.waitForText("11 selected")
                clickRes(fixture, "trash-delete-forever")
                assertDeleteCountdown(fixture, sources.size)
                awaitState(fixture, sources, true)
                ui.device.pressBack()
                awaitState(fixture, sources, true)
            } finally { cleanup(fixture, sources) }
        }
    }

    @Test fun platformConsentPolicyAndTrashViewerRestoreWithoutSharing() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val sources = seed(fixture, 1)
            val ui = fixture.ui
            try {
                ui.clickSelectableText("Timeline")
                tile(fixture, sources.single()).longClick()
                ui.waitForText("1 selected")
                if (!canManage(fixture)) {
                    clickDescription(fixture, "Trash")
                    confirm(fixture)
                    consent(fixture, false)
                    awaitState(fixture, sources, false)
                    done(fixture)
                    ui.waitForText("1 selected")
                }
                clickDescription(fixture, "Trash")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, true)
                ui.waitForRootNavigation()
                ui.clickSelectableText("Trash")
                tile(fixture, sources.single()).click()
                assertTrue(ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                assertFalse(ui.device.hasObject(By.desc("Share")))
                clickDescription(fixture, "Restore")
                ui.waitForText("Restore this item?")
                confirm(fixture)
                consent(fixture, true)
                awaitState(fixture, sources, false)
                assertTrue("Restoring the only item must close the viewer",
                    ui.automation.awaitFreshTree(8000) { !ui.device.hasObject(By.res("media-viewer")) })
                ui.waitForRootNavigation()
                ui.clickSelectableText("Timeline")
                tile(fixture, sources.single())
            } finally { cleanup(fixture, sources) }
        }
    }

    private fun screenshot(fixture: InstalledShellScenarioFixture, name: String) {
        SystemClock.sleep(600)
        fixture.ui.automation.executeShellCommand("screencap -p /data/local/tmp/$name").use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
        }
    }

    private fun seed(fixture: InstalledShellScenarioFixture, count: Int): List<Source> {
        val ui = fixture.ui
        val context = ui.instrumentation.targetContext
        ui.automation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        fixture.activity.onActivity { it.libraryCoordinator.requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT) }
        val token = "Trash${System.nanoTime()}"
        val sources = mutableListOf<Source>()
        try {
            repeat(count) { index ->
                val name = "$token-$index.png"
                val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis() + 86_400_000 + index * 60_000)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                sources += Source(uri, name)
                val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(0xff2979cc.toInt())
                    context.contentResolver.openOutputStream(uri).use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it)))
                    }
                } finally { bitmap.recycle() }
                check(context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            }
            return sources
        } catch (failure: Throwable) { cleanup(fixture, sources); throw failure }
    }

    private fun tile(fixture: InstalledShellScenarioFixture, source: Source): androidx.test.uiautomator.UiObject2 {
        val ui = fixture.ui
        SystemClock.sleep(600)
        var node = ui.device.wait(Until.findObject(By.descContains(source.name)), 3000)
        for (direction in listOf(Direction.UP, Direction.DOWN)) repeat(8) {
            if (node == null) {
                ui.largestScrollable()?.scroll(direction, .8f)
                SystemClock.sleep(600)
                node = ui.device.wait(Until.findObject(By.descContains(source.name)), 2000)
            }
        }
        if (node == null) { ui.device.dumpWindowHierarchy(System.out); error("Missing ${source.name}") }
        ui.device.waitForIdle()
        val settled = requireNotNull(ui.device.wait(Until.findObject(By.descContains(source.name)), 3000))
        return ui.clickableAncestor(settled) ?: settled
    }
    private fun clickDescription(fixture: InstalledShellScenarioFixture, description: String) {
        val node = fixture.ui.device.wait(Until.findObject(By.desc(description).enabled(true)), 5000)
        if (node == null) { fixture.ui.device.dumpWindowHierarchy(System.out); error("Missing action $description") }
        node.click()
    }
    private fun clickRes(fixture: InstalledShellScenarioFixture, id: String) {
        val node = fixture.ui.device.wait(Until.findObject(By.res(id).enabled(true)), 5000)
        if (node == null) { fixture.ui.device.dumpWindowHierarchy(System.out); error("Missing action $id") }
        node.click()
    }
    private fun assertDeleteCountdown(fixture: InstalledShellScenarioFixture, count: Int) {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try {
            val ui = fixture.ui
            val selector = By.res("mutation-confirm")
            val button = requireNotNull(ui.device.wait(Until.findObject(selector), 5000))
            val appearedAt = SystemClock.uptimeMillis()
            assertFalse("Delete must begin disabled", button.isEnabled)
            val disabledUntil = appearedAt + if (count <= 10) 1200 else 4500
            do {
                ui.automation.clearCache()
                assertFalse("Delete enabled before the safety gate for $count items",
                    requireNotNull(ui.device.findObject(selector)).isEnabled)
                val remaining = disabledUntil - SystemClock.uptimeMillis()
                if (remaining <= 0) break
                SystemClock.sleep(minOf(40L, remaining))
            } while (true)
            val enabledBy = appearedAt + if (count <= 10) 2500 else 6500
            do {
                ui.automation.clearCache()
                if (ui.device.findObject(By.res("mutation-confirm").enabled(true)) != null) return
                SystemClock.sleep(30)
            } while (SystemClock.uptimeMillis() < enabledBy)
            fail("Delete did not enable within the expected gate for $count items")
        } finally { config.waitForIdleTimeout = previousIdle }
    }
    private fun confirm(fixture: InstalledShellScenarioFixture, deleteCount: Int? = null) {
        deleteCount?.let { assertDeleteCountdown(fixture, it) }
        requireNotNull(fixture.ui.device.wait(Until.findObject(By.res("mutation-confirm").enabled(true)), 8000)).click()
    }
    private fun consent(fixture: InstalledShellScenarioFixture, accept: Boolean) {
        if (canManage(fixture)) {
            check(accept) { "Granted media management suppresses Android consent" }
            return
        }
        val id = if (accept) "button1" else "button2"
        val button = fixture.ui.device.wait(Until.findObject(By.res("android", id)), 8000)
        if (button == null) { fixture.ui.device.dumpWindowHierarchy(System.out); error("System consent missing") }
        button.click()
    }
    private fun canManage(fixture: InstalledShellScenarioFixture) = Build.VERSION.SDK_INT >= 31 &&
        MediaStore.canManageMedia(fixture.ui.instrumentation.targetContext)
    private fun done(fixture: InstalledShellScenarioFixture) {
        fixture.ui.waitForText("Done").click()
    }
    private fun awaitState(fixture: InstalledShellScenarioFixture, sources: List<Source>, trashed: Boolean?) {
        val resolver = fixture.ui.instrumentation.targetContext.contentResolver
        val end = SystemClock.uptimeMillis() + 8000
        do {
            val states = sources.map { source ->
                requireNotNull(resolver.query(source.uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }, null)).use { if (it.moveToFirst()) it.getInt(0) != 0 else null }
            }
            if (states.all { it == trashed }) return
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < end)
        fixture.ui.device.dumpWindowHierarchy(System.out)
        error("Provider state did not converge to trashed=$trashed")
    }
    private fun cleanup(fixture: InstalledShellScenarioFixture, sources: List<Source>) {
        val resolver = fixture.ui.instrumentation.targetContext.contentResolver
        val arguments = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        sources.forEach { source ->
            val exists = requireNotNull(resolver.query(source.uri, arrayOf(MediaStore.MediaColumns._ID), arguments, null))
                .use { it.moveToFirst() }
            if (exists) resolver.delete(source.uri, arguments)
        }
    }
    private data class Source(val uri: Uri, val name: String)
}
