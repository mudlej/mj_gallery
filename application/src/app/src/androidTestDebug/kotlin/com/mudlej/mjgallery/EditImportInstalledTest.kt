package com.mudlej.mjgallery

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.withoutBidiControls
import com.mudlej.mjgallery.media.edit.EditInbox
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
class EditImportInstalledTest {
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(MediaManagementGrantRule()).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val created = mutableListOf<Uri>()
    private val inbox = EditInbox.directory(context)
    private lateinit var before: Set<String>

    @Before fun grant() {
        if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                .forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        } else {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        before = slots()
        EditImportFixtures.seed(context)
    }

    @After fun clean() {
        created.distinct().forEach { runCatching { resolver.delete(it, null, null) } }
    }

    private fun slots() = inbox.list()?.toSet() ?: emptySet()

    private fun assertInboxEmptied() {
        compose.waitUntil(10_000) { (slots() - before).isEmpty() }
        assertEquals(emptySet<String>(), slots() - before)
    }

    private fun edit(uri: Uri, type: String?) = Intent(Intent.ACTION_EDIT).apply {
        if (type == null) data = uri else setDataAndType(uri, type)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private class Call(val scenario: ActivityScenario<ComponentActivity>, private val compose: ComposeTestRule) : AutoCloseable {
        @Volatile private var received: ActivityResult? = null
        fun accept(result: ActivityResult) { received = result }
        fun result(timeout: Long = 60_000): ActivityResult {
            compose.waitUntil(timeout) { received != null }
            return received!!
        }
        override fun close() = scenario.close()
    }

    private fun launch(name: String, type: String?) = launch(EditImportFixtures.uri(name), type)

    private fun launch(uri: Uri, type: String?): Call {
        val call = Call(ActivityScenario.launch(ComponentActivity::class.java), compose)
        call.scenario.onActivity { caller ->
            caller.activityResultRegistry.register("edit", ActivityResultContracts.StartActivityForResult(), call::accept)
                .launch(edit(uri, type).setClass(context, EditIntentActivity::class.java))
        }
        return call
    }

    private fun present(tag: String) = runCatching { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun text(tag: String) = withoutBidiControls(compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        .config[SemanticsProperties.Text].joinToString(""))

    private fun saveAsCopyOnly() {
        compose.waitUntil(10_000) { present("editor-save-copy") }
        assertTrue(present("editor-copy-only"))
        assertFalse(present("editor-replace"))
        assertTrue(present("editor-remove-metadata"))
        compose.onNodeWithTag("editor-save-copy").performClick()
    }

    private fun saved(call: Call): Uri {
        val result = call.result()
        assertEquals(Activity.RESULT_OK, result.resultCode)
        val output = requireNotNull(result.data?.data)
        created += output
        assertEquals("media", output.authority)
        assertTrue(result.data!!.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
        return output
    }

    private fun column(uri: Uri, name: String): String? =
        resolver.query(uri, arrayOf(name), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun ours(intent: Intent) = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .filter { it.activityInfo.packageName == context.packageName }.map { it.activityInfo.name }

    @Test fun androidOffersTheEditEntryForAnotherAppsFileWithOrWithoutAType() {
        val entry = listOf(EditIntentActivity::class.java.name)
        assertEquals(entry, ours(edit(EditImportFixtures.uri(EditImportFixtures.PHOTO), "image/jpeg")))
        assertEquals(entry, ours(edit(EditImportFixtures.uri(EditImportFixtures.PHOTO), null)))
        assertEquals(entry, ours(edit(EditImportFixtures.uri(EditImportFixtures.CLIP), null)))
    }

    @Test fun anImportedPhotoIsEditedAndSavedAsACopyWithItsOwnCaptureDateAndASafeName() {
        launch(EditImportFixtures.PHOTO, "image/jpeg").use { call ->
            compose.waitUntil(30_000) { present("editor-crop-size") }
            assertEquals(1, (slots() - before).size)
            assertEquals("64 × 48", text("editor-crop-size"))
            compose.onNode(hasContentDescription("Rotate right")).performClick()
            compose.waitUntil(5_000) { runCatching { text("editor-crop-size") == "48 × 64" }.getOrDefault(false) }
            compose.onNodeWithTag("editor-save").performClick()
            saveAsCopyOnly()
            val output = saved(call)
            assertEquals(listOf("images", "media"), output.pathSegments.drop(1).take(2))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(output)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals(48 to 64, bounds.outWidth to bounds.outHeight)
            assertEquals("evilphoto.jpg_edited.jpg", column(output, MediaStore.MediaColumns.DISPLAY_NAME))
            assertEquals("Pictures/MJ Gallery/", column(output, MediaStore.MediaColumns.RELATIVE_PATH))
            assertEquals(EditImportFixtures.PHOTO_TAKEN_MILLIS.toString(), column(output, MediaStore.MediaColumns.DATE_TAKEN))
        }
        assertInboxEmptied()
    }

    @Test fun anImportedGifIsTrimmedAndSavedAsACopy() {
        launch(EditImportFixtures.GIF, "image/gif").use { call ->
            compose.waitUntil(30_000) { present("editor-trim-start-slider") }
            compose.onNodeWithTag("editor-trim-start-slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(500f) }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("editor-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("editor-save").performClick()
            saveAsCopyOnly()
            val output = saved(call)
            assertEquals("image/gif", resolver.getType(output))
            assertEquals("hidden_edited.gif", column(output, MediaStore.MediaColumns.DISPLAY_NAME))
            val bytes = resolver.openInputStream(output)!!.use { it.readBytes() }
            assertTrue(bytes.size < EditImportFixtures.gif(4).size)
        }
        assertInboxEmptied()
    }

    @Test fun anImportedVideoIsTrimmedAndSavedAsACopy() {
        launch(EditImportFixtures.CLIP, "video/mp4").use { call ->
            compose.waitUntil(40_000) { present("editor-trim-end-slider") }
            compose.onNodeWithTag("editor-trim-end-slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(2_000f) }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("editor-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("editor-save").performClick()
            saveAsCopyOnly()
            val output = saved(call)
            assertEquals(listOf("video", "media"), output.pathSegments.drop(1).take(2))
            assertEquals("MJ_import_edited.mp4", column(output, MediaStore.MediaColumns.DISPLAY_NAME))
            val duration = MediaMetadataRetriever().run {
                try { setDataSource(context, output); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() } finally { release() }
            }
            assertTrue("$duration", duration != null && duration in 1_500L..2_500L)
        }
        assertInboxEmptied()
    }

    @Test fun leavingAnImportedFileWithoutSavingReturnsCanceledAndEmptiesTheInbox() {
        launch(EditImportFixtures.PHOTO, "image/jpeg").use { call ->
            compose.waitUntil(30_000) { present("editor-crop-size") }
            androidx.test.uiautomator.UiDevice.getInstance(instrumentation).pressBack()
            assertEquals(Activity.RESULT_CANCELED, call.result().resultCode)
        }
        assertInboxEmptied()
    }

    private fun refusedWith(name: String, type: String, message: String, timeout: Long = 60_000) =
        refusedWith(EditImportFixtures.uri(name), type, message, timeout)

    private fun refusedWith(uri: Uri, type: String, message: String, timeout: Long = 60_000) {
        launch(uri, type).use { call ->
            compose.waitUntil(timeout) { present("edit-entry-message") }
            assertEquals(message, text("edit-entry-message"))
            compose.onNode(hasText("OK")).performClick()
            assertEquals(Activity.RESULT_CANCELED, call.result().resultCode)
        }
        assertInboxEmptied()
    }

    @Test fun aFileLargerThanThePhotoCapIsRefusedWithTheCapAlthoughItClaimsToBeSmall() {
        val cap = Formatter.formatShortFileSize(context, 256L shl 20)
        refusedWith(EditImportFixtures.HUGE, "image/jpeg", context.getString(R.string.mj_edit_entry_too_large, cap))
    }

    @Test fun bytesNoEditorReadsAreRefusedByFormatWhateverTheTypeSays() {
        refusedWith(EditImportFixtures.GARBAGE, "image/png", context.getString(R.string.mj_edit_entry_format))
    }

    @Test fun aMissingFileOrProviderIsReportedAsTheOtherAppFailing() {
        val failed = context.getString(R.string.mj_edit_entry_provider_failed)
        refusedWith("missing.jpg", "image/jpeg", failed)
        refusedWith(Uri.parse("content://com.example.missing.provider/a.png"), "image/png", failed)
    }

    @Test fun aStalledCopyShowsProgressAndCancelReturnsCanceled() {
        launch(EditImportFixtures.STALL, "image/jpeg").use { call ->
            compose.waitUntil(20_000) { present("edit-entry-copying") }
            compose.onNodeWithTag("edit-entry-cancel").performClick()
            assertEquals(Activity.RESULT_CANCELED, call.result().resultCode)
        }
        assertInboxEmptied()
    }

    @Test fun aProviderThatStopsSendingIsReportedAfterTheStallTime() {
        refusedWith(EditImportFixtures.STALL, "image/jpeg", context.getString(R.string.mj_edit_entry_provider_stalled), timeout = 70_000)
    }
}
