package com.mudlej.mjgallery.media

internal class MediaCallbackFence {
    var generation: Long = 0
        private set
    private var closed = false

    fun advance() { generation++ }
    fun accepts(generation: Long): Boolean = !closed && generation == this.generation
    fun close() { closed = true }
}
