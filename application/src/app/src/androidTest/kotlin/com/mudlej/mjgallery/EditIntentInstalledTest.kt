package com.mudlej.mjgallery

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.design.withoutBidiControls
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditIntentInstalledTest {
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(MediaManagementGrantRule()).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val token = "EditIntent${System.nanoTime()}"
    private val created = mutableListOf<Uri>()

    @Before fun grant() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    @After fun clean() {
        resolver.query(MediaStore.Images.Media.getContentUri("external"), arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$token%"), null)?.use { cursor ->
            while (cursor.moveToNext()) created += ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
        }
        created.distinct().forEach { runCatching { resolver.delete(it, null, null) } }
    }

    private fun seed(): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$token.png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        created += uri
        resolver.openOutputStream(uri)!!.use { output ->
            val image = Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888)
            try { image.eraseColor(0xFF3366CC.toInt()); check(image.compress(Bitmap.CompressFormat.PNG, 100, output)) } finally { image.recycle() }
        }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private fun edit(uri: Uri, type: String = "image/png") = Intent(Intent.ACTION_EDIT).setDataAndType(uri, type)

    private class Call(val scenario: ActivityScenario<ComponentActivity>, private val compose: ComposeTestRule) : AutoCloseable {
        @Volatile private var received: ActivityResult? = null
        fun accept(result: ActivityResult) { received = result }
        val result: ActivityResult get() {
            compose.waitUntil(60_000) { received != null }
            return received!!
        }
        override fun close() = scenario.close()
    }

    private fun launch(uri: Uri, type: String = "image/png"): Call {
        val call = Call(ActivityScenario.launch(ComponentActivity::class.java), compose)
        call.scenario.onActivity { caller ->
            caller.activityResultRegistry.register("edit", ActivityResultContracts.StartActivityForResult(), call::accept)
                .launch(edit(uri, type).setClass(context, EditIntentActivity::class.java))
        }
        return call
    }

    private fun ours(intent: Intent) = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .filter { it.activityInfo.packageName == context.packageName }.map { it.activityInfo.name }

    private fun awaitEditor() {
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("editor-save")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("editor-crop-size")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun cropSize() = withoutBidiControls(compose.onNodeWithTag("editor-crop-size", useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

    @Test fun androidListsOnlyTheEditEntryForContentImages() {
        val image = seed()
        assertEquals(listOf(EditIntentActivity::class.java.name), ours(edit(image)))
        assertEquals(listOf(EditIntentActivity::class.java.name), ours(edit(image, "image/jpeg")))
        assertTrue(ours(edit(Uri.parse("content://media/external/video/media/1"), "video/mp4")).isEmpty())
        assertTrue(ours(edit(Uri.parse("file:///sdcard/Pictures/a.png"))).isEmpty())
        val info = context.packageManager.getActivityInfo(ComponentName(context, EditIntentActivity::class.java), 0)
        assertTrue(info.exported)
        assertEquals("", info.taskAffinity ?: "")
        assertFalse(context.packageManager.getActivityInfo(ComponentName(context, EditorActivity::class.java), 0).exported)
    }

    @Test fun aMediaStoreImageOpensTheEditorAndSaveAsCopyReturnsTheNewImage() {
        val source = seed()
        val generic = Uri.parse("content://media/external/images/media/${ContentUris.parseId(source)}")
        launch(generic).use { call ->
            awaitEditor()
            assertEquals("60 × 40", cropSize())
            compose.onNode(hasContentDescription("Rotate right")).performClick()
            compose.waitUntil(5_000) { runCatching { cropSize() == "40 × 60" }.getOrDefault(false) }
            compose.onNodeWithTag("editor-save").performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("editor-save-copy")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("editor-save-copy").performClick()
            val result = call.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            val output = requireNotNull(result.data?.data)
            created += output
            assertNotEquals(source, output)
            assertEquals("media", output.authority)
            assertTrue(result.data!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(output)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals(40, bounds.outWidth)
            assertEquals(60, bounds.outHeight)
        }
    }

    @Test fun leavingTheEditorWithoutSavingReturnsCanceled() {
        val source = seed()
        launch(source).use { call ->
            awaitEditor()
            UiDevice.getInstance(instrumentation).pressBack()
            assertEquals(Activity.RESULT_CANCELED, call.result.resultCode)
        }
    }

    @Test fun refusedRequestsShowAMessageAndFinish() {
        val cases = listOf(
            Uri.parse("file:///sdcard/Pictures/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://${context.packageName}.privateshare/share/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://${context.packageName}.diagnostics/exports/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://com.example.missing.provider/a.png") to R.string.mj_edit_entry_not_in_library,
            Uri.parse("content://media/external/video/media/1") to R.string.mj_edit_entry_video,
            Uri.parse("content://media/external_primary/images/media/${Long.MAX_VALUE / 1000}") to R.string.mj_edit_entry_unreadable,
        )
        cases.forEach { (uri, message) ->
            launch(uri).use { call ->
                compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("edit-entry-message")).fetchSemanticsNodes().isNotEmpty() }
                val shown = compose.onNodeWithTag("edit-entry-message", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString("")
                assertEquals(uri.toString(), context.getString(message), shown)
                compose.onNode(hasText("OK")).performClick()
                assertEquals(uri.toString(), Activity.RESULT_CANCELED, call.result.resultCode)
            }
        }
    }
}
