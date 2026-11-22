package com.mudlej.mjgallery.media.edit.gif

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.io.IOException
import java.io.OutputStream

object GifTrim {
    fun read(source: GifBytes, limits: GifLimits = GifLimits()): Either<GifError, GifFacts> = guarded { GifReader(source, limits).read() }

    fun plan(source: GifBytes, facts: GifFacts, kept: IntRange): Either<GifError, GifTrimPlan> =
        guarded { GifTrimPlanner(source, facts).plan(kept) }

    fun write(source: GifBytes, facts: GifFacts, plan: GifTrimPlan, output: OutputStream): Either<GifError, Long> {
        val sink = CountingSink(output)
        return try {
            guarded {
                sink.write(plan.version.toByteArray(Charsets.US_ASCII))
                copy(source, 6, facts.headerEnd, sink)
                if (facts.loopStart >= 0) copy(source, facts.loopStart, facts.loopEnd, sink)
                for (step in plan.steps) when (step) {
                    is GifFrameStep.Copied -> {
                        val frame = facts.frames[step.source]
                        if (frame.hasControl) copy(source, frame.controlStart, frame.controlEnd, sink)
                        copy(source, frame.imageStart, frame.imageEnd, sink)
                    }
                    is GifFrameStep.Rebuilt -> sink.write(step.encoded)
                }
                sink.write(byteArrayOf(0x3b))
                if (sink.count != plan.outputBytes) fault(GifProblem.MISMATCH, "Wrote ${sink.count} of ${plan.outputBytes} bytes")
                sink.count
            }
        } catch (failure: SinkFailure) {
            GifError(GifProblem.UNWRITABLE, failure.cause?.message ?: "Write failed").left()
        }
    }

    fun verify(source: GifBytes, facts: GifFacts, output: GifBytes, plan: GifTrimPlan,
        limits: GifLimits = GifLimits()): Either<GifError, Unit> = guarded {
        val trimmed = GifReader(output, limits).read()
        mismatch(output.size == plan.outputBytes, "Output has ${output.size} bytes, the plan ${plan.outputBytes}")
        mismatch(trimmed.width == facts.width && trimmed.height == facts.height, "Canvas size differs")
        mismatch(trimmed.loopRepeats == facts.loopRepeats, "Loop count differs")
        mismatch(trimmed.frames.size == plan.kept.count(), "Output has ${trimmed.frames.size} frames, not ${plan.kept.count()}")
        mismatch(trimmed.frames.indices.all { trimmed.frames[it].delayCs == facts.frames[plan.kept.first + it].delayCs }, "Delays differ")
        val tolerance = GifTolerance(plan.palettes)
        val expected = GifCanvas(source, facts)
        val actual = GifCanvas(output, trimmed)
        expected.advanceTo(plan.kept.first)
        for (index in trimmed.frames.indices) {
            expected.paint()
            actual.paint()
            mismatch(tolerance.same(actual.pixels, expected.pixels), "Frame ${plan.kept.first + index} differs")
            expected.dispose()
            actual.dispose()
        }
    }.fold({ error -> (if (error.problem == GifProblem.MISMATCH) error else GifError(GifProblem.MISMATCH, error.detail)).left() },
        { Unit.right() })

    private fun mismatch(condition: Boolean, detail: String) {
        if (!condition) fault(GifProblem.MISMATCH, detail)
    }

    private fun copy(source: GifBytes, start: Long, end: Long, sink: CountingSink) {
        val buffer = ByteArray(minOf(COPY_BUFFER.toLong(), end - start).toInt().coerceAtLeast(1))
        var at = start
        while (at < end) {
            val length = minOf(buffer.size.toLong(), end - at).toInt()
            source.read(at, buffer, 0, length)
            sink.write(buffer, length)
            at += length
        }
    }

    private class SinkFailure(cause: IOException) : RuntimeException(cause)

    private class CountingSink(private val output: OutputStream) {
        var count = 0L
            private set

        fun write(bytes: ByteArray, length: Int = bytes.size) {
            try {
                output.write(bytes, 0, length)
            } catch (failure: IOException) {
                throw SinkFailure(failure)
            }
            count += length
        }
    }

    private const val COPY_BUFFER = 64 * 1024
}
