package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.Gainmap
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.sin

internal class UltraHdrFixtures(private val fixtures: StillFixtures) {
    fun map(width: Int, height: Int, channels: Int, edge: Boolean = false): GainPlane = GainPlane(width, height, channels,
        IntArray(width * height) {
            val x = it % width
            val y = it / width
            val inside = edge && x in width / 5 until width / 2 && y in height / 3 until height * 3 / 4
            val v = if (inside) 235 else (x * 170 / width + y * 50 / height + 12 * sin(x / 6.0) * cos(y / 4.0) + 12).toInt().coerceIn(0, 255)
            if (channels == 1) v else (0xff shl 24) or (v shl 16) or ((v * 4 / 5 + 20) shl 8) or ((255 - v) / 2 + 40)
        })

    @RequiresApi(34)
    fun metadata(contents: Bitmap) = Gainmap(contents).apply {
        setRatioMin(1f, 0.95f, 1f)
        setRatioMax(4f, 3.5f, 3f)
        setGamma(1f, 0.9f, 1.1f)
        setEpsilonSdr(0.015625f, 0.02f, 0.03f)
        setEpsilonHdr(0.015625f, 0.025f, 0.035f)
        setDisplayRatioForFullHdr(4f)
        setMinDisplayRatioForHdrTransition(1.25f)
    }

    @RequiresApi(34)
    fun write(name: String, width: Int, height: Int, map: GainPlane, quality: Int = 95): File {
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rows = maxOf(1, (1 shl 20) / width)
        val strip = IntArray(width * rows)
        var y = 0
        while (y < height) {
            val count = minOf(rows, height - y)
            for (i in 0 until width * count) {
                val px = i % width
                val py = y + i / width
                val r = (px * 255L / width).toInt()
                val g = (py * 255L / height).toInt()
                val b = ((px + py) % 97) * 2 + 30
                strip[i] = -0x1000000 or (r shl 16) or (g shl 8) or b
            }
            picture.setPixels(strip, 0, width, 0, y, width, count)
            y += count
        }
        val contents = UltraHdrMaps.bitmap(map)
        picture.gainmap = metadata(contents)
        val file = fixtures.file(name)
        FileOutputStream(file).buffered(1 shl 20).use { check(picture.compress(Bitmap.CompressFormat.JPEG, quality, it)) }
        picture.recycle()
        contents.recycle()
        return file
    }

    fun assembled(name: String, width: Int, height: Int): File {
        val primary = fixtures.write("$name.primary.jpg", width, height, fixtures.photo(width, height, 3), Bitmap.CompressFormat.JPEG, 92).readBytes()
        val gray = fixtures.write("$name.map.jpg", width / 4, height / 4, fixtures.noise(width / 4, height / 4, 4), Bitmap.CompressFormat.JPEG, 92).readBytes()
        val map = gray.copyOf(2) + segment(0xE1, XMP_PREFIX + GAIN_MAP_XMP.toByteArray(Charsets.ISO_8859_1)) + gray.copyOfRange(2, gray.size)
        val xmp = segment(0xE1, XMP_PREFIX + CONTAINER_XMP.replace("LENGTH", map.size.toString()).toByteArray(Charsets.ISO_8859_1))
        val mpfSize = 4 + 86
        val tiff = 2 + xmp.size + 4 + 4
        val primaryLength = primary.size + xmp.size + mpfSize
        val mpf = ByteBuffer.allocate(86).apply {
            put("MPF".toByteArray()); put(0); putShort(0x4D4D); putShort(42); putInt(8); putShort(3)
            putShort(0xB000.toShort()); putShort(7); putInt(4); put("0100".toByteArray())
            putShort(0xB001.toShort()); putShort(4); putInt(1); putInt(2)
            putShort(0xB002.toShort()); putShort(7); putInt(32); putInt(50)
            putInt(0)
            putInt(0x030000); putInt(primaryLength); putInt(0); putInt(0)
            putInt(0); putInt(map.size); putInt(primaryLength - tiff); putInt(0)
        }.array()
        val bytes = primary.copyOf(2) + xmp + segment(0xE2, mpf) + primary.copyOfRange(2, primary.size) + map
        return fixtures.file(name).also { it.writeBytes(bytes) }
    }

    private fun segment(code: Int, payload: ByteArray) =
        byteArrayOf(0xFF.toByte(), code.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload

    private companion object {
        val XMP_PREFIX = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
        const val CONTAINER_XMP = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.2"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0"><Container:Directory><rdf:Seq><rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg"/></rdf:li><rdf:li rdf:parseType="Resource"><Container:Item Item:Semantic="GainMap" Item:Mime="image/jpeg" Item:Length="LENGTH"/></rdf:li></rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>"""
        const val GAIN_MAP_XMP = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="XMP Core 5.5.0"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0" hdrgm:GainMapMin="0" hdrgm:GainMapMax="2" hdrgm:Gamma="1" hdrgm:OffsetSDR="0.015625" hdrgm:OffsetHDR="0.015625" hdrgm:HDRCapacityMin="0" hdrgm:HDRCapacityMax="2" hdrgm:BaseRenditionIsHDR="False"/></rdf:RDF></x:xmpmeta>"""
    }
}

internal fun Bitmap.mapPlane(): GainPlane? = if (android.os.Build.VERSION.SDK_INT >= 34 && hasGainmap()) {
    val contents = checkNotNull(gainmap).gainmapContents
    UltraHdrMaps.plane(contents, if (contents.config == Bitmap.Config.ALPHA_8) 1 else 3)
} else null
