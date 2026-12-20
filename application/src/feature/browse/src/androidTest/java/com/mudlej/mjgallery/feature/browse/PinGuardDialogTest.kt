package com.mudlej.mjgallery.feature.browse

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.Pins
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PinGuardDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val a = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
    private val album = AlbumId("external_primary", "Pictures/Trips/")

    @Test
    fun keepIsTheConfirmChoiceAndRunsTheActionWithThePinsInPlace() {
        val pins = RecordingPins(pinned = setOf(a))
        val model = guardOf(compose.activity, pins)
        show(compose.activity, model)
        val runs = mutableListOf<PinRemoval?>()
        compose.runOnUiThread { model.items(listOf(a)) { runs += it } }
        compose.onNodeWithText("Pinned item").assertIsDisplayed()
        compose.onNodeWithText("Remove pin").assertIsDisplayed()
        compose.onNodeWithTag("pin-guard-keep").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf<PinRemoval?>(null), runs)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun cancelRunsNothingAndKeepsThePins() {
        val pins = RecordingPins(pinned = setOf(a))
        val model = guardOf(compose.activity, pins)
        show(compose.activity, model)
        var ran = 0
        compose.runOnUiThread { model.items(listOf(a)) { ran++ } }
        compose.onNodeWithTag("pin-guard-cancel").performClick()
        compose.waitForIdle()
        assertEquals(0, ran)
        assertTrue(pins.writes.isEmpty())
        compose.onNodeWithTag("pin-guard-keep").assertDoesNotExist()
    }

    @Test
    fun rotationKeepsThePendingChoiceAndRemoveRunsItOnce() {
        val pins = RecordingPins(pinned = setOf(a))
        val first = guardOf(compose.activity, pins)
        show(compose.activity, first)
        val runs = mutableListOf<PinRemoval?>()
        compose.runOnUiThread { first.items(listOf(a)) { runs += it } }
        compose.onNodeWithTag("pin-guard-remove").assertIsDisplayed()
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { activity ->
            assertSame(first, guardOf(activity, pins))
            show(activity, first)
        }
        compose.onNodeWithTag("pin-guard-remove").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Items(listOf(a))), runs)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun aShortcutOnlyAlbumSaysShortcut() {
        val pins = RecordingPins(directory = true, shortcut = true)
        val model = guardOf(compose.activity, pins)
        show(compose.activity, model)
        val runs = mutableListOf<PinRemoval?>()
        compose.runOnUiThread { model.album(album) { runs += it } }
        compose.onNodeWithText("Album with a shortcut").assertIsDisplayed()
        compose.onNodeWithText("Remove shortcut").performClick()
        compose.waitForIdle()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Shortcut(FolderId(album.volumeName, album.relativePath))), runs)
    }

    private fun show(activity: ComponentActivity, model: PinGuardViewModel) {
        compose.runOnUiThread {
            activity.setContent { MjGalleryTheme { PinGuardDialog(model, remember { SnackbarHostState() }) } }
        }
    }

    private fun guardOf(activity: ComponentActivity, pins: Pins): PinGuardViewModel =
        ViewModelProvider(activity, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = PinGuardViewModel(pins) as T
        })[PinGuardViewModel::class.java]

    private class RecordingPins(
        private val pinned: Set<MediaKey> = emptySet(),
        private val directory: Boolean = false,
        private val shortcut: Boolean = false,
    ) : Pins by unused() {
        val writes = mutableListOf<Any>()
        override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> = keys.filterTo(HashSet()) { it in pinned }
        override suspend fun directoryPinned(album: AlbumId) = directory
        override suspend fun hasShortcut(folder: FolderId) = shortcut
        override suspend fun folderPinned(folder: FolderId) = false
        override suspend fun albumPinned(album: AlbumId) = false
        override suspend fun manualAlbumPinned(album: AlbumId) = false
        override suspend fun removeAllPins(keys: Collection<MediaKey>): Int { writes.addAll(keys); return keys.size }
        override suspend fun removeDirectoryPins(album: AlbumId) { writes += album }
        override suspend fun removeShortcut(folder: FolderId) { writes += folder }
    }
}

private fun unused(): Pins = Proxy.newProxyInstance(Pins::class.java.classLoader, arrayOf(Pins::class.java)) { _, method, _ ->
    error("unexpected ${method.name}")
} as Pins
