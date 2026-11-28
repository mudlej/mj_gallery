package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.io.FileInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
internal annotation class TimelineGridInstalledControl

@TimelineGridInstalledControl
@RunWith(AndroidJUnit4::class)
class InstalledTimelineGridControlTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val collection = MediaStore.Images.Media.getContentUri(
        MediaStore.VOLUME_EXTERNAL_PRIMARY,
    )

    @Test
    fun seedPinchAndAdaptiveGridPreferences() {
        assertImagePermissionGranted()
        shell("wm density 160")
        shell("wm size 500x900")
        deleteProofRows()
        publishProofRows()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val store = preferenceStore(scenario)
            runBlocking {
                assertTrue(
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.COMPACT,
                        TimelineGridColumnChoice.THREE,
                    ) is Either.Right,
                )
                assertTrue(
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.EXPANDED,
                        TimelineGridColumnChoice.EIGHT,
                    ) is Either.Right,
                )
                awaitPreferences(store, TimelineGridColumnChoice.THREE, TimelineGridColumnChoice.EIGHT)
            }
            assertGridColumns(expected = 3)

            val persistedChoice =
                TimelineGridColumnChoice.TWO to TimelineGridColumnChoice.EIGHT
            val transitions =
                CopyOnWriteArrayList<
                    Pair<TimelineGridColumnChoice, TimelineGridColumnChoice>,
                >()
            val observationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val observing = CompletableDeferred<Unit>()
            val observation = observationScope.async {
                store.state
                    .filterIsInstance<PreferenceLoadState.Ready>()
                    .map { state ->
                        state.preferences.compactTimelineGridColumns to
                            state.preferences.expandedTimelineGridColumns
                    }
                    .distinctUntilChanged()
                    .onEach { pair ->
                        transitions += pair
                        observing.complete(Unit)
                    }
                    .first { pair -> pair == persistedChoice }
            }
            runBlocking { withTimeout(TIMEOUT_MILLIS) { observing.await() } }
            compose.onNodeWithTag("timeline-grid").performTouchInput {
                val focal = center
                down(0, focal + androidx.compose.ui.geometry.Offset(-40f, 0f))
                down(1, focal + androidx.compose.ui.geometry.Offset(40f, 0f))
                moveTo(0, focal + androidx.compose.ui.geometry.Offset(-47f, 0f))
                moveTo(1, focal + androidx.compose.ui.geometry.Offset(47f, 0f))
                up(0)
                up(1)
            }
            val observed = runBlocking {
                withTimeout(TIMEOUT_MILLIS) { observation.await() }
            }
            observationScope.cancel()
            assertEquals(persistedChoice, observed)
            assertEquals(1, transitions.count { it == persistedChoice })
            assertGridColumns(expected = 2)

            shell("wm size 700x900")
            assertGridColumns(expected = 8)
            shell("wm size 500x900")
            assertGridColumns(expected = 2)
            shell("wm size 700x900")
            assertGridColumns(expected = 8)
        }
    }

    @Test
    fun verifyFreshProcessDecodesAdaptiveGridPreferences() {
        assertImagePermissionGranted()
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            scenario = ActivityScenario.launch(MainActivity::class.java)
            val store = preferenceStore(scenario)
            runBlocking {
                awaitPreferences(store, TimelineGridColumnChoice.TWO, TimelineGridColumnChoice.EIGHT)
            }
            assertGridColumns(expected = 8)
            shell("wm size 500x900")
            assertGridColumns(expected = 2)
        } finally {
            scenario?.close()
            deleteProofRows()
        }
    }

    private fun assertImagePermissionGranted() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        assertEquals(
            "Host did not grant image access before the Timeline grid control",
            PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(permission),
        )
    }

    private fun preferenceStore(scenario: ActivityScenario<MainActivity>): PreferenceStore {
        val store = AtomicReference<PreferenceStore>()
        scenario.onActivity { activity -> store.set(activity.preferenceStore) }
        return requireNotNull(store.get())
    }

    private suspend fun awaitPreferences(
        store: PreferenceStore,
        compact: TimelineGridColumnChoice,
        expanded: TimelineGridColumnChoice,
    ): AppPreferences = withTimeout(TIMEOUT_MILLIS) {
        val loaded = store.state.first { state ->
            when (state) {
                PreferenceLoadState.Loading -> false
                is PreferenceLoadState.Ready ->
                    state.preferences.compactTimelineGridColumns == compact &&
                        state.preferences.expandedTimelineGridColumns == expanded
                is PreferenceLoadState.Failed -> throw AssertionError(
                    "Preference authority failed during Timeline grid control: ${state.failure}",
                )
            }
        }
        (loaded as PreferenceLoadState.Ready).preferences
    }

    private fun assertGridColumns(expected: Int) {
        compose.waitUntil(timeoutMillis = TIMEOUT_MILLIS) {
            visibleProofBounds().let { bounds ->
                bounds.isNotEmpty() && completeRowWidth(bounds) == expected
            }
        }
        val bounds = visibleProofBounds()
        val completeTiles = bounds.filter { tile -> abs(tile.width - tile.height) <= 1f }
        assertEquals(expected, completeRowWidth(bounds))
        assertTrue(
            "Timeline did not expose one complete $expected-column proof row: $bounds",
            completeTiles.size >= expected,
        )
        completeTiles.take(expected).forEach { tile ->
            assertTrue("Timeline proof tile edge was below 48 dp: $tile", tile.width >= 48f)
        }
    }

    private fun visibleProofBounds(): List<Rect> = PROOF_NAMES.mapNotNull { displayName ->
        compose.onAllNodes(hasContentDescription(displayName))
            .fetchSemanticsNodes()
            .map { node -> node.boundsInRoot }
            .distinct()
            .firstOrNull()
    }

    private fun completeRowWidth(bounds: List<Rect>): Int = bounds
        .filter { tile -> abs(tile.width - tile.height) <= 1f }
        .groupingBy { it.top.roundToInt() }
        .eachCount()
        .values
        .maxOrNull()
        ?: 0

    private fun publishProofRows() {
        val resolver = context.contentResolver
        val captureTime = System.currentTimeMillis()
        PROOF_NAMES.forEachIndexed { index, displayName ->
            val uri = requireNotNull(
                resolver.insert(
                    collection,
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGalleryTests")
                        put(MediaStore.Images.Media.DATE_TAKEN, captureTime)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    },
                ),
            )
            writeProofPng(uri, index)
            assertEquals(
                1,
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null,
                ),
            )
        }
    }

    private fun writeProofPng(uri: Uri, index: Int) {
        context.contentResolver.openOutputStream(uri, "w").use { stream ->
            requireNotNull(stream)
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff000000.toInt() or (index * 0x00050505))
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun deleteProofRows() {
        context.contentResolver.delete(
            collection,
            "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
            arrayOf("$PROOF_PREFIX%"),
        )
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command)
            .use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { stream -> stream.readBytes() }
            }
            .toString(Charsets.UTF_8)
            .trim()

    private companion object {
        const val TIMEOUT_MILLIS = 20_000L
        const val PROOF_PREFIX = "mj-grid-proof-"
        val PROOF_NAMES = List(32) { index -> "$PROOF_PREFIX${index.toString().padStart(2, '0')}.png" }
    }
}
