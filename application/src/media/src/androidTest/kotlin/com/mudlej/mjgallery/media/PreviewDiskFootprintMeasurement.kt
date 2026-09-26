package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewDiskFootprintMeasurement {
    private var lastEncodeMs = 0.0

    @Test fun measureCorpus() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val names = shell("ls $CORPUS").decodeToString().lines().filter { it.endsWith(".jpg") }
        assumeTrue("No corpus at $CORPUS", names.isNotEmpty())
        val context = instrumentation.targetContext
        val loader = ImageLoader.Builder(context).memoryCache(null).diskCache(null).build()
        val rows = mutableListOf("file\tedge\tconfig\tgainmap\tcolorSpace\traw\tpixels\tpixelsWriteMs\tpixelsReadMs\twebp85\twebp85DecodeMs\tjpeg90\tjpeg90DecodeMs\twebpLossless\twebpLosslessDecodeMs\twebpKeepsColorSpace\twebp85EncodeMs")
        for (name in names) {
            val source = shell("cat $CORPUS/$name")
            for ((label, edge) in EDGES) {
                val bucket = previewDecodeSizeBucket(edge)
                val result = loader.execute(ImageRequest.Builder(context).data(source).size(bucket, bucket)
                    .scale(Scale.FILL).precision(Precision.EXACT).allowHardware(false).build())
                val bitmap = (result as? SuccessResult)?.image?.toBitmap() ?: continue
                val pixels = ByteArrayOutputStream()
                val written = timed { PreviewPixels.write(bitmap, pixels) }
                val read = timed { PreviewPixels.read(ByteArrayInputStream(pixels.toByteArray())).recycle() }
                val webp = encode(bitmap, Bitmap.CompressFormat.WEBP_LOSSY, 85)
                val webpEncode = lastEncodeMs
                val jpeg = encode(bitmap, Bitmap.CompressFormat.JPEG, 90)
                val lossless = if (label == "timeline-3") encode(bitmap, Bitmap.CompressFormat.WEBP_LOSSLESS, 100) else null
                val webpSpace = BitmapFactory.decodeByteArray(webp.first, 0, webp.first.size).let {
                    (it.colorSpace == bitmap.colorSpace).also { _ -> it.recycle() }
                }
                rows += listOf(name, "$label:$bucket", bitmap.config, bitmap.hasGainmap(), bitmap.colorSpace?.name,
                    bitmap.allocationByteCount, pixels.size(), written, read, webp.first.size, webp.second,
                    jpeg.first.size, jpeg.second, lossless?.first?.size ?: "", lossless?.second ?: "", webpSpace, webpEncode)
                    .joinToString("\t")
            }
        }
        val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?: context.getExternalFilesDir(null)!!.path
        File(output, "preview-disk-footprint.tsv").writeText(rows.joinToString("\n"))
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): Pair<ByteArray, Double> {
        val output = ByteArrayOutputStream()
        lastEncodeMs = timed { check(bitmap.compress(format, quality, output)) }
        val bytes = output.toByteArray()
        val decode = timed { BitmapFactory.decodeByteArray(bytes, 0, bytes.size).recycle() }
        return bytes to decode
    }

    private inline fun timed(block: () -> Unit): Double {
        val started = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
    }

    private fun shell(command: String): ByteArray =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(command)).use { it.readBytes() }

    private companion object {
        const val CORPUS = "/data/local/tmp/mj-preview-corpus"
        val EDGES = listOf("timeline-3" to 347, "timeline-4" to 258, "timeline-5" to 204, "albums-2" to 514, "cover-64dp" to 168)
    }
}
