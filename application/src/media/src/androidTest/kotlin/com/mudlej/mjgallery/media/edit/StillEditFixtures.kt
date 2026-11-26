package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import arrow.core.Either
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

internal class Pixels(val width: Int, val height: Int, val values: IntArray, val colorSpace: ColorSpace?) {
    fun crop(rect: EditCrop) = Pixels(rect.width, rect.height, IntArray(rect.width * rect.height) {
        values[(rect.top + it / rect.width) * width + rect.left + it % rect.width]
    }, colorSpace)

    fun oriented(orientation: EditOrientation): Pixels {
        val size = EditGeometry.displaySize(width, height, orientation)
        return Pixels(size.width, size.height, EditGeometry.orient(values, width, height, orientation), colorSpace)
    }

    fun toned(tone: ToneColor) = Pixels(width, height, values.copyOf().also { ToneColorTables.of(tone).apply(it, 0, it.size) }, colorSpace)

    fun staged(recipe: EditRecipe): Pixels {
        val picture = PixelSize(width, height)
        val frame = StageFrame.of(EditCrop(0, 0, width, height), width, height, picture, recipe.crop)
        val result = kotlinx.coroutines.runBlocking {
            runStages(StillPipeline(recipe, picture).stages, IntArray(values.size), frame, IntArray(values.size), values).copyOf()
        }
        return Pixels(width, height, result, colorSpace).crop(recipe.crop).oriented(recipe.orientation)
    }
}

internal class StillFixtures(private val context: Context) {
    private val directory = File(context.cacheDir, "still-edit-tests").apply { mkdirs() }
    val srgb: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    val staging = File(context.noBackupFilesDir, "edit-staging")

    fun cleanUp() {
        directory.deleteRecursively()
    }

    fun file(name: String) = File(directory, name)

    fun noise(width: Int, height: Int, seed: Int, alpha: Boolean = false): IntArray {
        val random = Random(seed)
        return IntArray(width * height) { if (alpha) random.nextInt() else random.nextInt() or -0x1000000 }
    }

    fun photo(width: Int, height: Int, seed: Int): IntArray {
        val random = Random(seed)
        return IntArray(width * height) {
            val x = it % width
            val y = it / width
            val r = (x * 255 / width + random.nextInt(-12, 13)).coerceIn(0, 255)
            val g = (y * 255 / height + random.nextInt(-12, 13)).coerceIn(0, 255)
            val b = (((x + y) * 128 / (width + height)) + 64 + random.nextInt(-12, 13)).coerceIn(0, 255)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }
    }

