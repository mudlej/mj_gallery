package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.edit.session.FileEditSessionStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkLiftMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val root = File(context.cacheDir, "mark-lift-sessions")

    @After fun cleanUp() {
        fixtures.cleanUp()
        root.deleteRecursively()
    }

    private fun log(text: String) = Log.i("MARKLIFT", "API${Build.VERSION.SDK_INT} $text")

    @Test fun liftToPictureAt2048() = runBlocking {
        val store = FileEditSessionStore({ root })
        val session = store.start()
        val file = fixtures.write("lift.png", 2048, 1536, fixtures.photo(2048, 1536, 5), Bitmap.CompressFormat.PNG)
        val items = HashMap<ContentHash, ByteArray>()
        core.open(fixtures.uri(file), null, 2048, 2048).value().use { preview ->
            preview.useContents { items[it] ?: store.content(session, it) }
            var recipe = EditRecipe(EditCrop(0, 0, 2048, 1536), tone = ToneColor(exposure = 10, contrast = 20),
                finish = EditFinish(vignette = 30))
            preview.render(recipe)
            for ((label, before) in listOf("first stroke" to 0, "after 50 strokes" to 50)) {
                repeat(before) { recipe = recipe.copy(marks = recipe.marks + stroke(recipe.marks.size + 1L, items, null, store, session)) }
                if (before > 0) preview.render(recipe)
                val writes = ArrayList<Double>()
                val renders = ArrayList<Double>()
                repeat(RUNS) {
                    val mark = stroke(recipe.marks.size + 1L, items, writes, store, session)
                    val next = recipe.copy(marks = recipe.marks + mark)
                    val written = SystemClock.elapsedRealtimeNanos()
                    preview.render(next)
                    renders += (SystemClock.elapsedRealtimeNanos() - written) / 1e6
                }
                val total = writes.zip(renders) { a, b -> a + b }
                log("$label: write median ${median(writes)} ms, render median ${median(renders)} p95 ${p95(renders)} max ${renders.max()} ms, " +
                    "lift to picture median ${median(total)} p95 ${p95(total)} ms")
                assertTrue(median(total) < LIMIT_MS)
            }
        }
        store.end(session, discard = true)
    }

    private suspend fun stroke(id: Long, items: HashMap<ContentHash, ByteArray>, writes: MutableList<Double>?, store: FileEditSessionStore,
        session: String): StrokeMark {
        val points = (0..120).map { ImagePoint(200f + it * 12f + id % 7, 300f + 400f * kotlin.math.sin((it + id) / 9f)) }
        val bytes = StrokePoints.encode(points)
        val started = SystemClock.elapsedRealtimeNanos()
        val hash = checkNotNull(store.put(session, bytes))
        writes?.add((SystemClock.elapsedRealtimeNanos() - started) / 1e6)
        items[hash] = bytes
        return StrokeMark(id, id % 3 == 0L, hash, StrokePoints.bounds(points), 0.006f, -0x1ac6cb)
    }

    private fun median(values: List<Double>) = "%.1f".format(values.sorted()[values.size / 2]).toDouble()
    private fun p95(values: List<Double>) = "%.1f".format(values.sorted()[(values.size * 95 / 100).coerceAtMost(values.size - 1)]).toDouble()

    private companion object {
        const val RUNS = 30
        const val LIMIT_MS = 400.0
    }
}
