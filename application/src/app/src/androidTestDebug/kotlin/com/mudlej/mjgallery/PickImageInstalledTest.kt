package com.mudlej.mjgallery

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PickImageInstalledTest {
    @get:Rule val mediaManagement = MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val device = UiDevice.getInstance(instrumentation)
    private val token = "MJPick${System.nanoTime()}"
    private val imageName = "$token.png"
    private val videoName = "$token.mp4"
    private val clip = File(context.cacheDir, videoName)
    private val created = mutableListOf<Uri>()
    private lateinit var image: Uri

    @Before fun seed() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        image = insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), imageName, "image/png",
            "Pictures/$token/") { output ->
            val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
            try { bitmap.eraseColor(0xFF2E7D32.toInt()); check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
            finally { bitmap.recycle() }
        }
        createViewerTestVideo(clip)
        insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), videoName, "video/mp4",
            "Movies/$token-clips/") { output -> clip.inputStream().use { it.copyTo(output) } }
    }

    @After fun clean() {
        created.forEach { runCatching { resolver.delete(it, null, null) } }
        clip.delete()
    }

    @Test fun tappingAnImageInTheTimelineReturnsItsContentUri() {
        launch().use { scenario ->
            title()
            tile(imageName).click()
            assertPicked(scenario)
        }
    }

    @Test fun anImageIsPickedFromAnAlbumThatSurvivesRecreation() {
        launch().use { scenario ->
            openAlbum()
            tile(imageName)
            scenario.recreate()
            assertNotNull("The opened album did not survive recreation", device.wait(Until.findObject(By.text(token)), DEADLINE))
            tile(imageName).click()
            assertPicked(scenario)
        }
    }

    @Test fun backLeavesAnAlbumThenCancelsAndCloseCancels() {
        launch().use { scenario ->
            openAlbum()
            tile(imageName)
            device.pressBack()
            assertNotNull("Back did not return to Albums", device.wait(Until.findObject(By.text(label(DesignR.string.design_nav_albums))), DEADLINE))
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            device.pressBack()
            assertCancelled(scenario)
        }
        launch().use { scenario ->
            title()
            requireNotNull(device.wait(Until.findObject(By.desc(label(BrowseR.string.browse_pick_close))), DEADLINE)) {
                "The Close action was not shown"
            }.click()
            assertCancelled(scenario)
        }
    }

    @Test fun aVideoTapDoesNothingAndALongPressSelectsNothing() {
        launch().use { scenario ->
            title()
            tile(videoName).click()
            device.waitForIdle()
            title()
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            tile(videoName).longClick()
            device.waitForIdle()
            assertFalse("A long press started a selection", device.wait(Until.hasObject(By.text(
                context.resources.getQuantityString(BrowseR.plurals.browse_selection_count, 1, "1"))), 1_500))
            title()
            listOf(DesignR.string.design_settings, BrowseR.string.browse_share, BrowseR.string.browse_trash).forEach {
                assertFalse("The picker offered '${label(it)}'", device.hasObject(By.desc(label(it))))
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    private fun launch() = ActivityScenario.launchActivityForResult<PickImageActivity>(PickImage().createIntent(context, Unit))

    private fun label(id: Int) = context.getString(id)

    private fun title(): UiObject2 = requireNotNull(device.wait(Until.findObject(By.text(label(R.string.mj_pick_image_title))), DEADLINE)) {
        "The picker title was not shown"
    }

    private fun tile(name: String): UiObject2 = requireNotNull(device.wait(Until.findObject(By.descContains(name)), DEADLINE)) {
        "The picker did not show $name"
    }

    private fun openAlbum() {
        title()
        requireNotNull(device.wait(Until.findObject(By.text(label(DesignR.string.design_nav_albums))), DEADLINE)).click()
        requireNotNull(device.wait(Until.findObject(By.text(token)), DEADLINE)) { "The seeded album was not shown" }.click()
    }

    private fun assertPicked(scenario: ActivityScenario<PickImageActivity>) {
        val result = scenario.result
        assertEquals(Activity.RESULT_OK, result.resultCode)
        val picked = requireNotNull(PickImage().parseResult(result.resultCode, result.resultData))
        assertEquals("content", picked.scheme)
        assertEquals(MediaStore.AUTHORITY, picked.authority)
        assertEquals(ContentUris.parseId(image), ContentUris.parseId(picked))
        assertTrue(resolver.getType(picked).orEmpty().startsWith("image/"))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(picked)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        assertEquals(48 to 32, bounds.outWidth to bounds.outHeight)
        assertNull(result.resultData.extras)
        assertEquals(0, result.resultData.flags)
    }

    private fun assertCancelled(scenario: ActivityScenario<PickImageActivity>) {
        val result = scenario.result
        assertEquals(Activity.RESULT_CANCELED, result.resultCode)
        assertNull(PickImage().parseResult(result.resultCode, result.resultData))
    }

    private fun insert(collection: Uri, name: String, mime: String, path: String, write: (java.io.OutputStream) -> Unit): Uri {
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        created += uri
        resolver.openOutputStream(uri)!!.use(write)
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private companion object {
        const val DEADLINE = 15_000L
    }
}
