package com.mudlej.mjgallery.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.left
import arrow.core.right
import coil3.Canvas
import coil3.Image
import com.mudlej.mjgallery.domain.media.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class PreviewPresentationActivity : ComponentActivity()

class PreviewPresentationInstalledTest {
    private var receipt: () -> String = { "" }
    @Test fun positiveAuthorizationDoesNotRestartAnAlreadyAuthorizedRecoveryRequest() {
        val permit = MediaReadPermit("v1", 1)
        val access = MutableStateFlow<MediaReadPermit?>(null)
        val authority = object : MediaReadAuthority {
            override fun volumeVersion(volumeName: String) = "v1"
            override suspend fun authorize(source: MediaReadIdentity) = permit.right()
            override fun observe(source: MediaReadIdentity) = access
        }
        val calls = CopyOnWriteArrayList<(PreviewLoadOutcome) -> Unit>()
        val finished = java.util.concurrent.atomic.AtomicReference<PreviewEvent?>()
        val renderer = CoilMediaPreview(PreviewWorkCoordinator(PreviewWorkEngine { _, completed -> calls += completed; PreviewWorkHandle {} },
            PreviewPerformanceCounters()), authority)
        val source = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 50).getOrNull()!!, 1, 100, 112)
        val image = object : Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: Canvas) = Unit
        }
        ActivityScenario.launch(PreviewPresentationActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme { renderer(PreviewRequest(source, "Photo", "Unavailable", onEvent = finished::set), Modifier.fillMaxSize()) }
            } }) }
            await("recovery request") { calls.size == 1 }
            scenario.onActivity { access.value = permit }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { calls.first()(PreviewLoadOutcome.Success(image, permit)) }
            await("authorized completion") { finished.get()?.status == PreviewStatus.SUCCESS }
            assertEquals(1, calls.size)
        }
    }

    @Test fun temporaryFailureRecoversInPlaceWithOneSharedDelayedRetry() {
        val permit = MediaReadPermit("v1", 1)
        val authority = PreviewTestAuthority().also { it.permit = permit }
        val calls = AtomicInteger()
        val finished = java.util.concurrent.atomic.AtomicReference<PreviewEvent?>()
        val image = object : Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: Canvas) { canvas.drawColor(android.graphics.Color.GREEN) }
        }
        val renderer = CoilMediaPreview(PreviewWorkCoordinator(PreviewWorkEngine { _, completed ->
            completed(if (calls.incrementAndGet() == 1) PreviewLoadOutcome.Transient else PreviewLoadOutcome.Success(image, permit))
            PreviewWorkHandle {}
        }, PreviewPerformanceCounters()), authority)
        val source = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 99).getOrNull()!!, 1, 100, 112)
        ActivityScenario.launch(PreviewPresentationActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply { setContent {
                    MaterialTheme { renderer(PreviewRequest(source, "Photo", "Unavailable", onEvent = finished::set), Modifier.fillMaxSize()) }
                } })
            }
            await("automatic recovery") { finished.get()?.status == PreviewStatus.SUCCESS }
            assertEquals(2, calls.get())
            assertEquals(1, finished.get()!!.retriesUsed)
        }
    }

    @Test fun slowSizeReplacementCancellationAndLateResultsNeverBlankValidPixels() {
        val permit = MediaReadPermit("v1", 1)
        val access = MutableStateFlow<MediaReadPermit?>(permit)
        val authority = object : MediaReadAuthority {
            override fun volumeVersion(volumeName: String) = access.value?.volumeVersion
            override suspend fun authorize(source: MediaReadIdentity) = access.value?.right() ?: MediaReadFailure.UNAVAILABLE.left()
            override fun observe(source: MediaReadIdentity) = access
        }
        val completions = CopyOnWriteArrayList<(PreviewLoadOutcome) -> Unit>()
        val renderer = CoilMediaPreview(PreviewWorkCoordinator(PreviewWorkEngine { _, complete ->
            completions += complete
            PreviewWorkHandle {}
        }, PreviewPerformanceCounters()), authority)
        val source = mutableStateOf(PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!, 1, 100, 112))
        val draws = AtomicInteger()
        val renderedSize = AtomicInteger()
        receipt = { "requests=${completions.size} draws=${draws.get()} renderedSize=${renderedSize.get()}" }
        fun pixelsVisible(): Boolean {
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
            return try {
                val color = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                android.graphics.Color.red(color) > 200 && android.graphics.Color.green(color) < 30
            } finally { bitmap.recycle() }
        }
        val image = object : Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: Canvas) { draws.incrementAndGet(); canvas.drawColor(android.graphics.Color.RED) }
        }
        ActivityScenario.launch(PreviewPresentationActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContentView(ComposeView(activity).apply { setContent {
                    MaterialTheme {
                        renderer(PreviewRequest(source.value, "Photo", "Unavailable"), Modifier.fillMaxSize())
                        SideEffect { renderedSize.set(source.value.actualEdgePx) }
                    }
                } })
            }
            await("initial request") { completions.size == 1 }
            scenario.onActivity { completions[0](PreviewLoadOutcome.Success(image, permit)) }
            await("initial pixels") { pixelsVisible() }
            scenario.onActivity { source.value = source.value.copy(actualEdgePx = 224) }
            await("size replacement request") { completions.size == 2 }
            repeat(3) { assertTrue("A blocked replacement must keep the old pixels", pixelsVisible()) }
            scenario.onActivity { completions[1](PreviewLoadOutcome.Error) }
            scenario.onActivity { source.value = source.value.copy(actualEdgePx = 336) }
            await("third size request") { completions.size == 3 }
            scenario.onActivity { source.value = source.value.copy(actualEdgePx = 112) }
            await("original rendition committed") { renderedSize.get() == 112 }
            scenario.onActivity { completions[2](PreviewLoadOutcome.AuthorityLost) }
            assertTrue("A superseded callback must not erase a valid image", pixelsVisible())
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            await("resume pixels") { pixelsVisible() }
            assertEquals("An authorized retained rendition does not need another decode", 3, completions.size)
            scenario.onActivity { access.value = null }
            await("revoked pixels removed") { !pixelsVisible() }
            scenario.onActivity { access.value = permit.copy(volumeVersion = "v2") }
            await("new volume request") { completions.size == 4 }
            assertFalse("A new database incarnation cannot display old pixels", pixelsVisible())
            scenario.onActivity { completions[3](PreviewLoadOutcome.Success(image, permit.copy(volumeVersion = "v2"))) }
            await("new volume pixels") { pixelsVisible() }
            scenario.onActivity { source.value = source.value.copy(generationModified = 2) }
            await("source replacement") { completions.size == 5 && !pixelsVisible() }
        }
    }

    private fun await(description: String, condition: () -> Boolean) = runBlocking {
        try { withTimeout(5000) { while (!condition()) delay(10) } }
        catch (failure: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("$description: ${receipt()}", failure) }
    }
}
