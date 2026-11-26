package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EditorSessionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.noBackupFilesDir, "edit-session-proof").apply { deleteRecursively() }

    @After fun clean() {
        root.deleteRecursively()
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun until(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < end) { "timed out" }
            SystemClock.sleep(5)
        }
    }

    private fun opened(saved: SavedStateHandle, store: EditSessionStore): EditorViewModel {
        lateinit var model: EditorViewModel
        main {
            model = EditorViewModel(saved, DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations, store)
            model.open(deviceTile())
            model.setViewport(1080, 1080)
        }
        until { model.state.value.load == EditorLoad.Ready }
        return model
    }

    private fun EditorViewModel.keep(bytes: ByteArray): ContentHash {
        val done = CountDownLatch(1)
        var kept: ContentHash? = null
        main { keepContent(bytes) { kept = it; done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return checkNotNull(kept)
    }

    private fun stroke(index: Int): ByteArray = ByteBuffer.allocate(4 + 2 * 4 * POINTS).apply {
        putInt(POINTS)
        repeat(POINTS) { putFloat(index + it * 0.5f); putFloat(it * 0.75f) }
    }.array()

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private val EditorViewModel.recipe: EditRecipe get() = checkNotNull(state.value.recipe)

    @Test fun aHistoryStepFor500StrokesCostsTheUiThreadOnlyAnEnqueue() {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val model = opened(saved, store)
        val steps = LongArray(STROKES)
        val commits = LongArray(STROKES)
        val wholeHistory = mutableListOf<Long>()
        repeat(STROKES) { index ->
            val mark = StrokeMark(index + 1L, index % 3 == 0, model.keep(stroke(index)), ImageRect(index.toFloat(), 0f, index + 50f, 75f),
                0.01f, -0x10000 + index)
            main {
                val start = System.nanoTime()
                model.change { it.copy(marks = it.marks + mark) }
                val changed = System.nanoTime()
                model.finishChange()
                val end = System.nanoTime()
                steps[index] = end - start
                commits[index] = end - changed
            }
            if ((index + 1) % 100 == 0) main {
                val recipe = model.recipe
                val start = System.nanoTime()
                repeat(SAVED_RECIPES) { EditStateFormat.encode(recipe) }
                wholeHistory += System.nanoTime() - start
            }
        }
        val written = SystemClock.uptimeMillis()
        runBlocking { store.idle() }
        val drained = SystemClock.uptimeMillis() - written
        val log = File(root, "${saved.get<String>("editor.session")}/history.log").length()
        val report = "steps ${summary(steps)}; history write alone ${summary(commits)}; " +
            "re-encoding $SAVED_RECIPES whole recipes at 100..500 strokes: ${wholeHistory.joinToString { "%.2f ms".format(it / 1e6) }}; " +
            "writer drained ${drained} ms after the last step; log $log bytes"
        Log.i(TAG, report)
        val restored = opened(saved.copied(), FileEditSessionStore(root))
        assertEquals(STROKES, restored.recipe.marks.size)
        assertEquals(model.recipe, restored.recipe)
        assertTrue(report, steps.sorted()[STROKES / 2] < 2_000_000)
        assertTrue(report, commits.sorted()[STROKES * 95 / 100] < 4_000_000)
    }

    @Test fun aNewProcessReadsBackTheSameRecipeAndHistoryPosition() {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val first = opened(saved, store)
        main {
            first.setTone(ToneField.CONTRAST, 35); first.commitTone()
            first.cropEdge(CropEdge.TOP, 40); first.commitCrop()
            first.rotateRight()
        }
        val hash = first.keep(stroke(1))
        main {
            first.change { it.copy(marks = it.marks + StrokeMark(1, false, hash, ImageRect(1f, 1f, 9f, 9f), 0.02f, -1)) }
            first.finishChange()
            first.setTone(ToneField.WARMTH, -20); first.commitTone()
            first.undo()
        }
        runBlocking { store.idle() }
        val second = opened(saved.copied(), FileEditSessionStore(root))
        assertEquals(first.recipe, second.recipe)
        assertEquals(first.state.value.canUndo, second.state.value.canUndo)
        assertEquals(first.state.value.canRedo, second.state.value.canRedo)
        main { first.redo(); second.redo() }
        assertEquals(first.recipe, second.recipe)
        assertEquals(-20, second.recipe.tone.warmth)
        main { repeat(4) { second.undo() } }
        assertEquals(EditCrop(0, 0, 400, 300), second.recipe.crop)
        assertEquals(35, second.recipe.tone.contrast)
        assertFalse(second.state.value.message != null)
    }

    @Test fun aDamagedLogSaysTheEditsCouldNotBeRestored() = damagedLogShows("Your edits could not be restored.", arabic = false)

    @Test fun aDamagedLogSaysSoInArabic() = damagedLogShows("تعذّرت استعادة تعديلاتك.", arabic = true)

    private fun damagedLogShows(message: String, arabic: Boolean) {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val first = opened(saved, store)
        main {
            first.setTone(ToneField.CONTRAST, 35); first.commitTone()
            first.setTone(ToneField.CONTRAST, 45); first.commitTone()
        }
        runBlocking { store.idle() }
        val log = File(root, "${saved.get<String>("editor.session")}/history.log")
        val bytes = log.readBytes()
        log.writeBytes(bytes.copyOf().also { it[20] = (it[20] + 1).toByte() })
        val model = EditorViewModel(saved.copied(), DeviceEngine(deviceSource()), DeviceCoordinator(), DeviceMutations, FileEditSessionStore(root))
        compose.runOnIdle { model.open(deviceTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) ArabicContent(compose.activity) { EditorRoute(model) {} } else EditorRoute(model) {}
            }
        }
        compose.waitUntil(10_000) { model.state.value.load == EditorLoad.Ready }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(message).assertExists() }.isSuccess }
        compose.runOnIdle {
            assertEquals(EditRecipe(EditCrop(0, 0, 400, 300)), model.state.value.recipe)
            assertFalse(model.state.value.canUndo)
        }
        assertNotNull(compose.onNodeWithText(message).fetchSemanticsNode())
    }

    private fun summary(values: LongArray): String {
        val sorted = values.sorted()
        fun ms(at: Int) = "%.3f".format(sorted[at.coerceAtMost(sorted.size - 1)] / 1e6)
        return "median ${ms(sorted.size / 2)} ms, p95 ${ms(sorted.size * 95 / 100)} ms, max ${ms(sorted.size - 1)} ms"
    }

    private companion object {
        const val TAG = "EditorSessionProof"
        const val STROKES = 500
        const val POINTS = 200
        const val SAVED_RECIPES = 61
    }
}

@Composable
internal fun ArabicContent(activity: ComponentActivity, content: @Composable () -> Unit) {
    val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("ar")) }
    val context = LocalContext.current.createConfigurationContext(configuration)
    CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration,
        LocalResources provides context.resources, LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalActivityResultRegistryOwner provides activity, LocalOnBackPressedDispatcherOwner provides activity, content = content)
}
