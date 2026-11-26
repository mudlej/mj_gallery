package com.mudlej.mjgallery.media.edit

import android.os.SystemClock
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.Constraints
import androidx.test.core.app.ActivityScenario
import com.mudlej.mjgallery.media.PreviewPresentationActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class ScreenFrames(session: VideoEditSession, private val width: Int, private val height: Int) : AutoCloseable {
    private val scenario = ActivityScenario.launch(PreviewPresentationActivity::class.java).apply {
        onActivity { activity ->
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    session.Frame(Modifier.layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(this@ScreenFrames.width, this@ScreenFrames.height))
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    })
                }
            })
        }
    }

    private fun texture(root: View): TextureView? = when (root) {
        is TextureView -> root
        is ViewGroup -> (0 until root.childCount).firstNotNullOfOrNull { texture(root.getChildAt(it)) }
        else -> null
    }

    @Volatile var state = "none"
        private set

    fun picture(): IntArray? {
        var pixels: IntArray? = null
        val done = CountDownLatch(1)
        scenario.onActivity { activity ->
            val view = texture(activity.window.decorView)
            state = "view ${view != null} available ${view?.isAvailable} size ${view?.width}x${view?.height}"
            val bitmap = view?.takeIf { it.isAvailable }?.getBitmap(width, height)
            pixels = bitmap?.let { IntArray(width * height).also { out -> it.getPixels(out, 0, width, 0, 0, width, height) } }
            done.countDown()
        }
        done.await(5, TimeUnit.SECONDS)
        return pixels?.takeIf { it.any { p -> p and 0xffffff != 0 } }
    }

    suspend fun settled(before: IntArray?, since: Long = SystemClock.elapsedRealtime()): Pair<IntArray, Long> = try {
        settling(before, since)
    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("no new picture: $state", timeout)
    }

    private suspend fun settling(before: IntArray?, since: Long): Pair<IntArray, Long> = withTimeout(10_000) {
        var changedAt = 0L
        var last: IntArray? = null
        var stable = 0
        var result: IntArray? = null
        while (result == null) {
            val now = withContext(Dispatchers.IO) { picture() }
            if (now == null) state += " black" else if (before != null && now.contentEquals(before)) state += " unchanged"
            if (now != null && (before == null || !now.contentEquals(before))) {
                if (changedAt == 0L) changedAt = SystemClock.elapsedRealtime() - since
                if (last != null && now.contentEquals(last)) stable++ else stable = 0
                if (stable >= STABLE_POLLS) result = now
            }
            last = now
            if (result == null) delay(POLL_MS)
        }
        checkNotNull(result) to changedAt
    }

    override fun close() = scenario.close()

    private companion object {
        const val POLL_MS = 60L
        const val STABLE_POLLS = 4
    }
}

internal class ColourDifference(a: IntArray, b: IntArray) {
    val max: Int
    val mean: Double
    val p999: Int

    init {
        require(a.size == b.size)
        val histogram = LongArray(256)
        var sum = 0L
        for (i in a.indices) for (shift in intArrayOf(16, 8, 0)) {
            val d = kotlin.math.abs((a[i] shr shift and 0xff) - (b[i] shr shift and 0xff))
            histogram[d]++
            sum += d
        }
        val total = a.size * 3L
        mean = sum.toDouble() / total
        max = histogram.indexOfLast { it > 0 }
        var seen = 0L
        var level = 0
        while (seen + histogram[level] < total * 0.999) seen += histogram[level++]
        p999 = level
    }

    override fun toString() = "max %d, mean %.3f, 99.9%% within %d".format(max, mean, p999)
}
