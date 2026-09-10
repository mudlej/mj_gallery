package com.mudlej.mjgallery.diagnostics

internal class BoundedDiagnosticBuffer<T>(
    val capacity: Int = DEFAULT_CAPACITY,
    private val severityOf: (T) -> DiagnosticSeverity,
) {
    private val entries = ArrayDeque<T>(capacity)
    private var droppedInfo = 0L
    private var droppedWarning = 0L
    private var droppedError = 0L

    init {
        require(capacity > 0) { "Diagnostic buffer capacity must be positive" }
    }

    val size: Int get() = entries.size

    val isEmpty: Boolean get() = entries.isEmpty()

    fun offer(item: T): DiagnosticBufferOffer {
        if (entries.size < capacity) {
            entries.addLast(item)
            return DiagnosticBufferOffer.AcceptedWithoutDrop
        }

        val incomingSeverity = severityOf(item)
        var lowestQueuedSeverity = DiagnosticSeverity.ERROR
        for (entry in entries) {
            val severity = severityOf(entry)
            if (severity.priority < lowestQueuedSeverity.priority) lowestQueuedSeverity = severity
        }

        if (incomingSeverity.priority < lowestQueuedSeverity.priority) {
            incrementDropped(incomingSeverity)
            return DiagnosticBufferOffer.Rejected(incomingSeverity)
        }

        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            if (severityOf(iterator.next()) == lowestQueuedSeverity) {
                iterator.remove()
                break
            }
        }
        incrementDropped(lowestQueuedSeverity)
        entries.addLast(item)
        return DiagnosticBufferOffer.AcceptedAfterDropping(lowestQueuedSeverity)
    }

    fun drain(maximumCount: Int = size): List<T> {
        require(maximumCount >= 0) { "Maximum drain count cannot be negative" }
        if (maximumCount == 0 || entries.isEmpty()) return emptyList()
        val count = minOf(maximumCount, entries.size)
        return List(count) { entries.removeFirst() }
    }

    fun clear(): DiagnosticSeverityCounts {
        while (entries.isNotEmpty()) incrementDropped(severityOf(entries.removeFirst()))
        return droppedCounts()
    }

    fun droppedCounts(): DiagnosticSeverityCounts = DiagnosticSeverityCounts(
        info = droppedInfo,
        warning = droppedWarning,
        error = droppedError,
    )

    fun snapshot(): List<T> = entries.toList()

    private fun incrementDropped(severity: DiagnosticSeverity) {
        when (severity) {
            DiagnosticSeverity.INFO -> droppedInfo++
            DiagnosticSeverity.WARNING -> droppedWarning++
            DiagnosticSeverity.ERROR -> droppedError++
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 256
    }
}

internal sealed interface DiagnosticBufferOffer {
    val accepted: Boolean
    val droppedSeverity: DiagnosticSeverity?

    data object AcceptedWithoutDrop : DiagnosticBufferOffer {
        override val accepted = true
        override val droppedSeverity: DiagnosticSeverity? = null
    }

    data class AcceptedAfterDropping(
        override val droppedSeverity: DiagnosticSeverity,
    ) : DiagnosticBufferOffer {
        override val accepted = true
    }

    data class Rejected(
        override val droppedSeverity: DiagnosticSeverity,
    ) : DiagnosticBufferOffer {
        override val accepted = false
    }
}
