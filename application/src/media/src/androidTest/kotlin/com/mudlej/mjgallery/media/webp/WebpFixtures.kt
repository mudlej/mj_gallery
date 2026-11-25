package com.mudlej.mjgallery.media.webp

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

class WebpReference(val name: String, val width: Int, val height: Int, val loop: Int, val durations: List<Int>, val pictures: List<String>)

class WebpFixtures(private val context: Context) {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val resolver = context.contentResolver
    private val inserted = mutableListOf<Uri>()
    val directory: File = File(context.cacheDir, "webp-fixtures").apply { mkdirs() }

    val references: List<WebpReference> = assets.open("webp-fixtures/references.tsv").bufferedReader().readLines().drop(1)
        .filter(String::isNotBlank).map { line ->
            val fields = line.split('\t')
            WebpReference(fields[0], fields[1].toInt(), fields[2].toInt(), fields[3].toInt(), fields[4].split(',').map(String::toInt),
                fields[5].split(','))
        }

    fun bytes(name: String): ByteArray = assets.open("webp-fixtures/$name").use { it.readBytes() }

    fun file(name: String, bytes: ByteArray = bytes(name)): File = File(directory, name).apply { writeBytes(bytes) }

    fun open(file: File): WebpAnimation = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        WebpAnimation.open(descriptor).fold({ throw AssertionError("open ${file.name}: $it") }, { it })
    }

    fun insert(bytes: ByteArray, name: String = "mj-webp-${System.nanoTime()}.webp"): MediaTile {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/webp")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-webp-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (true) {
            val tile = tile(uri)
            if (tile != null && tile.size == bytes.size.toLong()) return tile
            check(SystemClock.elapsedRealtime() < deadline) { "MediaStore did not list $uri" }
            Thread.sleep(50)
        }
    }

    fun uri(tile: MediaTile): Uri = MediaStore.Images.Media.getContentUri("external_primary", tile.key.mediaStoreId)

    fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
        inserted.clear()
        directory.deleteRecursively()
    }

    private fun tile(uri: Uri): MediaTile? {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.SIZE)
        return resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            val key = checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ContentUris.parseId(uri)).getOrNull())
            MediaTile(key, it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), 0L, 0L, it.getLong(4), it.getLong(5), it.getLong(6))
        }
    }

    companion object {
        fun hash(picture: IntArray): String {
            val bytes = ByteArray(picture.size * 4)
            picture.forEachIndexed { index, pixel ->
                if (pixel ushr 24 == 0) return@forEachIndexed
                bytes[index * 4] = (pixel ushr 16).toByte()
                bytes[index * 4 + 1] = (pixel ushr 8).toByte()
                bytes[index * 4 + 2] = pixel.toByte()
                bytes[index * 4 + 3] = (pixel ushr 24).toByte()
            }
            return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }

        fun large(width: Int, height: Int, frames: Int, keyEvery: Int): ByteArray {
            val body = ByteArrayOutputStream()
            fun le(value: Long, bytes: Int) = ByteArray(bytes) { (value ushr (8 * it)).toByte() }
            fun chunk(id: String, data: ByteArray) = id.toByteArray() + le(data.size.toLong(), 4) + data + ByteArray(data.size and 1)
            body.write(chunk("VP8X", byteArrayOf(0x12, 0, 0, 0) + le(width - 1L, 3) + le(height - 1L, 3)))
            body.write(chunk("ANIM", le(0xffffffffL, 4) + le(0, 2)))
            val squareWidth = width / 4 and 1.inv()
            val squareHeight = height / 4 and 1.inv()
            val square = WebpNative.encodeLossless(IntArray(squareWidth * squareHeight) { 0xa0ff8000.toInt() or (it % squareWidth) }, squareWidth, squareHeight)!!
            for (frame in 0 until frames) {
                val key = frame % keyEvery == 0
                val bitstream = if (key) {
                    val shade = frame / keyEvery * 40
                    WebpNative.encodeLossless(IntArray(width * height) { index ->
                        val noise = (index * -0x61c88647 + frame * 0x5bd1e995) ushr 28
                        0xff000000.toInt() or ((index % width * 255 / width) shl 16) or ((index / width * 255 / height) shl 8) or
                            ((shade + noise * 9) and 0xff)
                    }, width, height)!!
                } else square
                val x = if (key) 0 else (frame * 37 % (width - squareWidth)) and 1.inv()
                val y = if (key) 0 else (frame * 23 % (height - squareHeight)) and 1.inv()
                val w = if (key) width else squareWidth
                val h = if (key) height else squareHeight
                val header = le(x / 2L, 3) + le(y / 2L, 3) + le(w - 1L, 3) + le(h - 1L, 3) + le(40, 3) + byteArrayOf(if (key) 2 else 0)
                body.write(chunk("ANMF", header + bitstream.copyOfRange(12, bitstream.size)))
            }
            val payload = body.toByteArray()
            return "RIFF".toByteArray() + le(payload.size + 4L, 4) + "WEBP".toByteArray() + payload
        }
    }
}
