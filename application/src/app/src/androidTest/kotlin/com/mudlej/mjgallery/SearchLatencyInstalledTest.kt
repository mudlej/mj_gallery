package com.mudlej.mjgallery

import android.Manifest
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import com.mudlej.mjgallery.library.LibraryState
import java.io.File
import java.util.regex.Pattern
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchLatencyInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = MediaManagementGrantRule()

    @Test
    fun typedQueriesReachTheirResults() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        assumeTrue("Skipped: set debug.mjgallery.searchlatency to 1 to measure",
            device.executeShellCommand("getprop debug.mjgallery.searchlatency").trim() == "1")
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val stem = context.contentResolver.query(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            arrayOf(MediaStore.Images.Media.DISPLAY_NAME), "${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0",
            null, "${MediaStore.Images.Media._ID} DESC")?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).substringBeforeLast('.') else null
        }
        assumeTrue("Skipped: needs an image with a name of five characters or more", stem != null && stem.length >= 5)
        val queries = listOf(stem!!.take(3), stem.take(5), stem, "zq${System.nanoTime()}=none")
        val timings = mutableListOf<String>()
        fun shown(selector: BySelector, timeout: Long): Boolean {
            val deadline = SystemClock.uptimeMillis() + timeout
            do {
                instrumentation.uiAutomation.dropCachedTree()
                if (device.hasObject(selector)) return true
                SystemClock.sleep(8)
            } while (SystemClock.uptimeMillis() < deadline)
            return false
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var items = -1
                val ready = SystemClock.uptimeMillis() + 90_000
                while (items < 0 && SystemClock.uptimeMillis() < ready) {
                    scenario.onActivity { activity ->
                        val state = (activity.application as MjGalleryApplication).libraryCoordinator.state.value
                        if (state is LibraryState.Ready && !state.refreshing) items = state.itemCount
                    }
                    SystemClock.sleep(100)
                }
                assertNotNull("The library did not become ready", items.takeIf { it >= 0 })
                timings += "items=$items"
                SystemClock.sleep(SETTLE_MILLIS)
                assertNotNull(device.findObject(By.text(context.getString(DesignR.string.design_nav_timeline)))?.also { it.click() })
                assertNotNull(shown(By.desc(context.getString(BrowseR.string.browse_search)), 5_000).takeIf { it })
                device.findObject(By.desc(context.getString(BrowseR.string.browse_search))).click()
                assertNotNull(shown(By.res("library-search"), 5_000).takeIf { it })
                val start = By.text(context.getString(BrowseR.string.browse_search_start_title))
                val none = By.text(context.getString(BrowseR.string.browse_empty_search_title))
                val tile = By.res(Pattern.compile("selectable-media:.*"))
                for (entry in queries) {
                    val query = entry.substringBefore('=')
                    val expected = if (entry.substringAfter('=', "") == "none") none else tile
                    repeat(SAMPLES) { iteration ->
                        device.findObject(By.res("library-search")).text = ""
                        assertNotNull("start state", shown(start, 5_000).takeIf { it })
                        val field = device.findObject(By.res("library-search"))
                        val started = SystemClock.elapsedRealtimeNanos()
                        field.text = query
                        assertNotNull("$query/$iteration: results did not appear", shown(expected, 5_000).takeIf { it })
                        timings += "query=$query iteration=$iteration resultMs=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}"
                        println("Search latency: ${timings.last()}")
                    }
                }
            }
        } finally {
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
            arguments.getString("additionalTestOutputDir")?.let { File(it, "search-latency.txt").writeText(timings.joinToString("\n", postfix = "\n")) }
        }
    }

    private companion object {
        const val SAMPLES = 7
        const val SETTLE_MILLIS = 3_000L
    }
}
