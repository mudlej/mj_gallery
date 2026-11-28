package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.media.PreviewSource
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThumbnailPersistenceInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun realImagesAndVideoPostersSurviveMemoryLossAndProcessRestart() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val manifest = File(context.filesDir, "thumbnail-persistence-test.txt")
        val phase = InstrumentationRegistry.getArguments().getString("cachePhase") ?: "roundTrip"
        val uris = mutableListOf<Uri>()
        fun clean() {
            uris.forEach { resolver.delete(it, null, null) }
            manifest.delete()
        }
        if (phase == "cleanup") {
            if (manifest.exists()) uris += manifest.readLines().drop(1).map(Uri::parse)
            clean()
            return@runBlocking
        }
        check(phase == "verify" || !manifest.exists()) { "Clean the prior host-controlled fixture first" }
        for (permission in if (android.os.Build.VERSION.SDK_INT >= 33) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else listOf(Manifest.permission.READ_EXTERNAL_STORAGE)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        var keep = false
        try {
            if (phase == "verify") {
                val lines = manifest.readLines()
                assertNotEquals("Verification must run in a fresh process", Process.myPid().toString(), lines.first())
                uris += lines.drop(1).map(Uri::parse)
            } else {
                for (video in listOf(false, true)) {
                    val file = File(context.cacheDir, "mj-thumbnail-${System.nanoTime()}.${if (video) "mp4" else "png"}")
                    try {
                        if (video) createViewerTestVideo(file) else {
                            val bitmap = Bitmap.createBitmap(384, 192, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(android.graphics.Color.GREEN)
                            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            bitmap.recycle()
                        }
                        val uri = checkNotNull(resolver.insert(if (video) MediaStore.Video.Media.getContentUri("external_primary")
                            else MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                            put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/png")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/MJThumbnailPersistence/" else "Pictures/MJThumbnailPersistence/")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }))
                        uris += uri
                        checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
                        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    } finally { file.delete() }
                }
                manifest.writeText((listOf(Process.myPid().toString()) + uris.map(Uri::toString)).joinToString("\n"))
            }
            val sources = uris.mapIndexed { index, uri ->
                checkNotNull(resolver.query(uri, arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED,
                    MediaStore.MediaColumns.SIZE), null, null, null)).use {
                    check(it.moveToFirst())
                    PreviewSource(MediaKey.create("external_primary", if (index == 0) MediaKind.IMAGE else MediaKind.VIDEO,
                        ContentUris.parseId(uri)).getOrNull()!!, it.getLong(0), it.getLong(1), 128)
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                lateinit var counters: PreviewPerformanceCounters
                scenario.onActivity { activity = it; counters = it.previewPerformanceCounters }
                withTimeout(10_000) { activity.libraryCoordinator.state.first { it is LibraryState.Ready && !it.refreshing } }
                val device = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
                assertTrue(device.wait(androidx.test.uiautomator.Until.hasObject(androidx.test.uiautomator.By.text("Timeline")), 10_000))
                suspend fun disposeTiles() {
                    val disposed = kotlinx.coroutines.CompletableDeferred<Unit>()
                    scenario.onActivity { it.setContent { androidx.compose.runtime.SideEffect { disposed.complete(Unit) } } }
                    withTimeout(10_000) { disposed.await() }
                }
                disposeTiles()
                scenario.onActivity { (it.application as MjGalleryApplication)
                    .onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) }
                val pass = mutableIntStateOf(0)
                counters.setEnabled(true)
                counters.reset()
                suspend fun awaitCompletions(count: Long) {
                    try { withTimeout(10_000) { while (counters.snapshot().successfulCurrentIdentity < count) delay(10) } }
                    catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
                        throw AssertionError("Expected $count completions: ${counters.snapshot()}; library=${activity.libraryCoordinator.state.value}", failure)
                    }
                }
                val started = android.os.SystemClock.elapsedRealtimeNanos()
                fun bind() {
                    scenario.onActivity { owner ->
                        owner.setContent {
                            key(pass.intValue) {
                                Column {
                                    sources.forEach { source ->
                                        owner.previewRenderer(PreviewRequest(source, "thumbnail-${source.key.kind}", "Unavailable"), Modifier.size(128.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                bind()
                awaitCompletions(2)
                val firstMs = (android.os.SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                assertEquals(0L, counters.snapshot().failedCurrentIdentity)
                if (phase == "verify") {
                    assertEquals(0L, counters.snapshot().originalSourceDecodes)
                    assertEquals(2L, counters.snapshot().thumbnailDiskHits)
                } else {
                    withTimeout(10_000) { while (counters.snapshot().thumbnailDiskWrites < 2L) delay(10) }
                    assertEquals(counters.snapshot().toString(), 2L, counters.snapshot().originalSourceDecodes)
                }
                disposeTiles()
                val hiddenStarted = android.os.SystemClock.elapsedRealtimeNanos()
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                instrumentation.runOnMainSync {
                    (context.applicationContext as MjGalleryApplication)
                        .onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                bind()
                awaitCompletions(4)
                val hiddenMs = (android.os.SystemClock.elapsedRealtimeNanos() - hiddenStarted) / 1_000_000.0
                val memory = android.os.Debug.MemoryInfo().also(android.os.Debug::getMemoryInfo)
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("thumbnail_background", "returnMs=$hiddenMs sampledPssKb=${memory.totalPss} counters=${counters.snapshot()}")
                })
                assertEquals("Backgrounding must preserve this small working set", 2L, counters.snapshot().memoryHits)
                assertEquals(4L, counters.snapshot().successfulCurrentIdentity)
                assertEquals(if (phase == "verify") 2L else 0L, counters.snapshot().thumbnailDiskHits)
                assertEquals(if (phase == "verify") 0L else 2L, counters.snapshot().originalSourceDecodes)
                scenario.onActivity {
                    (it.application as MjGalleryApplication).onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    pass.intValue++
                }
                val warmStarted = android.os.SystemClock.elapsedRealtimeNanos()
                awaitCompletions(6)
                val warmMs = (android.os.SystemClock.elapsedRealtimeNanos() - warmStarted) / 1_000_000.0
                assertEquals(if (phase == "verify") 0L else 2L, counters.snapshot().originalSourceDecodes)
                assertEquals(if (phase == "verify") 4L else 2L, counters.snapshot().thumbnailDiskHits)
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("thumbnail_cache", "phase=$phase firstMs=$firstMs warmMs=$warmMs counters=${counters.snapshot()}")
                })
                counters.setEnabled(false)
            }
            keep = phase == "seed"
        } finally {
            if (!keep) clean()
        }
    }
}
