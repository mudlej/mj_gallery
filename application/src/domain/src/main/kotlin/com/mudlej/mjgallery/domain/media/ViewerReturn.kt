package com.mudlej.mjgallery.domain.media

data class ViewerReturnRequest(
    val id: String,
    val collection: MediaCollection,
    val position: TimelinePosition,
    val trashPosition: TrashPosition? = null,
)

enum class ViewerReturnOutcome { RESOLVING, PLACED, TERMINAL_FALLBACK, CANCELLED }

data class ViewerReturnReceipt(val requestId: String, val outcome: ViewerReturnOutcome) {
    init { require(outcome != ViewerReturnOutcome.RESOLVING) }
}
