package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HeifWriterMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun log(line: String) = Log.i("S3B", line)

    private fun mb(bytes: Long) = bytes / (1 shl 20)

    private fun available(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return info.availMem - info.threshold
    }

    private fun maxTexture(): Int {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE,
            EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0)
        val egl = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
            EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, surface, surface, egl)
        val value = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, egl)
        return value
    }

    private class Peak(val millis: Long, val heap: Long, val rss: Long, val availableDrop: Long)

    private fun <T> measured(block: () -> T): Pair<Result<T>, Peak> {
        System.gc()
        val runtime = Runtime.getRuntime()
        val baseHeap = Debug.getNativeHeapAllocatedSize() + runtime.totalMemory() - runtime.freeMemory()
        val baseRss = File("/proc/self/statm").readText().split(' ')[1].toLong() * 4096
        val baseAvailable = available()
        val running = AtomicBoolean(true)
        var heap = 0L
        var rss = 0L
        var drop = 0L
        val sampler = Thread {
            while (running.get()) {
                heap = maxOf(heap, Debug.getNativeHeapAllocatedSize() + runtime.totalMemory() - runtime.freeMemory() - baseHeap)
                rss = maxOf(rss, File("/proc/self/statm").readText().split(' ')[1].toLong() * 4096 - baseRss)
                drop = maxOf(drop, baseAvailable - available())
                SystemClock.sleep(5)
            }
        }.apply { start() }
        val start = SystemClock.elapsedRealtime()
        val result = runCatching(block)
        val millis = SystemClock.elapsedRealtime() - start
        running.set(false)
        sampler.join()
        return result to Peak(millis, heap, rss, drop)
    }

    @Test fun p4LargePictures() {
        log("P4 api=${android.os.Build.VERSION.SDK_INT} maxTexture=${maxTexture()} available=${mb(available())}MB")
        val scratch = fixtures.file("scratch").apply { mkdirs() }
        for ((label, size) in listOf("12MP" to (4000 to 3000), "48MP" to (8000 to 6000), "108MP" to (12000 to 9000),
            "200MP" to (16320 to 12240))) {
            val (width, height) = size
            val bitmap = try {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, fixtures.srgb)
            } catch (_: OutOfMemoryError) {
                log("P4 $label no memory for the picture"); continue
            }
            val random = Random(7)
            val row = IntArray(width)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val r = (x * 255 / width + random.nextInt(-6, 7)).coerceIn(0, 255)
                    val g = (y * 255 / height + random.nextInt(-6, 7)).coerceIn(0, 255)
                    row[x] = -0x1000000 or (r shl 16) or (g shl 8) or ((x xor y) and 0x7f)
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            for (output in listOf(StillOutput.HEIC, StillOutput.AVIF)) {
                if (StillWriters.support(output, scratch) == null) continue
                val file = fixtures.file("p4-$label.${output.extension}")
                val (written, peak) = measured { StillWriters.of(output).write(bitmap, fixtures.srgb, file, null) }
                log("P4 $output $label write ${written.exceptionOrNull()?.let { "FAILED ${it.cause ?: it}" } ?: "ok"} ${peak.millis}ms " +
                    "bytes=${mb(file.length())}MB heap+${mb(peak.heap)}MB rss+${mb(peak.rss)}MB availableDrop=${mb(peak.availableDrop)}MB " +
                    "charged=${mb(stillEncoderMemory(output, width.toLong() * height))}MB")
                if (written.isSuccess) {
                    val readable = runCatching { StillHeaders.read(ImageDecoder.createSource(file)) }
                    val (checked, check) = measured { StillLossyCheck.verify(context.contentResolver, file, bitmap, fixtures.srgb) }
                    log("P4 $output $label header=${readable.getOrNull()?.let { "${it.width}x${it.height}" } ?: readable.exceptionOrNull()} " +
                        "check=${checked.getOrNull() ?: checked.exceptionOrNull()} ${check.millis}ms heap+${mb(check.heap)}MB rss+${mb(check.rss)}MB")
                }
                file.delete()
            }
            bitmap.recycle()
        }
    }
}
