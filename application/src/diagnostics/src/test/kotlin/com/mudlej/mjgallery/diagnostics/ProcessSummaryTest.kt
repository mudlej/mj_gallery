package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ProcessSummaryTest {
    private val encoder = ProcessSummaryEncoder()

    @Test
    fun `maximum state encodes deterministically below 128 byte platform limit`() {
        val state = ProcessSummaryState(
            route = ProcessRouteCategory.DIAGNOSTICS,
            activeAcceptedOperationCount = 99,
            representedOperations = (ProcessSummaryEncoder.MAX_REPRESENTED_OPERATIONS - 1 downTo 0).map {
                ProcessOperationSummary(ProcessOperationHash(it.toLong()), DiagnosticOperationPhase.VERIFYING)
            },
        )

        val first = encoder.encode(state)
        val second = encoder.encode(state.copy(representedOperations = state.representedOperations.reversed()))
        val bytes = first.copyBytes()

        assertEquals(13, ProcessSummaryEncoder.MAX_REPRESENTED_OPERATIONS)
        assertEquals(124, first.size)
        assertArrayEquals(bytes, second.copyBytes())
        assertEquals(1, bytes[0].toInt())
        assertEquals(ProcessRouteCategory.DIAGNOSTICS.wireCode, bytes[1])
        assertEquals(99, ByteBuffer.wrap(bytes, 2, 4).order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(13, bytes[6].toInt())
        assertEquals(12L, ByteBuffer.wrap(bytes, 115, 8).order(ByteOrder.BIG_ENDIAN).long)
        assertEquals(6, bytes[123].toInt())
    }

    @Test
    fun `encoder rejects duplicate or over-bound represented operation state`() {
        assertThrows(IllegalArgumentException::class.java) {
            state(
                ProcessOperationSummary(ProcessOperationHash(1), DiagnosticOperationPhase.ACCEPTED),
                ProcessOperationSummary(ProcessOperationHash(1), DiagnosticOperationPhase.APPLYING),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProcessSummaryState(
                ProcessRouteCategory.TIMELINE,
                14,
                List(14) { ProcessOperationSummary(ProcessOperationHash(it.toLong()), DiagnosticOperationPhase.ACCEPTED) },
            )
        }
    }

    @Test
    fun `state machine coalesces success and publishes only latest throttled state`() {
        val platform = RecordingPlatform()
        val machine = ProcessSummaryStateMachine(encoder, platform)

        assertInstanceOf(ProcessSummaryUpdate.Published::class.java, right(machine.update(state(1), 0)))
        assertEquals(ProcessSummaryUpdate.Duplicate, right(machine.update(state(1), 500)))
        assertEquals(ProcessSummaryUpdate.Throttled(9_000), right(machine.update(state(2), 1_000)))
        assertEquals(ProcessSummaryUpdate.Throttled(8_000), right(machine.update(state(3), 2_000)))
        assertInstanceOf(ProcessSummaryUpdate.Published::class.java, right(machine.flush(10_000)))

        assertEquals(2, platform.payloads.size)
        assertArrayEquals(encoder.encode(state(3)).copyBytes(), platform.payloads.last())
        assertEquals(ProcessSummaryUpdate.Duplicate, right(machine.update(state(3), 25_000)))
    }

    @Test
    fun `return to last successful state discards a throttled pending state`() {
        val platform = RecordingPlatform()
        val machine = ProcessSummaryStateMachine(encoder, platform)

        assertInstanceOf(ProcessSummaryUpdate.Published::class.java, right(machine.update(state(1), 0)))
        assertEquals(ProcessSummaryUpdate.Throttled(9_000), right(machine.update(state(2), 1_000)))
        assertEquals(ProcessSummaryUpdate.Duplicate, right(machine.update(state(1), 2_000)))
        assertEquals(ProcessSummaryUpdate.NoPending, right(machine.flush(10_000)))

        assertEquals(1, platform.payloads.size)
        assertArrayEquals(encoder.encode(state(1)).copyBytes(), platform.payloads.single())
    }

    @Test
    fun `return to last successful state discards a failed pending state`() {
        val failure = ProcessSummaryFailure(
            ProcessSummaryFailureCode.PLATFORM_UNAVAILABLE,
            (DiagnosticId.create("diagnostic_1") as Either.Right).value,
        )
        val platform = RecordingPlatform(ArrayDeque(listOf(Unit.right(), failure.left())))
        val machine = ProcessSummaryStateMachine(encoder, platform)

        assertInstanceOf(ProcessSummaryUpdate.Published::class.java, right(machine.update(state(1), 0)))
        assertEquals(failure, (machine.update(state(2), 10_000) as Either.Left).value)
        assertEquals(ProcessSummaryUpdate.Duplicate, right(machine.update(state(1), 11_000)))
        assertEquals(ProcessSummaryUpdate.NoPending, right(machine.flush(20_000)))

        assertEquals(2, platform.payloads.size)
        assertArrayEquals(encoder.encode(state(1)).copyBytes(), platform.payloads.first())
        assertArrayEquals(encoder.encode(state(2)).copyBytes(), platform.payloads.last())
    }

    @Test
    fun `typed platform failure remains pending and retries no sooner than ten seconds`() {
        val failure = ProcessSummaryFailure(
            ProcessSummaryFailureCode.PLATFORM_UNAVAILABLE,
            (DiagnosticId.create("diagnostic_1") as Either.Right).value,
        )
        val platform = RecordingPlatform(ArrayDeque(listOf(failure.left(), Unit.right())))
        val machine = ProcessSummaryStateMachine(encoder, platform)

        assertEquals(failure, (machine.update(state(8), 0) as Either.Left).value)
        assertEquals(ProcessSummaryUpdate.Throttled(1), right(machine.flush(9_999)))
        assertInstanceOf(ProcessSummaryUpdate.Published::class.java, right(machine.flush(10_000)))
        assertEquals(2, platform.payloads.size)
    }

    @Test
    fun `cancellation and programmer defects from platform propagate unchanged`() {
        val cancellation = CancellationException("cancel")
        val cancelling = ProcessSummaryStateMachine(encoder, ProcessSummaryPlatform { throw cancellation })
        assertEquals(cancellation, assertThrows(CancellationException::class.java) {
            cancelling.update(state(1), 0)
        })

        val defect = AssertionError("defect")
        val defective = ProcessSummaryStateMachine(encoder, ProcessSummaryPlatform { throw defect })
        assertEquals(defect, assertThrows(AssertionError::class.java) {
            defective.update(state(1), 0)
        })
    }

    @Test
    fun `encoder output validates for every route and phase`() {
        ProcessRouteCategory.entries.forEach { route ->
            DiagnosticOperationPhase.entries.forEach { phase ->
                val state = ProcessSummaryState(
                    route = route,
                    activeAcceptedOperationCount = 3,
                    representedOperations = listOf(
                        ProcessOperationSummary(ProcessOperationHash(9), phase),
                    ),
                )
                val payload = encoder.encode(state)

                assertEquals(payload, validatedProcessSummary(payload.copyBytes()))
            }
        }
    }

    @Test
    fun `validator rejects out of range route and phase`() {
        val encoded = encoder.encode(
            ProcessSummaryState(
                route = ProcessRouteCategory.TIMELINE,
                activeAcceptedOperationCount = 1,
                representedOperations = listOf(
                    ProcessOperationSummary(ProcessOperationHash(9), DiagnosticOperationPhase.ACCEPTED),
                ),
            ),
        ).copyBytes()
        val maxRoute = ProcessRouteCategory.entries.maxOf { it.wireCode.toInt() }
        listOf(0, maxRoute + 1).forEach { invalidRoute ->
            val bytes = encoded.copyOf().also { it[1] = invalidRoute.toByte() }
            assertNull(validatedProcessSummary(bytes))
        }
        val maxPhase = DiagnosticOperationPhase.entries.size
        val phaseIndex = encoded.lastIndex
        listOf(0, maxPhase + 1).forEach { invalidPhase ->
            val bytes = encoded.copyOf().also { it[phaseIndex] = invalidPhase.toByte() }
            assertNull(validatedProcessSummary(bytes))
        }
    }

    private fun state(hash: Long): ProcessSummaryState = state(
        ProcessOperationSummary(ProcessOperationHash(hash), DiagnosticOperationPhase.ACCEPTED),
    )

    private fun state(vararg operations: ProcessOperationSummary) = ProcessSummaryState(
        route = ProcessRouteCategory.TIMELINE,
        activeAcceptedOperationCount = operations.size,
        representedOperations = operations.toList(),
    )

    private fun right(result: Either<ProcessSummaryFailure, ProcessSummaryUpdate>): ProcessSummaryUpdate =
        (result as Either.Right).value

    private class RecordingPlatform(
        private val responses: ArrayDeque<Either<ProcessSummaryFailure, Unit>> = ArrayDeque(),
    ) : ProcessSummaryPlatform {
        val payloads = mutableListOf<ByteArray>()

        override fun setSummary(payload: ByteArray): Either<ProcessSummaryFailure, Unit> {
            payloads += payload.copyOf()
            return if (responses.isEmpty()) Unit.right() else responses.removeFirst()
        }
    }
}
