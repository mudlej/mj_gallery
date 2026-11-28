package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.library.LibraryState
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineLiveMediaStoreTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test
    fun pendingImageAppearsAndDisappearsWithoutResumeOrRetry() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        grantImageAccess(context)
        val device = UiDevice.getInstance(instrumentation)
        val automation = instrumentation.uiAutomation
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val coordinator = AtomicReference<com.mudlej.mjgallery.library.LibraryCoordinator>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                coordinator.set((activity.application as MjGalleryApplication).libraryCoordinator)
            }
            runBlocking {
                coordinator.get().state.first { state ->
                    state is LibraryState.Ready && !state.scope.imagesDenied
                }
            }

            val resolver = context.contentResolver
            val displayName = "mj-live-${System.nanoTime()}.png"
            val collection = MediaStore.Images.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGalleryTests")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = requireNotNull(resolver.insert(collection, values))
            var deleted = false
            try {
                resolver.openOutputStream(uri, "w").use { stream ->
                    requireNotNull(stream)
                    val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(0xff336699.toInt())
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    } finally {
                        bitmap.recycle()
                    }
                }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null,
                )

                assertTrue(
                    "Published MediaStore row did not appear within 3 seconds",
                    automation.awaitFreshTree(LIVE_DEADLINE_MILLIS) { device.hasObject(By.descContains(displayName)) },
                )

                resolver.delete(uri, null, null)
                deleted = true
                assertTrue(
                    "Deleted MediaStore row remained visible after 3 seconds",
                    automation.awaitFreshTree(LIVE_DEADLINE_MILLIS) { !device.hasObject(By.descContains(displayName)) },
                )
            } finally {
                Configurator.getInstance().waitForIdleTimeout = idleTimeout
                if (!deleted) runCatching { resolver.delete(uri, null, null) }
            }
        }
    }

    private fun grantImageAccess(context: Context) {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, permission)
        }
    }

    private companion object {
        const val LIVE_DEADLINE_MILLIS = 3_000L
    }
}
