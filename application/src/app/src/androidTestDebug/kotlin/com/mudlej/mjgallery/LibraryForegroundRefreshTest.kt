package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.library.LibraryState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryForegroundRefreshTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun realViewerRoundTripAndRecreationDoNotRequestSweepsButBackgroundReturnDoes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val application = context.applicationContext as MjGalleryApplication
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        assumeTrue("Needs selected-only access, but an earlier test in this instrumentation process granted full " +
            "image access and revoking it would kill the process; run this class alone", Build.VERSION.SDK_INT < 34 ||
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED)
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        if (Build.VERSION.SDK_INT >= 34) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
        } else {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES
                else Manifest.permission.READ_EXTERNAL_STORAGE,
            )
        }
        val name = "mj-foreground-${System.nanoTime()}.png"
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJForeground/")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        fun readyEpochAfter(previous: Long): Long = runBlocking {
            withTimeout(5_000) {
                application.libraryCoordinator.state.first { state ->
                    state is LibraryState.Ready && state.scope.hasSelectedAccess &&
                        (state.visibility?.accessEpoch ?: -1L) > previous
                }.let { (it as LibraryState.Ready).visibility!!.accessEpoch }
            }
        }
        try {
            val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff336699.toInt())
                resolver.openOutputStream(uri, "w").use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(it)))
                }
            } finally { bitmap.recycle() }
            assertEquals(1, resolver.update(uri, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                checkNotNull(device.wait(Until.findObject(By.descContains(name)), 5_000)).click()
                val initialEpoch = readyEpochAfter(-1)
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5_000))
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 5_000))
                assertTrue(device.wait(Until.hasObject(By.descContains(name)), 5_000))
                assertEquals(initialEpoch, readyEpochAfter(initialEpoch - 1))
                scenario.recreate()
                assertEquals(initialEpoch, readyEpochAfter(initialEpoch - 1))
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertTrue(readyEpochAfter(initialEpoch) > initialEpoch)
            }
        } finally {
            resolver.delete(uri, null, null)
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
        }
    }
}
