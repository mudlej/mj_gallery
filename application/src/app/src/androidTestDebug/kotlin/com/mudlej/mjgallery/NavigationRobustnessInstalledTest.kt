package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.design.R as DesignR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationRobustnessInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun backGestureFromAnAlbumReturnsToAlbumsAndKeepsTheAppOpen() {
        grantImageAccess()
        val token = System.nanoTime().toString()
        val first = "Pictures/MJBackA$token/Same$token/"
        val second = "Pictures/MJBackB$token/Same$token/"
        val uris = listOf(insertImage(first, "a-$token.png"), insertImage(second, "b-$token.png"))
        val gestural = "com.android.internal.systemui.navbar.gestural"
        val wasGestural = shell("cmd overlay list android").lines().any { "[x]" in it && gestural in it }
        if (!wasGestural) { shell("cmd overlay enable $gestural"); SystemClock.sleep(2_000) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val albums = context.getString(DesignR.string.design_nav_albums)
                repeat(3) { if (device.wait(Until.findObject(By.text(albums)), 3_000) == null) device.pressBack() }
                requireNotNull(device.wait(Until.findObject(By.text(albums)), DEADLINE)).click()
                assertNotNull("Same-named albums show the parent folder that tells them apart",
                    device.wait(Until.findObject(By.textContains("MJBackA$token")), DEADLINE))
                assertNotNull(device.findObject(By.textContains("MJBackB$token")))
                repeat(3) { round ->
                    requireNotNull(device.wait(Until.findObject(By.textContains("MJBackA$token")), DEADLINE)).click()
                    assertNotNull("Album $round did not open", device.wait(Until.findObject(By.descContains("a-$token.png")), DEADLINE))
                    SystemClock.sleep(700)
                    edgeBackGesture()
                    SystemClock.sleep(900)
                    assertEquals("The Back gesture closed the app (round $round)", Lifecycle.State.RESUMED, scenario.state)
                    assertTrue("The Back gesture did not return to Albums (round $round)", top(albums))
                }
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            if (!wasGestural) shell("cmd overlay disable $gestural")
        }
    }

    @Test fun overlappingSwipesAlwaysSettleOnOneWholePage() {
        grantImageAccess()
        ActivityScenario.launch(MainActivity::class.java).use {
            val timeline = context.getString(DesignR.string.design_nav_timeline)
            requireNotNull(device.wait(Until.findObject(By.text(timeline)), DEADLINE))
            device.findObjects(By.text(timeline)).maxByOrNull { it.visibleBounds.bottom }?.click()
            assertTrue(top(timeline))
            SystemClock.sleep(600)
            val home = titles().single().bounds.left
            val w = device.displayWidth
            val y = device.displayHeight * 55 / 100
            val bar = device.findObjects(By.text(context.getString(DesignR.string.design_nav_albums)))
                .maxBy { it.visibleBounds.bottom }.visibleBounds
            val (start, end) = w * 4 / 5 to w / 7
            val burst = "input swipe $start $y $end $y 80; sleep 0.2; input swipe $start $y $end $y 80; sleep 0.1; " +
                "input swipe $end $y $start $y 80; input swipe $start $y $end $y 60; sleep 0.3; " +
                "input tap ${bar.centerX()} ${bar.centerY()}; input swipe $start $y $end $y 70; input swipe $end $y $start $y 70"
            repeat(6) { round ->
                shell(burst)
                SystemClock.sleep(1_200)
                assertSettled("after burst $round", home)
            }
            val before = shownRoot()
            shell(if (before == timeline) "input swipe $start $y $end $y 120" else "input swipe $end $y $start $y 120")
            SystemClock.sleep(1_200)
            assertSettled("after a final swipe", home)
            assertTrue("Swiping stopped working", shownRoot() != before)
        }
    }

    private val roots get() = listOf(
        DesignR.string.design_nav_timeline, DesignR.string.design_nav_albums, DesignR.string.design_nav_folders,
        DesignR.string.design_nav_memories, DesignR.string.design_nav_trash,
    ).map(context::getString)

    private data class Title(val text: String, val bounds: Rect)

    private fun titles(): List<Title> {
        repeat(5) {
            try {
                return roots.flatMap { label -> device.findObjects(By.text(label)) }
                    .map { Title(it.text, it.visibleBounds) }
                    .filter { it.bounds.top < device.displayHeight / 5 }
            } catch (_: StaleObjectException) {
                SystemClock.sleep(50)
            }
        }
        error("The screen never held still long enough to read")
    }

    private fun shownRoot(): String? = titles().singleOrNull()?.text

    private fun assertSettled(moment: String, home: Int) {
        fun settled(shown: List<Title>) = shown.size == 1 && kotlin.math.abs(shown.single().bounds.left - home) <= 3
        val deadline = SystemClock.uptimeMillis() + 2_000
        var shown = titles()
        while (!settled(shown) && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(100)
            shown = titles()
        }
        assertTrue("A page stopped part way $moment: ${shown.map { "${it.text}@${it.bounds.left}" }}, expected x=$home", settled(shown))
    }

    private fun top(label: String): Boolean {
        val deadline = SystemClock.uptimeMillis() + 3_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (titles().any { it.text == label }) return true
            SystemClock.sleep(50)
        }
        return false
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun edgeBackGesture() {
        val y = device.displayHeight / 2
        shell("input swipe 2 $y ${device.displayWidth / 2} $y 250")
    }

    private fun insertImage(path: String, name: String): Uri {
        val uri = requireNotNull(context.contentResolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, path)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            },
        ))
        context.contentResolver.openOutputStream(uri, "w").use { stream ->
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff4477aa.toInt())
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(stream)))
            bitmap.recycle()
        }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun grantImageAccess() = instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)

    private companion object {
        const val DEADLINE = 10_000L
    }
}
