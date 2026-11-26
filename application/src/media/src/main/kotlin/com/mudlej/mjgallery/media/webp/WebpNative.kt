package com.mudlej.mjgallery.media.webp

internal object WebpNative {
    const val OK = 0
    const val UNREADABLE = 1
    const val MALFORMED = 2
    const val NO_MEMORY = 3
    const val INFO_FIELDS = 7
    const val FRAME_FIELDS = 11

    init {
        System.loadLibrary("mjwebp")
    }

    @JvmStatic external fun open(fd: Int, length: Long, info: IntArray): Long

    @JvmStatic external fun frames(handle: Long, target: IntArray): Boolean

    @JvmStatic external fun decode(handle: Long, frame: Int, canvas: IntArray, canvasWidth: Int, canvasHeight: Int): Boolean

    @JvmStatic external fun encodeLossless(pixels: IntArray, width: Int, height: Int): ByteArray?

    @JvmStatic external fun close(handle: Long)
}
