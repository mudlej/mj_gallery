package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineColdStartPickupTest {
    @get:org.junit.Rule
    val mediaManagement = MediaManagementGrantRule()

    @Test
    fun imagePublishedWhileTheAppIsStartingAppearsWithoutWaitingForStartupWork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        org.junit.Assume.assumeTrue(
            "Skipped: needs an install with media access already granted (adb install -g), so the process starts with its real access scope",
            context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
        val device = UiDevice.getInstance(instrumentation)
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val resolver = context.contentResolver
        val displayName = "mj-cold-${System.nanoTime()}.png"
        val uri = AtomicReference<Uri>()
        val publishedAt = AtomicLong()
        val publisher = Thread {
            while (SystemClock.uptimeMillis() < Process.getStartUptimeMillis() + PUBLISH_AFTER_PROCESS_START_MILLIS) SystemClock.sleep(2)
            val pending = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGalleryTests")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            uri.set(pending)
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff993366.toInt())
                resolver.openOutputStream(pending, "w").use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) }
            } finally {
                bitmap.recycle()
            }
            resolver.update(pending, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            publishedAt.set(SystemClock.uptimeMillis())
        }
        try {
            publisher.start()
            ActivityScenario.launch(MainActivity::class.java).use {
                publisher.join()
                val remaining = LIVE_DEADLINE_MILLIS - (SystemClock.uptimeMillis() - publishedAt.get())
                assertTrue(
                    "Image published during startup did not appear within 3 seconds",
                    automation.awaitFreshTree(remaining) { device.hasObject(By.descContains(displayName)) },
                )
                resolver.delete(uri.get(), null, null)
                uri.set(null)
                assertTrue(
                    "Deleted image remained visible after 3 seconds",
                    automation.awaitFreshTree(LIVE_DEADLINE_MILLIS) { !device.hasObject(By.descContains(displayName)) },
                )
            }
        } finally {
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
            publisher.join()
            uri.get()?.let { runCatching { resolver.delete(it, null, null) } }
        }
    }

    private companion object {
        const val PUBLISH_AFTER_PROCESS_START_MILLIS = 800L
        const val LIVE_DEADLINE_MILLIS = 3_000L
    }
}
