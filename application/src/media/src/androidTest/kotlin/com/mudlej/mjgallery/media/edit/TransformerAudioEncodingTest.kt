package com.mudlej.mjgallery.media.edit

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class TransformerAudioEncodingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private enum class Pcm(val format: Int, val bits: Int) { INT16(1, 16), INT24(1, 24), FLOAT(3, 32) }

    private fun wav(name: String, pcm: Pcm, seconds: Double = 2.0): File {
        val rate = VideoFixtures.SAMPLE_RATE
        val channels = VideoFixtures.CHANNELS
        val frames = (rate * seconds).roundToInt()
        val bytes = pcm.bits / 8
        val data = ByteBuffer.allocate(frames * channels * bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            val value = VideoFixtures.TONE_AMPLITUDE * sin(2 * PI * VideoFixtures.TONE_HZ * frame / rate)
            repeat(channels) {
                when (pcm) {
                    Pcm.INT16 -> data.putShort((value * Short.MAX_VALUE).roundToInt().toShort())
                    Pcm.INT24 -> (value * 8_388_607).roundToInt().let { data.put(it.toByte()).put((it shr 8).toByte()).put((it shr 16).toByte()) }
                    Pcm.FLOAT -> data.putFloat(value.toFloat())
                }
            }
        }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVE".toByteArray())
            .put("fmt ".toByteArray()).putInt(16).putShort(pcm.format.toShort()).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * channels * bytes).putShort((channels * bytes).toShort()).putShort(pcm.bits.toShort())
            .put("data".toByteArray()).putInt(data.capacity())
        return fixtures.file(name).apply { writeBytes(header.array() + data.array()) }
    }

    private suspend fun export(source: File, processor: VolumeProcessor): File {
        val output = fixtures.file("${source.nameWithoutExtension}-out.mp4")
        val done = CompletableDeferred<ExportResult>()
        withContext(Dispatchers.Main) {
            Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    done.complete(exportResult)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(exportException)
                }
            }).build().start(EditedMediaItem.Builder(MediaItem.fromUri(fixtures.uri(source)))
                .setEffects(Effects(listOf(processor), emptyList())).build(), output.path)
        }
        withTimeout(60_000) { done.await() }
        return output
    }

    @Test fun everySourceReachesTheProcessorAsSixteenBitPcm() = runBlocking {
        val sources = Pcm.entries.associate { "wav ${it.name}" to wav("tone-${it.name}.wav", it) } + ("aac mp4" to fixtures.clip("tone.mp4"))
        for ((label, source) in sources) {
            val processor = VolumeProcessor(1.5f)
            val output = export(source, processor)
            Log.i(TAG, "$label -> encoding ${processor.encoding}, ${processor.frames} frames")
            assertEquals(label, C.ENCODING_PCM_16BIT, processor.encoding)
            assertTrue(label, processor.frames > VideoFixtures.SAMPLE_RATE)
            val after = VideoFixtures.rms(output, 300_000, 1_700_000)
            assertTrue("$label rms $after", VideoFixtures.near(1.5 * VideoFixtures.TONE_AMPLITUDE / sqrt(2.0), after, 0.02))
        }
    }

    private companion object {
        const val TAG = "AudioEncodingProof"
    }
}
