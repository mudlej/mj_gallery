package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.library.LibraryState
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureDatePassInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = MediaManagementGrantRule()

    @Test
    fun theBackgroundExifPassOverTheSeededLibraryFinishesWhilePickupStaysFast() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val application = context.applicationContext as MjGalleryApplication
        val resolver = context.contentResolver
        val uris = ArrayList<Uri>()
        val pickups = ArrayList<Long>()
        val duringPass = ArrayList<Long>()
        val launched = SystemClock.elapsedRealtime()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                var ready = 0L
                var items = 0
                var checked = 0L
                val deadline = launched + 10 * 60_000L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val state = application.libraryCoordinator.state.value
                    if (ready == 0L && state is LibraryState.Ready && !state.refreshing) {
                        ready = SystemClock.elapsedRealtime()
                        items = state.itemCount
                    }
                    if (ready != 0L && SystemClock.elapsedRealtime() - checked > 1_000L) {
                        checked = SystemClock.elapsedRealtime()
                        if (passDone(context)) break
                    }
                    if (ready != 0L && pickups.size < 20 && SystemClock.elapsedRealtime() - ready > 1_000L * (pickups.size + 1)) {
                        val running = !passDone(context)
                        val pickup = publishAndWait(application, uris)
                        pickups += pickup
                        if (running) duringPass += pickup
                    }
                    SystemClock.sleep(50)
                }
                val done = SystemClock.elapsedRealtime()
                check(ready != 0L) { "the library never became ready" }
                assumeTrue("no seeded corpus", items >= 1_000)
                Log.i(TAG, "exifPass items=$items indexedAfterLaunch=${ready - launched}ms passWithSettle=${done - ready}ms " +
                    "pending=${application.captureDates.pending.value} pickupDuringPass=${duringPass.sorted()} " +
                    "median=${duringPass.sorted().getOrNull(duringPass.size / 2)}")
                check(passDone(context)) { "the pass did not finish" }
                check(pickups.none { it < 0L }) { "a published photo was not picked up within 10 s: $pickups" }
                check(duringPass.size >= 3) { "only ${duringPass.size} pickups were measured while the pass ran" }
            }
        } finally {
            uris.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun publishAndWait(application: MjGalleryApplication, uris: MutableList<Uri>): Long {
        val resolver = application.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "mj-pass-${System.nanoTime()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJPassPickup/")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        uris += uri
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        resolver.openOutputStream(uri, "w").use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it)) }
        bitmap.recycle()
        val before = (application.libraryCoordinator.state.value as? LibraryState.Ready)?.itemCount ?: 0
        val started = SystemClock.elapsedRealtime()
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        while (SystemClock.elapsedRealtime() - started < 10_000L) {
            val count = (application.libraryCoordinator.state.value as? LibraryState.Ready)?.itemCount ?: 0
            if (count > before) return SystemClock.elapsedRealtime() - started
            SystemClock.sleep(5)
        }
        return -1L
    }

    private fun passDone(context: android.content.Context): Boolean = android.database.sqlite.SQLiteDatabase.openDatabase(
        context.getDatabasePath("mj-library.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
    ).use { db ->
        db.rawQuery("SELECT ruleVersion FROM date_rule_state WHERE volumeName = 'external_primary'", null).use {
            it.moveToFirst() && it.getInt(0) == com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
        }
    }

    private companion object {
        const val TAG = "MJLocalCapture"
    }
}
