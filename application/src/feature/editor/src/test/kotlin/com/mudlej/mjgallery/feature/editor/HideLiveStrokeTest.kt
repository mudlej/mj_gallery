package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HideLiveStrokeTest {
    private val source = PixelSize(400, 300)

    private fun key(preview: String = "preview-1", style: HideStyle = HideStyle.BLUR, strength: Int = 20,
        areas: List<HideArea> = emptyList()) = HideLayerKey(preview, source, style, strength, areas)

    private fun area(id: Long = 1) = HideArea(id, EditShape.RECTANGLE, ImageRect(0f, 0f, 10f, 10f), HideStyle.BLUR, 20)

    private class CountingBuilder {
        val keys = mutableListOf<HideLayerKey>()
        val disposed = mutableListOf<String>()
        var shown: String? = null
        var onBuild: suspend (HideLayerKey, Int) -> String? = { _, index -> "layer-$index" }

        fun loader(scope: CoroutineScope) = LiveLayerLoader<HideLayerKey, String>(
            scope = scope,
            keyOf = { it },
            build = { key ->
                keys += key
                onBuild(key, keys.size)
            },
            dispose = { disposed += it },
            publish = { shown = it },
        )
    }

    @Test fun `unchanged inputs do not rebuild the live layer`() = runTest {
        val fake = CountingBuilder()
        val loader = fake.loader(this)
        val inputs = key()
        loader.request(inputs, active = true)
        runCurrent()
        assertEquals(1, fake.keys.size)
        assertEquals("layer-1", fake.shown)
        loader.request(inputs, active = true)
        loader.request(inputs.copy(), active = true)
        runCurrent()
        loader.request(inputs, active = false)
        runCurrent()
        loader.request(inputs, active = true)
        runCurrent()
        assertEquals(listOf(inputs), fake.keys)
        assertEquals("layer-1", fake.shown)
        assertTrue(fake.disposed.isEmpty())
    }

    @Test fun `a change to any input rebuilds once and releases the replaced layer`() = runTest {
        val fake = CountingBuilder()
        val loader = fake.loader(this)
        val base = key()
        val changes = listOf(
            base.copy(preview = "preview-2"),
            base.copy(style = HideStyle.PIXELATE),
            base.copy(strength = 35),
            base.copy(areas = listOf(area())),
        )
        loader.request(base, active = true)
        runCurrent()
        changes.forEach { change ->
            loader.request(change, active = true)
            runCurrent()
        }
        assertEquals(listOf(base) + changes, fake.keys)
        assertEquals("layer-5", fake.shown)
        assertEquals(listOf("layer-1", "layer-2", "layer-3", "layer-4"), fake.disposed)
    }

    @Test fun `no live stroke skips building and drops a stale layer when inputs change`() = runTest {
        val fake = CountingBuilder()
        val loader = fake.loader(this)
        val base = key()
        loader.request(base, active = true)
        runCurrent()
        val changed = base.copy(strength = 50)
        loader.request(changed, active = false)
        runCurrent()
        assertEquals(listOf(base), fake.keys)
        assertEquals(null, fake.shown)
        assertEquals(listOf("layer-1"), fake.disposed)
        loader.request(changed, active = true)
        runCurrent()
        assertEquals(listOf(base, changed), fake.keys)
        assertEquals("layer-2", fake.shown)
    }

    @Test fun `a newer request cancels stale work and publishes only the latest layer`() = runTest {
        val fake = CountingBuilder()
        val gates = mutableMapOf<HideLayerKey, CompletableDeferred<Unit>>()
        val cancelled = mutableListOf<HideLayerKey>()
        fake.onBuild = { key, index ->
            try {
                gates.getOrPut(key) { CompletableDeferred() }.await()
            } catch (error: CancellationException) {
                cancelled += key
                throw error
            }
            "layer-$index"
        }
        val loader = fake.loader(this)
        val first = key(strength = 10)
        val second = key(strength = 20)
        loader.request(first, active = true)
        runCurrent()
        loader.request(second, active = true)
        runCurrent()
        assertEquals(listOf(first, second), fake.keys)
        assertEquals(listOf(first), cancelled)
        assertEquals(null, fake.shown)
        gates.getValue(second).complete(Unit)
        runCurrent()
        assertEquals("layer-2", fake.shown)
        assertTrue(fake.disposed.isEmpty())
    }

    @Test fun `a stale result that ignores cancellation is disposed instead of published`() = runTest {
        val fake = CountingBuilder()
        val gates = mutableMapOf<HideLayerKey, CompletableDeferred<Unit>>()
        fake.onBuild = { key, index ->
            try {
                gates.getOrPut(key) { CompletableDeferred() }.await()
            } catch (_: CancellationException) {
            }
            "layer-$index"
        }
        val loader = fake.loader(this)
        val first = key(strength = 10)
        val second = key(strength = 20)
        loader.request(first, active = true)
        runCurrent()
        loader.request(second, active = true)
        runCurrent()
        assertEquals(listOf("layer-1"), fake.disposed)
        assertEquals(null, fake.shown)
        gates.getValue(second).complete(Unit)
        runCurrent()
        assertEquals("layer-2", fake.shown)
        assertEquals(listOf("layer-1"), fake.disposed)
    }

    @Test fun `closing releases the published layer`() = runTest {
        val fake = CountingBuilder()
        val loader = fake.loader(this)
        val base = key()
        loader.request(base, active = true)
        runCurrent()
        loader.close()
        runCurrent()
        assertEquals(null, fake.shown)
        assertEquals(listOf("layer-1"), fake.disposed)
    }
}
