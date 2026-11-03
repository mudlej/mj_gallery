package com.mudlej.mjgallery.diagnostics

internal class DiagnosticEarlyBuffer {
    private val events = ArrayDeque<DiagnosticEvent>()

    fun holdUntilOpen(event: DiagnosticEvent, isOpen: () -> Boolean): Boolean = synchronized(events) {
        !isOpen() && events.size < MAX_EVENTS && events.add(event)
    }

    fun release(record: (DiagnosticEvent) -> Unit) {
        val held = synchronized(events) { events.toList().also { events.clear() } }
        held.forEach(record)
    }

    fun clear() = synchronized(events) { events.clear() }

    private companion object {
        const val MAX_EVENTS = 64
    }
}
