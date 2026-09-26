package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.left
import arrow.core.right
import coil3.asImage
import coil3.memory.MemoryCache
import com.mudlej.mjgallery.domain.media.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PreviewWarmReturnTest {
    @Test fun warmExactAndSmallerPixelsBypassSaturatedDecodeQueueAndRevocationStillRemovesThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val permit = MediaReadPermit("warm-volume", 1)
        val access = MutableStateFlow<MediaReadPermit?>(permit)
        val authority = object : MediaReadAuthority {
            override fun currentPermit(source: MediaReadIdentity) = access.value
            override fun volumeVersion(volumeName: String) = access.value?.volumeVersion
            override fun observe(source: MediaReadIdentity) = access
            override suspend fun authorize(source: MediaReadIdentity) = access.value?.right() ?: MediaReadFailure.UNAVAILABLE.left()
        }
        val loader = createPreviewImageLoader(context, false)
        val coil = CoilPreviewWorkEngine(context, loader, authority)
        val enqueued = AtomicInteger()
        val engine = object : PreviewWorkEngine {
            override fun enqueue(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle {
                enqueued.incrementAndGet()
                return PreviewWorkHandle {}
            }
            override fun cached(source: PreviewSource, permit: MediaReadPermit) = coil.cached(source, permit)
        }
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val work = PreviewWorkCoordinator(engine, counters)
        val source = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 900).getOrNull()!!, 1, 100, 64)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        loader.memoryCache!![MemoryCache.Key(source.identity.canonicalKey + previewVersionSuffix(permit.volumeVersion))] = MemoryCache.Value(bitmap.asImage())
        val handles = (1L..4L).map { work.acquireVisible(source.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, it).getOrNull()!!)) {} }
        val request = mutableStateOf(source)
        val mounted = mutableStateOf(true)
        val disposed = java.util.concurrent.atomic.AtomicBoolean()
        val renderer = CoilMediaPreview(work, authority)
        fun green(): Boolean {
            val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
            return try { val c = screenshot.getPixel(screenshot.width / 2, screenshot.height / 2)
                Color.green(c) > 200 && Color.red(c) < 30
            } finally { screenshot.recycle() }
        }
        try {
            assertNull(coil.cached(source.copy(generationModified = 2), permit))
            assertNull(coil.cached(source, permit.copy(volumeVersion = "other")))
            val smaller = source.copy(actualEdgePx = 32)
            assertEquals("A larger cached rendition satisfies a smaller request without refinement",
                smaller.identity, coil.cached(smaller, permit)?.identity)
            loader.memoryCache!!.clear()
            assertNull("Size metadata must never outlive Coil's evicted pixels", coil.cached(smaller, permit))
            loader.memoryCache!![MemoryCache.Key(source.identity.canonicalKey + previewVersionSuffix(permit.volumeVersion))] =
                MemoryCache.Value(bitmap.asImage())
            ActivityScenario.launch(PreviewPresentationActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply { setContent {
                    MaterialTheme { if (mounted.value) {
                        DisposableEffect(Unit) { onDispose { disposed.set(true) } }
                        renderer(PreviewRequest(request.value, "Photo", "Unavailable"), Modifier.fillMaxSize())
                    } }
                } }) }
                await("initial warm pixels ${counters.snapshot()}") { green() }
                assertEquals("Warm pixels must not enter a saturated source queue", 4, enqueued.get())
                scenario.onActivity { mounted.value = false }
                await("composition disposal") { disposed.get() }
                scenario.onActivity { request.value = source.copy(actualEdgePx = 256); mounted.value = true }
                await("fallback pixels") { counters.snapshot().cachedRenditionFallbacks > 0 && green() }
                assertEquals("Refinement is queued while cached pixels remain visible", 4, enqueued.get())
                scenario.onActivity { access.value = null }
                await("revoked pixels") { !green() }
            }
        } finally { handles.forEach { it.dispose() }; loader.shutdown(); loader.diskCache?.shutdown() }
    }

    @Test fun recordedPermitDrawsWarmPixelsBeforeAnyObservationAndItsLossPreventsThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val permit = MediaReadPermit("warm-volume", 1)
        var recorded: MediaReadPermit? = permit
        val authority = object : MediaReadAuthority {
            override fun currentPermit(source: MediaReadIdentity) = recorded
            override fun volumeVersion(volumeName: String) = permit.volumeVersion
            override fun observe(source: MediaReadIdentity) = kotlinx.coroutines.flow.flow<MediaReadPermit?> { kotlinx.coroutines.awaitCancellation() }
            override suspend fun authorize(source: MediaReadIdentity) = MediaReadFailure.UNAVAILABLE.left()
        }
        val loader = createPreviewImageLoader(context, false)
        val coil = CoilPreviewWorkEngine(context, loader, authority)
        val engine = object : PreviewWorkEngine {
            override fun enqueue(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit) = PreviewWorkHandle {}
            override fun cached(source: PreviewSource, permit: MediaReadPermit) = coil.cached(source, permit)
        }
        val renderer = CoilMediaPreview(PreviewWorkCoordinator(engine, PreviewPerformanceCounters()), authority)
        val source = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 901).getOrNull()!!, 1, 100, 64)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        loader.memoryCache!![MemoryCache.Key(source.identity.canonicalKey + previewVersionSuffix(permit.volumeVersion))] =
            MemoryCache.Value(bitmap.asImage())
        val mounted = mutableStateOf(true)
        try {
            ActivityScenario.launch(PreviewPresentationActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply { setContent {
                    MaterialTheme { if (mounted.value) renderer(PreviewRequest(source, "Photo", "Unavailable"), Modifier.fillMaxSize()) }
                } }) }
                await("recorded permit pixels without observation") { centerGreen() }
                scenario.onActivity { mounted.value = false }
                await("unmounted") { !centerGreen() }
                recorded = null
                scenario.onActivity { mounted.value = true }
                runBlocking { delay(750) }
                assertFalse("Without a recorded or observed permit nothing is drawn", centerGreen())
            }
        } finally { loader.shutdown(); loader.diskCache?.shutdown() }
    }

    private fun centerGreen(): Boolean {
        val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
        return try { val c = screenshot.getPixel(screenshot.width / 2, screenshot.height / 2)
            Color.green(c) > 200 && Color.red(c) < 30
        } finally { screenshot.recycle() }
    }

    private fun await(label: String, condition: () -> Boolean) = runBlocking {
        try { withTimeout(5_000) { while (!condition()) delay(10) } }
        catch (failure: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError(label, failure) }
    }
}
