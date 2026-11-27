package com.mudlej.mjgallery.media.edit

import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

internal class MarkFixtures {
    val items = HashMap<ContentHash, ByteArray>()
    val contents = EditContents { items[it] }

    fun keep(bytes: ByteArray): ContentHash = ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        "%02x".format(it)
    }).also { items[it] = bytes }

    fun stroke(id: Long, points: List<ImagePoint>, width: Float, color: Int, highlighter: Boolean = false): StrokeMark =
        StrokeMark(id, highlighter, keep(StrokePoints.encode(points)), StrokePoints.bounds(points), width, color)

    fun text(id: Long, body: MarkTextBody, center: ImagePoint, size: Float, color: Int, look: TextLook = TextLook.PLAIN) =
        TextMark(id, keep(body.encode()), center, size, color, look = look)

    fun picture(id: Long, pixels: IntArray, width: Int, height: Int, frame: ImageRect, upright: EditOrientation = EditOrientation()) =
        PictureMark(id, keep(RawPictures.encode(pixels, width, height)), frame, PixelSize(width, height), upright)

    val textures = PictureTextures(RawPictures) { it }

    fun set(recipe: EditRecipe, painter: MarkTextPainter? = BoxPainter): MarkSet? = runBlocking {
        MarkLibrary(contents, painter, textures) { it }.of(recipe)
    }

    fun pipeline(recipe: EditRecipe, picture: PixelSize, finish: Boolean = true) =
        StillPipeline(recipe, picture, finish, StageInputs(set(recipe)))

    object RawPictures : PictureDecoder {
        var decoded = 0

        fun encode(pixels: IntArray, width: Int, height: Int): ByteArray =
            java.nio.ByteBuffer.allocate(8 + 4 * pixels.size).apply { putInt(width); putInt(height); pixels.forEach(::putInt) }.array()

        override fun decode(bytes: ByteArray, size: PixelSize): IntArray? {
            val buffer = java.nio.ByteBuffer.wrap(bytes)
            if (bytes.size < 8 || buffer.int != size.width || buffer.int != size.height || bytes.size != 8 + 4 * size.width * size.height) return null
            decoded++
            return IntArray(size.width * size.height) { buffer.int }
        }
    }

    object BoxPainter : MarkTextPainter {
        private const val EM = MarkTextPainter.LAYOUT_SIZE.toDouble()
        private const val PAD = 0.3 * EM

        override fun measure(body: MarkTextBody, font: String) =
            TextExtent(body.lines.maxOf { it.length } * 0.6 * EM + 2 * PAD, body.lines.size * 1.2 * EM + 2 * PAD)

        override fun draw(body: MarkTextBody, font: String, look: TextLook, align: MarkTextAlign, color: Int, matrix: DoubleArray,
            into: IntArray, width: Int, height: Int) {
            val (a, b, c) = Triple(matrix[0], matrix[1], matrix[2])
            val (d, e, f) = Triple(matrix[3], matrix[4], matrix[5])
            val det = a * e - b * d
            val lines = body.lines
            for (j in 0 until height) for (i in 0 until width) {
                val px = i + 0.5 - c
                val py = j + 0.5 - f
                val x = (e * px - b * py) / det - PAD
                val y = (-d * px + a * py) / det - PAD
                val line = Math.floorDiv(y.toLong(), (1.2 * EM).toLong()).toInt()
                val column = Math.floorDiv(x.toLong(), (0.6 * EM).toLong()).toInt()
                val inked = line in lines.indices && column in lines[line].indices && lines[line][column] != ' ' &&
                    x - column * 0.6 * EM in 0.1 * EM..0.5 * EM && y - line * 1.2 * EM in 0.2 * EM..1.0 * EM
                into[j * width + i] = if (inked) color else 0
            }
        }
    }
}
