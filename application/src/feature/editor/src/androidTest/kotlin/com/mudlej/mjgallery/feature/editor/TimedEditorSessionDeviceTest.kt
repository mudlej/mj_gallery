package com.mudlej.mjgallery.feature.editor

import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditStateFormat
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_PARTS
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TimedEditorSessionDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val root = File(instrumentation.targetContext.noBackupFilesDir, "timed-session-proof").apply { deleteRecursively() }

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

    private fun SavedStateHandle.copied() = SavedStateHandle(keys().associateWith { get<Any>(it) })

    private fun video(saved: SavedStateHandle, store: EditSessionStore): VideoEditorViewModel {
        lateinit var model: VideoEditorViewModel
        main {
            model = VideoEditorViewModel(saved, DeviceVideoEngine(deviceVideoSource()), DeviceCoordinator(), DeviceMutations, store)
            model.open(deviceVideoTile())
        }
        until { model.state.value.load == EditorLoad.Ready }
        return model
    }

    private fun animated(saved: SavedStateHandle, store: EditSessionStore): AnimatedEditorViewModel {
        lateinit var model: AnimatedEditorViewModel
        main {
            model = AnimatedEditorViewModel(saved, DeviceAnimatedEngine(), DeviceCoordinator(), DeviceMutations, store)
            model.open(deviceGifTile())
        }
        until { model.state.value.load == AnimatedLoad.Ready }
        return model
    }

    private fun VideoEditorViewModel.splitAt(ms: Long) = main {
        scrub(ms)
        split()
    }

    private val VideoEditorViewModel.recipe: EditRecipe get() = checkNotNull(state.value.recipe)

    @Test fun threeVideoPartsComeBackInANewProcessWithTheChosenPartAndHistoryPosition() {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val first = video(saved, store)
        first.splitAt(2_000)
        first.splitAt(5_000)
        main {
            first.setVolume(150); first.commitVolume()
            first.rotateRight()
            first.undo()
            first.nextPart()
        }
        runBlocking { store.idle() }
        assertEquals(3, checkNotNull(first.recipe.video).parts.size)
        val second = video(saved.copied(), FileEditSessionStore(root))
        assertNull(second.state.value.message)
        assertEquals(first.recipe, second.recipe)
        assertEquals(2, second.state.value.part)
        assertTrue(second.state.value.parted)
        assertEquals(first.state.value.canUndo, second.state.value.canUndo)
        assertTrue(second.state.value.canRedo)
        main { first.redo(); second.redo() }
        assertEquals(first.recipe, second.recipe)
        main { repeat(4) { second.undo() } }
        assertEquals(listOf(VideoRange(0, 10_000)), checkNotNull(second.recipe.video).parts)
        assertFalse(second.state.value.canUndo)
    }

    @Test fun anAnimatedTrimComesBackInANewProcess() {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val first = animated(saved, store)
        main {
            first.setStart(150); first.commitTrim()
            first.stepEnd(-1); first.commitTrim()
            first.setStart(100); first.commitTrim()
            first.undo()
        }
        runBlocking { store.idle() }
        val second = animated(saved.copied(), FileEditSessionStore(root))
        assertNull(second.state.value.message)
        assertEquals(first.state.value.trim, second.state.value.trim)
        assertEquals(first.state.value.canUndo, second.state.value.canUndo)
        assertTrue(second.state.value.canRedo)
        main { first.redo(); second.redo() }
        assertEquals(first.state.value.trim, second.state.value.trim)
    }

    @Test fun aDamagedVideoLogSaysTheEditsCouldNotBeRestored() = damagedVideoLog("Your edits could not be restored.", arabic = false)

    @Test fun aDamagedVideoLogSaysSoInArabic() = damagedVideoLog("تعذّرت استعادة تعديلاتك.", arabic = true)

    private fun damagedVideoLog(message: String, arabic: Boolean) {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val first = video(saved, store)
        first.splitAt(2_000)
        first.splitAt(5_000)
        runBlocking { store.idle() }
        val log = File(root, "${saved.get<String>("editor.session")}/history.log")
        val bytes = log.readBytes()
        log.writeBytes(bytes.copyOf().also { it[20] = (it[20] + 1).toByte() })
        val model = VideoEditorViewModel(saved.copied(), DeviceVideoEngine(deviceVideoSource()), DeviceCoordinator(), DeviceMutations,
            FileEditSessionStore(root))
        compose.runOnIdle { model.open(deviceVideoTile()) }
        compose.setContent {
            MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
                if (arabic) ArabicContent(compose.activity) { VideoEditorRoute(model) {} } else VideoEditorRoute(model) {}
            }
        }
        compose.waitUntil(10_000) { model.state.value.load == EditorLoad.Ready }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(message).assertExists() }.isSuccess }
        compose.runOnIdle {
            assertEquals(deviceVideoSource().fullRecipe(), model.state.value.recipe)
            assertFalse(model.state.value.canUndo)
            assertEquals(0, model.state.value.part)
        }
    }

    @Test fun aHistoryStepWithTwentyPartsCostsTheUiThreadOnlyAnEnqueue() {
        val store = FileEditSessionStore(root)
        val saved = SavedStateHandle()
        val model = video(saved, store)
        (1 until VIDEO_MAX_PARTS).forEach { model.splitAt(it * 500L) }
        assertEquals(VIDEO_MAX_PARTS, checkNotNull(model.recipe.video).parts.size)
        val steps = LongArray(STEPS)
        repeat(STEPS) { index ->
            main {
                val start = System.nanoTime()
                model.setMuted(index % 2 == 0)
                steps[index] = System.nanoTime() - start
            }
        }
        val old = LongArray(OLD_SAMPLES)
        main {
            val recipe = model.recipe
            repeat(OLD_SAMPLES) { index ->
                val start = System.nanoTime()
                repeat(SAVED_RECIPES) { EditStateFormat.encode(recipe) }
                old[index] = System.nanoTime() - start
            }
        }
        val written = SystemClock.uptimeMillis()
        runBlocking { store.idle() }
        val drained = SystemClock.uptimeMillis() - written
        val report = "20-part step ${summary(steps)}; encoding $SAVED_RECIPES whole 20-part recipes (what the old saved state wrote per " +
            "step) ${summary(old)}; writer drained $drained ms after the last step"
        Log.i(TAG, report)
        val restored = video(saved.copied(), FileEditSessionStore(root))
        assertEquals(model.recipe, restored.recipe)
        assertTrue(report, steps.sorted()[STEPS / 2] < 2_000_000)
        assertTrue(report, steps.sorted()[STEPS * 95 / 100] < 4_000_000)
    }

    private fun summary(values: LongArray): String {
        val sorted = values.sorted()
        fun ms(at: Int) = "%.3f".format(sorted[at.coerceAtMost(sorted.size - 1)] / 1e6)
        return "median ${ms(sorted.size / 2)} ms, p95 ${ms(sorted.size * 95 / 100)} ms, max ${ms(sorted.size - 1)} ms"
    }

    private companion object {
        const val TAG = "TimedSessionProof"
        const val STEPS = 300
        const val OLD_SAMPLES = 30
        const val SAVED_RECIPES = 61
    }
}
