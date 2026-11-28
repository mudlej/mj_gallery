package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.BackEventCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.window.layout.FoldingFeature
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SecondaryHingeInstalledTest {
    @Test fun horizontalHingeKeepsSettingsAndAlbumFramesSafeThroughPushAndPredictiveBack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val token = System.nanoTime()
        val album = "MJHinge$token"
        val imageName = "hinge-$token.png"
        val image = insertImage(context, album, imageName)
        try {
            InstalledShellScenarioFixture.launch().use { fixture ->
                InstalledAdaptiveFixture(fixture.shell).use { adaptive ->
                    val ui = fixture.ui
                    val store = fixture.activity.preferenceStore()
                    val animated = fixture.activity.currentPreferences().navigationAnimations
                    try {
                        ui.putSetting("global", "animator_duration_scale", "1")
                        runBlocking { store.updateNavigationAnimations(true) }
                        adaptive.applyDisplayMatrixCell(DisplayMatrixCell("horizontal secondary hinge",
                            Configuration.ORIENTATION_PORTRAIT, 160, 900, 1200))
                        val hinge = Rect(0, ui.device.displayHeight * 2 / 5, ui.device.displayWidth, ui.device.displayHeight * 9 / 20)
                        adaptive.injectSeparatingHinge(hinge, FoldingFeature.Orientation.HORIZONTAL)
                        fixture.activity.recreate()
                        ui.clickSelectableText("Timeline")
                        ui.waitUntilSelected("Timeline")
                        fixture.shell.openSettings()
                        assertTrue("Settings must be wholly hosted below the horizontal hinge",
                            ui.waitForNonSelectableTitle("Settings").visibleBounds.top >= hinge.bottom)
                        fixture.activity.onActivity {
                            it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT))
                            it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(800f, 500f, .95f, BackEventCompat.EDGE_LEFT))
                            it.onBackPressedDispatcher.dispatchOnBackCancelled()
                        }
                        assertTrue("Cancelled Settings Back must preserve its pane",
                            ui.waitForNonSelectableTitle("Settings").visibleBounds.top >= hinge.bottom)
                        ui.device.pressBack()
                        ui.waitUntilSelected("Timeline")
                        assertTrue("Committed Settings Back must restore the upper root frame",
                            ui.waitForNonSelectableTitle("Timeline").visibleBounds.bottom <= hinge.top)

                        ui.clickSelectableText("Albums")
                        ui.waitUntilSelected("Albums")
                        requireNotNull(ui.device.wait(Until.findObject(By.text(album)), 10_000)).click()
                        assertNotNull("Seeded album did not open", ui.device.wait(Until.findObject(By.descContains(imageName)), 10_000))
                        assertTrue("Album page must use its pane frame",
                            ui.waitForNonSelectableTitle(album).visibleBounds.top >= hinge.bottom)
                        assertRevealedRootStaysAboveHinge(fixture, "Albums", album, hinge)
                    } finally {
                        runBlocking { store.updateNavigationAnimations(animated) }
                    }
                }
            }
        } finally {
            context.contentResolver.delete(image, null, null)
        }
    }

    private fun assertRevealedRootStaysAboveHinge(
        fixture: InstalledShellScenarioFixture, root: String, secondary: String, hinge: Rect,
    ) {
        val ui = fixture.ui
        ui.device.waitForIdle()
        fixture.activity.onActivity {
            it.onBackPressedDispatcher.dispatchOnBackStarted(BackEventCompat(0f, 500f, 0f, BackEventCompat.EDGE_LEFT))
            it.onBackPressedDispatcher.dispatchOnBackProgressed(BackEventCompat(800f, 500f, .95f, BackEventCompat.EDGE_LEFT))
        }
        val revealed = try {
            ui.waitForNonSelectableTitle(root).visibleBounds
        } catch (failure: AssertionError) {
            val screenshot = File(ui.instrumentation.targetContext.cacheDir, "hinge-secondary-failure.png")
            ui.device.takeScreenshot(screenshot)
            val bounds = ui.accessibilityNodesWithExactText(root).map { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                "$rect visible=${node.isVisibleToUser}"
            }
            throw AssertionError("Revealed $root missing; nodes=$bounds screenshot=$screenshot", failure)
        }
        assertTrue("Revealed root was measured in the secondary pane: root=$revealed hinge=$hinge", revealed.bottom <= hinge.top)
        fixture.activity.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        val restored = ui.waitForNonSelectableTitle(secondary).visibleBounds
        assertTrue("Cancelled Back must restore the secondary pane", restored.top >= hinge.bottom)
        ui.device.pressBack()
        ui.waitUntilSelected(root)
        assertTrue("Committed Back must retain the upper root frame", ui.waitForNonSelectableTitle(root).visibleBounds.bottom <= hinge.top)
        assertFalse("Root navigation must stay outside the hinge", Rect.intersects(ui.navigationBounds(), hinge))
    }

    private fun insertImage(context: Context, album: String, name: String): Uri {
        val uri = requireNotNull(context.contentResolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$album/")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            },
        ))
        try {
            context.contentResolver.openOutputStream(uri, "w").use { output ->
                val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(0xff336699.toInt())
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(output)))
                } finally { bitmap.recycle() }
            }
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (failure: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw failure
        }
    }
}