    fun write(name: String, width: Int, height: Int, values: IntArray, format: Bitmap.CompressFormat, quality: Int = 100,
        space: ColorSpace = srgb, alpha: Boolean = false): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, alpha, srgb)
        if (alpha) bitmap.isPremultiplied = false
        bitmap.setPixels(values, 0, width, 0, 0, width, height)
        if (space != srgb) bitmap.setColorSpace(space)
        val file = file(name)
        file.outputStream().use { check(bitmap.compress(format, quality, it)) }
        bitmap.recycle()
        return file
    }

    fun read(file: File): Pixels {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.isUnpremultipliedRequired = true
        }
        return pixels(bitmap).also { bitmap.recycle() }
    }

    fun pixels(bitmap: Bitmap): Pixels {
        val space = bitmap.colorSpace
        if (space != srgb) bitmap.setColorSpace(srgb)
        val values = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        if (space != null && space != srgb) bitmap.setColorSpace(space)
        return Pixels(bitmap.width, bitmap.height, values, space)
    }

    fun uri(file: File): Uri = Uri.fromFile(file)

    fun stagedFiles(): List<File> = staging.listFiles()?.toList().orEmpty()

    fun truncate(source: File, name: String, keep: Int): File = file(name).also { target ->
        RandomAccessFile(target, "rw").use { it.write(source.readBytes().copyOf(keep)) }
    }

    fun animatedWebp(name: String, width: Int, height: Int): File {
        val still = write("$name.still.webp", width, height, noise(width, height, 5), Bitmap.CompressFormat.WEBP_LOSSLESS)
        val bytes = still.readBytes()
        var at = 12
        var frame: ByteArray? = null
        while (at + 8 <= bytes.size) {
            val size = le32(bytes, at + 4)
            if (String(bytes, at, 4, Charsets.US_ASCII) == "VP8L") frame = bytes.copyOfRange(at, at + 8 + size + (size and 1))
            at += 8 + size + (size and 1)
        }
        val chunk = checkNotNull(frame)
        val out = java.io.ByteArrayOutputStream()
        fun u24(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff) }
        fun u32(v: Int) { u24(v); out.write((v shr 24) and 0xff) }
        fun id(text: String) = out.write(text.toByteArray(Charsets.US_ASCII))
        val body = java.io.ByteArrayOutputStream()
        out.reset()
        id("VP8X"); u32(10); out.write(0x02 or 0x10); u24(0); u24(width - 1); u24(height - 1)
        id("ANIM"); u32(6); u32(0); out.write(0); out.write(0)
        repeat(2) {
            id("ANMF"); u32(16 + chunk.size); u24(0); u24(0); u24(width - 1); u24(height - 1); u24(100); out.write(0)
            out.write(chunk)
        }
        body.write(out.toByteArray())
        out.reset()
        id("RIFF"); u32(4 + body.size()); id("WEBP")
        out.write(body.toByteArray())
        return file(name).also { it.writeBytes(out.toByteArray()) }
    }

    fun minimalExifJpeg(name: String, width: Int, height: Int, make: String, model: String, orientation: Int, original: String): File {
        val plain = write("$name.plain.jpg", width, height, photo(width, height, 40), Bitmap.CompressFormat.JPEG, 90).readBytes()
        val tiff = java.nio.ByteBuffer.allocate(512).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val makeBytes = (make + "\u0000").toByteArray(Charsets.US_ASCII)
        val modelBytes = (model + "\u0000").toByteArray(Charsets.US_ASCII)
        val dateBytes = (original + "\u0000").toByteArray(Charsets.US_ASCII)
        val makeAt = 8 + 2 + 4 * 12 + 4
        val modelAt = makeAt + makeBytes.size
        val exifAt = (modelAt + modelBytes.size + 1) and 1.inv()
        val dateAt = exifAt + 2 + 12 + 4
        fun entry(tag: Int, type: Int, count: Int, value: Int) {
            tiff.putShort(tag.toShort()); tiff.putShort(type.toShort()); tiff.putInt(count); tiff.putInt(value)
        }
        tiff.put("II".toByteArray()).putShort(42).putInt(8)
        tiff.putShort(4)
        entry(0x010f, 2, makeBytes.size, makeAt)
        entry(0x0110, 2, modelBytes.size, modelAt)
        entry(0x0112, 3, 1, orientation)
        entry(0x8769, 4, 1, exifAt)
        tiff.putInt(0)
        tiff.put(makeBytes).put(modelBytes)
        tiff.position(exifAt)
        tiff.putShort(1)
        entry(0x9003, 2, dateBytes.size, dateAt)
        tiff.putInt(0)
        tiff.put(dateBytes)
        val body = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff.array().copyOf(tiff.position())
        val segment = byteArrayOf(0xff.toByte(), 0xe1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
        return file(name).also { it.writeBytes(plain.copyOf(2) + segment + plain.copyOfRange(2, plain.size)) }
    }

    private fun le32(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
        ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)
}

internal fun <T> Either<EditError, T>.value(): T = fold({ throw AssertionError("Expected success, got $it") }, { it })

internal fun <T> Either<EditError, T>.failure(): EditFailure = fold({ it.failure }, { throw AssertionError("Expected failure, got $it") })

internal suspend fun StillEditSession.render(tone: ToneColor): Bitmap =
    render(EditRecipe(EditCrop(0, 0, source.width, source.height), tone = tone))
