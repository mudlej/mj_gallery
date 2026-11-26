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
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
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
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.File
import java.io.OutputStream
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
        if (Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
                .forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        } else {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    @After fun clean() {
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).forEach { collection ->
            resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$token%"), null)?.use { cursor ->
                while (cursor.moveToNext()) created += ContentUris.withAppendedId(collection, cursor.getLong(0))
            }
        }
        created.distinct().forEach { runCatching { resolver.delete(it, null, null) } }
        clip.delete()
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

    private val clip = File(context.cacheDir, "$token.mp4")

    private fun seedVideo(name: String = "$token.mp4", mime: String = "video/mp4", write: (OutputStream) -> Unit = { output ->
        if (!clip.exists()) createViewerTestVideo(clip)
        clip.inputStream().use { it.copyTo(output) }
    }): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/$token/")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        created += uri
        resolver.openOutputStream(uri)!!.use(write)
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private fun seedGif(frames: Int): Uri {
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$token-$frames.gif")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        created += uri
        resolver.openOutputStream(uri)!!.use { it.write(gifFrames(frames)) }
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
        return uri
    }

    private fun gifFrames(frames: Int): ByteArray = java.io.ByteArrayOutputStream().apply {
        fun raw(vararg bytes: Int) = bytes.forEach(::write)
        write("GIF89a".toByteArray(Charsets.US_ASCII))
        raw(1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 255, 64, 32)
        repeat(frames) { index -> raw(0x21, 0xf9, 4, 0, 50, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, if (index % 2 == 0) 0x44 else 0x4c, 1, 0) }
        raw(0x3b)
    }.toByteArray()

    private fun gifImages(bytes: ByteArray): Int {
        var at = 13 + if (bytes[10].toInt() and 0x80 != 0) 3 shl ((bytes[10].toInt() and 7) + 1) else 0
        var images = 0
        fun skipBlocks() { while (bytes[at].toInt() != 0) at += (bytes[at].toInt() and 0xff) + 1; at++ }
        while (bytes[at].toInt() and 0xff != 0x3b) {
            when (bytes[at].toInt() and 0xff) {
                0x21 -> { at += 2; skipBlocks() }
                0x2c -> {
                    val packed = bytes[at + 9].toInt()
                    at += 10 + if (packed and 0x80 != 0) 3 shl ((packed and 7) + 1) else 0
                    at++
                    skipBlocks()
                    images++
                }
                else -> error("Unexpected GIF block at $at")
            }
        }
        return images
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
        compose.waitUntil(15_000) { present("editor-save") }
        compose.waitUntil(15_000) { present("editor-crop-size") }
    }

    private fun present(tag: String) = runCatching { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

    private fun awaitVideoEditor() {
        compose.waitUntil(20_000) { present("editor-trim-end-slider") }
        compose.waitUntil(5_000) { present("editor-save") }
    }

    private fun cropSize() = withoutBidiControls(compose.onNodeWithTag("editor-crop-size", useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString(""))

    @Test fun androidListsOnlyTheEditEntryForContentImagesAndVideos() {
        val image = seed()
        val entry = listOf(EditIntentActivity::class.java.name)
        assertEquals(entry, ours(edit(image)))
        assertEquals(entry, ours(edit(image, "image/jpeg")))
        assertEquals(entry, ours(edit(Uri.parse("content://media/external/video/media/1"), "video/mp4")))
        assertEquals(entry, ours(edit(Uri.parse("content://com.example.files/a.webm"), "video/webm")))
        listOf("audio/mpeg", "application/pdf", "text/plain", "application/octet-stream").forEach { type ->
            assertTrue(type, ours(edit(Uri.parse("content://com.example.files/a"), type)).isEmpty())
        }
        assertTrue(ours(edit(Uri.parse("file:///sdcard/Pictures/a.png"))).isEmpty())
        assertTrue(ours(edit(Uri.parse("file:///sdcard/Movies/a.mp4"), "video/mp4")).isEmpty())
        assertTrue(ours(Intent(Intent.ACTION_EDIT).setData(Uri.parse("content://com.example.files/a"))).isEmpty())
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
            compose.waitUntil(5_000) { present("editor-save-copy") }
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

    @Test fun aMediaStoreVideoOpensTheVideoEditorAndLeavingWithoutSavingReturnsCanceled() {
        val source = seedVideo()
        launch(Uri.parse("content://media/external/video/media/${ContentUris.parseId(source)}"), "video/mp4").use { call ->
            awaitVideoEditor()
            UiDevice.getInstance(instrumentation).pressBack()
            assertEquals(Activity.RESULT_CANCELED, call.result.resultCode)
            assertEquals(null, call.result.data?.data)
        }
    }

    @Test fun aTrimmedVideoSavedAsCopyReturnsTheNewVideo() {
        val source = seedVideo()
        launch(source, "video/mp4").use { call ->
            awaitVideoEditor()
            compose.onNodeWithTag("editor-trim-end-slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(2_000f) }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("editor-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("editor-save").performClick()
            compose.waitUntil(5_000) { present("editor-save-copy") }
            compose.onNodeWithTag("editor-save-copy").performClick()
            val result = call.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            val output = requireNotNull(result.data?.data)
            created += output
            assertNotEquals(source, output)
            assertEquals("media", output.authority)
            assertEquals(listOf("video", "media"), output.pathSegments.drop(1).take(2))
            assertTrue(result.data!!.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
            assertEquals("video/mp4", resolver.getType(output))
            val duration = MediaMetadataRetriever().run {
                try { setDataSource(context, output); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() } finally { release() }
            }
            assertTrue("$duration", duration != null && duration in 1_500L..2_500L)
        }
    }

    @Test fun anAnimatedGifOpensTheTrimEditorAndATrimmedCopyIsAGifWithoutTheFirstFrame() {
        val source = seedGif(4)
        launch(source, "image/gif").use { call ->
            compose.waitUntil(20_000) { present("editor-animated-frame") }
            compose.waitUntil(5_000) { present("editor-trim-start-slider") }
            compose.onNodeWithTag("editor-trim-start-slider").performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(500f) }
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("editor-save") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("editor-save").performClick()
            compose.waitUntil(10_000) { present("editor-save-copy") }
            compose.onNodeWithTag("editor-save-copy").performClick()
            val result = call.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            val output = requireNotNull(result.data?.data)
            created += output
            assertNotEquals(source, output)
            assertEquals(listOf("images", "media"), output.pathSegments.drop(1).take(2))
            assertEquals("image/gif", resolver.getType(output))
            val saved = resolver.openInputStream(output)!!.use { it.readBytes() }
            assertEquals(3, gifImages(saved))
            assertEquals(4, gifImages(resolver.openInputStream(source)!!.use { it.readBytes() }))
        }
    }

    @Test fun aGifWithOneFrameIsRefusedByFormat() {
        launch(seedGif(1), "image/gif").use { call ->
            compose.waitUntil(10_000) { present("edit-entry-message") }
            val shown = compose.onNodeWithTag("edit-entry-message", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString("")
            assertEquals(context.getString(R.string.mj_edit_entry_format), shown)
            compose.onNode(hasText("OK")).performClick()
            assertEquals(Activity.RESULT_CANCELED, call.result.resultCode)
        }
    }

    @Test fun theResultUriFollowsTheSavedKind() {
        val image = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 42).getOrNull())
        val video = requireNotNull(MediaKey.create("1234-abcd", MediaKind.VIDEO, 43).getOrNull())
        assertEquals(MediaStore.Images.Media.getContentUri("external_primary", 42), editResultUri(image))
        assertEquals(MediaStore.Video.Media.getContentUri("1234-abcd", 43), editResultUri(video))
    }

    @Test fun refusedRequestsShowAMessageAndFinish() {
        val cases = listOf(
            Uri.parse("file:///sdcard/Pictures/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://${context.packageName}.privateshare/share/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://${context.packageName}.diagnostics/exports/a.png") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://com.example.missing.provider/a.png") to R.string.mj_edit_entry_provider_failed,
            Uri.parse("content://com.example.missing.provider/a.mp4") to R.string.mj_edit_entry_provider_failed,
            Uri.parse("content://media/internal/video/media/1") to R.string.mj_edit_entry_unsupported,
            Uri.parse("content://media/external_primary/images/media/${Long.MAX_VALUE / 1000}") to R.string.mj_edit_entry_unreadable,
            Uri.parse("content://media/external_primary/video/media/${Long.MAX_VALUE / 1000}") to R.string.mj_edit_entry_unreadable,
            seedVideo("$token.avi", "video/x-msvideo") { it.write(ByteArray(64)) } to R.string.mj_edit_entry_format,
        )
        cases.forEach { (uri, message) ->
            launch(uri).use { call ->
                compose.waitUntil(10_000) { present("edit-entry-message") }
                val shown = compose.onNodeWithTag("edit-entry-message", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString("")
                assertEquals(uri.toString(), context.getString(message), shown)
                compose.onNode(hasText("OK")).performClick()
                assertEquals(uri.toString(), Activity.RESULT_CANCELED, call.result.resultCode)
            }
        }
    }
}
