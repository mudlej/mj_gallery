package com.mudlej.mjgallery.diagnostics

internal data class SeverityCounts(
    val info: Long = 0,
    val warning: Long = 0,
    val error: Long = 0,
) {
    operator fun plus(other: SeverityCounts): SeverityCounts = SeverityCounts(
        info = saturatedAdd(info, other.info),
        warning = saturatedAdd(warning, other.warning),
        error = saturatedAdd(error, other.error),
    )

    fun increment(severity: EncodedSeverity): SeverityCounts = when (severity) {
        EncodedSeverity.INFO -> copy(info = saturatedAdd(info, 1))
        EncodedSeverity.WARNING -> copy(warning = saturatedAdd(warning, 1))
        EncodedSeverity.ERROR -> copy(error = saturatedAdd(error, 1))
    }

    val isEmpty: Boolean get() = info == 0L && warning == 0L && error == 0L

    private companion object {
        fun saturatedAdd(left: Long, right: Long): Long =
            if (Long.MAX_VALUE - left < right) Long.MAX_VALUE else left + right
    }
}

internal class DiagnosticQueue(
    private val capacity: Int = CAPACITY,
) {
    private val monitor = Any()
    private val entries = ArrayDeque<EncodedDiagnosticRecord>(capacity)
    private var unreportedDrops = SeverityCounts()
    private var totalDrops = SeverityCounts()

    fun offerOrDrop(
        severityWhenUnavailable: EncodedSeverity,
        recordFactory: () -> EncodedDiagnosticRecord?,
    ): EncodedDiagnosticRecord? = synchronized(monitor) {
        val record = recordFactory()
        if (record == null) {
            noteDrop(severityWhenUnavailable)
            return@synchronized null
        }
        if (entries.size < capacity) {
            entries.addLast(record)
            return@synchronized record
        }

        val lowest = entries.minOf { it.severity.ordinal }
        if (record.severity.ordinal < lowest) {
            noteDrop(record.severity)
            return@synchronized null
        }

        val oldestLowest = entries.indexOfFirst { it.severity.ordinal == lowest }
        check(oldestLowest >= 0)
        val evicted = entries.removeAt(oldestLowest)
        noteDrop(evicted.severity)
        entries.addLast(record)
        record
    }

    fun offer(recordFactory: () -> EncodedDiagnosticRecord): EncodedDiagnosticRecord =
        checkNotNull(offerOrDrop(EncodedSeverity.ERROR, recordFactory))

    fun offer(record: EncodedDiagnosticRecord) {
        offer { record }
    }

    fun drainUnderStoreMutex(): QueueDrain = synchronized(monitor) {
        val drained = entries.toList()
        entries.clear()
        val drops = unreportedDrops
        unreportedDrops = SeverityCounts()
        QueueDrain(drained, drops)
    }

    fun restoreUnreportedDropsUnderStoreMutex(drops: SeverityCounts) {
        synchronized(monitor) { unreportedDrops += drops }
    }

    fun notePersistenceLossUnderStoreMutex(lost: SeverityCounts) {
        synchronized(monitor) {
            unreportedDrops += lost
            totalDrops += lost
        }
    }

    fun clearUnderStoreMutex(onLinearized: () -> Unit = {}): QueueClear = synchronized(monitor) {
        val discarded = entries.fold(SeverityCounts()) { counts, record -> counts.increment(record.severity) }
        entries.clear()
        unreportedDrops = SeverityCounts()
        totalDrops = SeverityCounts()
        onLinearized()
        QueueClear(discarded = discarded, lifetimeDrops = totalDrops)
    }

    fun snapshot(): QueueSnapshot = synchronized(monitor) {
        QueueSnapshot(entries.size, totalDrops, unreportedDrops)
    }

    private fun noteDrop(severity: EncodedSeverity) {
        unreportedDrops = unreportedDrops.increment(severity)
        totalDrops = totalDrops.increment(severity)
    }

    companion object {
        const val CAPACITY = 256
    }
}

internal data class QueueDrain(
    val records: List<EncodedDiagnosticRecord>,
    val drops: SeverityCounts,
)
internal data class QueueClear(
    val discarded: SeverityCounts,
    val lifetimeDrops: SeverityCounts,
)
internal data class QueueSnapshot(
    val size: Int,
    val lifetimeDrops: SeverityCounts,
    val unreportedDrops: SeverityCounts,
)
