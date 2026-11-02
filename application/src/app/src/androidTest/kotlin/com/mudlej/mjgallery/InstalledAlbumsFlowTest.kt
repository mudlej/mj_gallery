package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledAlbumsFlowTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test
    fun physicalAlbumOpensRecreatesAndReturnsToAlbums() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        grantImageAccess(context)
        val device = UiDevice.getInstance(instrumentation)
        val token = System.nanoTime().toString()
        val albumName = "MJAlbumsStage2$token"
        val path = "Pictures/$albumName/"
        val names = listOf("new-$token.png", "old-$token.png")
        val uris = mutableListOf<Uri>()
        try {
            names.forEachIndexed { index, name ->
                uris += insertImage(
                    context,
                    path,
                    name,
                    if (index == 0) 0xff336699.toInt() else 0xffaa6633.toInt(),
                )
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val albumsLabel = context.getString(DesignR.string.design_nav_albums)
                val albums = device.wait(Until.findObject(By.text(albumsLabel)), DEADLINE_MILLIS)
                assertNotNull("Albums root action was not visible", albums)
                albums.click()

                val card = device.wait(Until.findObject(By.text(albumName)), DEADLINE_MILLIS)
                assertNotNull("Fixture physical album was not shown", card)
                card.click()

                names.forEach { name ->
                    assertNotNull(
                        "Album detail did not show $name",
                        device.wait(Until.findObject(By.descContains(name)), DEADLINE_MILLIS),
                    )
                }
                assertFalse("Root navigation remained visible in Album detail", device.hasObject(By.text(albumsLabel)))

                scenario.recreate()
                assertNotNull(
                    "Album identity did not survive Activity recreation",
                    device.wait(Until.findObject(By.text(albumName)), DEADLINE_MILLIS),
                )
                val back = device.wait(
                    Until.findObject(By.desc(context.getString(BrowseR.string.browse_back_to_albums))),
                    DEADLINE_MILLIS,
                )
                assertNotNull("Album Back action was not reachable", back)
                back.click()
                assertNotNull(
                    "Back did not return to the Album card",
                    device.wait(Until.findObject(By.text(albumName)), DEADLINE_MILLIS),
                )
                assertNotNull(
                    "Root navigation was not restored after Back",
                    device.wait(Until.findObject(By.text(albumsLabel)), DEADLINE_MILLIS),
                )
            }
        } finally {
            uris.forEach { uri -> context.contentResolver.delete(uri, null, null) }
        }
    }

    private fun insertImage(context: Context, path: String, name: String, color: Int): Uri {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(
            context.contentResolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, path)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                },
            ),
        )
        try {
            context.contentResolver.openOutputStream(uri, "w").use { stream ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(stream)))
                } finally {
                    bitmap.recycle()
                }
            }
            context.contentResolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null,
            )
            return uri
        } catch (failure: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw failure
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

    companion object {
        private const val DEADLINE_MILLIS = 10_000L
    }
}
