package com.mudlej.mjgallery

import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

internal object EditImportFixtures {
    const val AUTHORITY = "com.mudlej.mjgallery.test.editimport"
    const val PHOTO = "photo.jpg"
    const val GIF = "anim.gif"
    const val CLIP = "clip.mp4"
    const val HUGE = "huge.jpg"
    const val STALL = "stall.jpg"
    const val GARBAGE = "garbage.png"
    const val PHOTO_TAKEN_MILLIS = 1_620_284_889_000L

    fun uri(name: String): Uri = Uri.parse("content://$AUTHORITY/$name")

    fun seed(context: Context) {
        val work = File(context.cacheDir, "edit-import-fixtures").apply { mkdirs() }
        val photo = File(work, PHOTO).also(::photo)
        val clip = File(work, CLIP).also { if (!it.exists()) createViewerTestVideo(it) }
        put(context, PHOTO, photo.readBytes())
        put(context, GIF, gif(4))
        put(context, CLIP, clip.readBytes())
        put(context, GARBAGE, ByteArray(4096) { (it * 31 + 7).toByte() })
    }

    private fun put(context: Context, name: String, bytes: ByteArray) {
        context.contentResolver.openOutputStream(uri(name), "wt")!!.use { it.write(bytes) }
    }

    private fun photo(file: File) {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xFF2E7D32.toInt())
            FileOutputStream(file).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally {
            bitmap.recycle()
        }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2021:05:06 07:08:09")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
            saveAttributes()
        }
    }

    fun gif(frames: Int): ByteArray = java.io.ByteArrayOutputStream().apply {
        fun raw(vararg bytes: Int) = bytes.forEach(::write)
        write("GIF89a".toByteArray(Charsets.US_ASCII))
        raw(1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 255, 64, 32)
        repeat(frames) { index -> raw(0x21, 0xf9, 4, 0, 50, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, if (index % 2 == 0) 0x44 else 0x4c, 1, 0) }
        raw(0x3b)
    }.toByteArray()
}
