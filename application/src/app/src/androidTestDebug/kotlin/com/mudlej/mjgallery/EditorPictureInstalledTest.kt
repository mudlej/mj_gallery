package com.mudlej.mjgallery

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.feature.editor.R as EditorR
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorPictureInstalledTest {
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(MediaManagementGrantRule()).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val device = UiDevice.getInstance(instrumentation)
    private val token = "MJPicture${System.nanoTime()}"
    private val pickName = "$token-pick.png"
    private val created = mutableListOf<Uri>()
    private val green = 0xFF2E7D32.toInt()
    private val blue = 0xFF3366CC.toInt()
    @Volatile private var received: ActivityResult? = null

    @Before fun grant() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
    }

    @After fun clean() {
        created.forEach { runCatching { resolver.delete(it, null, null) } }
    }

    private fun seed(name: String, width: Int, height: Int, color: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        created += uri
        resolver.openOutputStream(uri)!!.use { output ->
            val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try { image.eraseColor(color); check(image.compress(Bitmap.CompressFormat.PNG, 100, output)) } finally { image.recycle() }
        }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private fun present(tag: String) = runCatching { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun selected(name: String) = runCatching {
        compose.onAllNodes(hasTestTag("editor-markup-overlay") and hasContentDescription(name, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)

    private fun awaitChooser() = compose.waitUntil(DEADLINE) {
        runCatching { compose.onAllNodes(hasText(context.getString(R.string.mj_pick_image_title))).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    }

    private fun tile() = hasContentDescription(pickName, substring = true)

    @Test fun pictureOpensTheChooserAndATappedImageIsPlacedSelectedAndSaved() {
        val photo = seed("$token-photo.png", 240, 160, blue)
        seed(pickName, 48, 32, green)
        ActivityScenario.launch(ComponentActivity::class.java).use { caller ->
            caller.onActivity { activity ->
                activity.activityResultRegistry.register("edit", ActivityResultContracts.StartActivityForResult()) { received = it }
                    .launch(Intent(Intent.ACTION_EDIT).setDataAndType(photo, "image/png").setClass(context, EditIntentActivity::class.java))
            }
            compose.waitUntil(DEADLINE) { present("editor-save") && present("editor-tools") }
            compose.onNode(hasText(context.getString(EditorR.string.editor_tool_markup))).performScrollTo().performClick()
            compose.waitUntil(DEADLINE) { present("editor-mark-mode-PICTURE") }

            compose.onNodeWithTag("editor-mark-mode-PICTURE").performClick()
            awaitChooser()
            device.pressBack()
            compose.waitUntil(DEADLINE) { present("editor-mark-mode-PICTURE") && !present("editor-mark-delete") }
            compose.waitForIdle()
            assertFalse("A cancelled choice placed something", present("editor-mark-delete"))

            compose.onNodeWithTag("editor-mark-mode-PICTURE").performClick()
            awaitChooser()
            compose.waitUntil(DEADLINE) { runCatching { compose.onAllNodes(tile()).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
            compose.onNode(tile()).performClick()
            compose.waitUntil(DEADLINE) { selected("Picture 1") }
            assertTrue(present("editor-mark-delete"))
            assertFalse(present("editor-mark-width-THIN"))

            compose.onNodeWithTag("editor-save").performClick()
            compose.waitUntil(DEADLINE) { present("editor-save-copy") }
            compose.onNodeWithTag("editor-save-copy").performClick()
            compose.waitUntil(60_000) { received != null }
            val result = received!!
            assertEquals(Activity.RESULT_OK, result.resultCode)
            val output = requireNotNull(result.data?.data)
            created += output
            val saved = resolver.openInputStream(output)!!.use { BitmapFactory.decodeStream(it) }
            assertEquals(240 to 160, saved.width to saved.height)
            assertTrue("the picture is in the middle: ${Integer.toHexString(saved.getPixel(120, 80))}", near(saved.getPixel(120, 80), green))
            assertTrue("two fifths of the shorter side wide", near(saved.getPixel(92, 80), green) && near(saved.getPixel(147, 80), green))
            assertTrue("and in its own proportions", near(saved.getPixel(120, 62), green) && near(saved.getPixel(120, 97), green))
            assertEquals("the photo around it is untouched", blue, saved.getPixel(80, 80))
            assertEquals(blue, saved.getPixel(120, 50))
        }
    }

    private fun near(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) <= 12 && abs(Color.green(a) - Color.green(b)) <= 12 &&
        abs(Color.blue(a) - Color.blue(b)) <= 12

    private companion object {
        const val DEADLINE = 15_000L
    }
}
