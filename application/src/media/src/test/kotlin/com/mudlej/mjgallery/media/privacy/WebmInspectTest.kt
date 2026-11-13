package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Test

class WebmInspectTest {
    private val segmentId = 0x18538067L
    private val infoId = 0x1549A966L
    private val clusterId = 0x1F43B675L
    private val unknownSize8 = byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1)

    private fun id(value: Long): ByteArray {
        val length = (1..4).first { value < (1L shl (8 * it)) }
        return ByteArray(length) { (value ushr (8 * (length - 1 - it))).toByte() }
    }

    private fun size(value: Int, wide: Boolean): ByteArray = when {
        wide -> bin { u8(0x01); u8(0); u16(0); u32(value.toLong()) }
        value < 0x7F -> bin { u8(0x80 or value) }
        else -> bin { u16(0x4000 or value) }
    }

    private fun el(id: Long, vararg payload: ByteArray, wide: Boolean = false): ByteArray {
        val body = concat(*payload)
        return concat(id(id), size(body.size, wide), body)
    }

    private fun uint(id: Long, value: Long) = el(id, bin { u32(value) })

    private fun text(id: Long, value: String) = el(id, ascii(value))

    private fun header(docType: String = "webm") = el(
        0x1A45DFA3L, uint(0x4286L, 1), uint(0x42F7L, 1), uint(0x42F2L, 4), uint(0x42F3L, 8), text(0x4282L, docType),
        uint(0x4287L, 4), uint(0x4285L, 2),
    )

    private fun info(vararg extra: ByteArray, wide: Boolean = false) = el(
        infoId, uint(0x2AD7B1L, 1_000_000), el(0x4489L, bin { u64(0x40A7700000000000) }), text(0x4D80L, "Android"),
        text(0x5741L, "Android"), *extra, wide = wide,
    )

    private val colour = el(0x55B0L, uint(0x55B1L, 1), uint(0x55BAL, 16), el(0x55D0L, uint(0x55D9L, 1000), uint(0x55DAL, 0)))
    private val video = el(
        0xAEL, uint(0xD7L, 1), uint(0x73C5L, 11), uint(0x83L, 1), text(0x86L, "V_VP9"),
        el(0xE0L, uint(0xB0L, 1920), uint(0xBAL, 1080), colour),
    )
    private val audio = el(
        0xAEL, uint(0xD7L, 2), uint(0x83L, 2), text(0x86L, "A_OPUS"), el(0x63A2L, ascii("OpusHead"), ByteArray(11)),
        el(0xE1L, el(0xB5L, bin { u64(0x40E7700000000000) }), uint(0x9FL, 2)), uint(0x56AAL, 6_500_000),
    )
    private val seekHead = el(0x114D9B74L, el(0x4DBBL, el(0x53ABL, id(infoId)), uint(0x53ACL, 0)))
    private val void = el(0xECL, ByteArray(12))
    private val clusterBody = arrayOf(uint(0xE7L, 0), el(0xA3L, ascii("frame-bytes")), el(0xA0L, el(0xA1L, ascii("block"))))
    private val cluster = el(clusterId, *clusterBody)
    private val cues = el(0x1C53BB6BL, el(0xBBL, uint(0xB3L, 0), el(0xB7L, uint(0xF7L, 1), uint(0xF1L, 0))))

    private fun tracks(vararg entries: ByteArray) = el(0x1654AE6BL, *entries)

    private fun webm(vararg segment: ByteArray, header: ByteArray = header()) = concat(header, el(segmentId, *segment))

    private fun clean() = webm(seekHead, void, info(), tracks(video, audio), cluster, cluster, cues)

    @Test
    fun `a clean MediaMuxer layout passes`() {
        inspect(clean())
        inspect(webm(seekHead, info(wide = true), tracks(video), cluster))
        val open = concat(id(clusterId), byteArrayOf(-1), *clusterBody)
        inspect(concat(header(), id(segmentId), unknownSize8, info(), tracks(video, audio), open, open, cluster, cues))
        inspect(webm(info(), tracks(vorbis(comments = 0)), cluster))
    }

    @Test
    fun `tags, attachments, chapters, title and date are rejected`() {
        assertWebmRejected(webm(info(), tracks(video), cluster, el(0x1254C367L, el(0x7373L, text(0x45A3L, "Secret")))))
        assertWebmRejected(webm(info(), tracks(video), el(0x1941A469L, ByteArray(4)), cluster))
        assertWebmRejected(webm(info(), tracks(video), el(0x1043A770L, ByteArray(4)), cluster))
        assertWebmRejected(webm(info(el(0x4461L, bin { u64(1234) })), tracks(video), cluster))
        assertWebmRejected(webm(info(text(0x7BA9L, "Secret title")), tracks(video), cluster))
        assertWebmRejected(webm(info(el(0x6924L, ByteArray(4))), tracks(video), cluster))
        val open = concat(id(clusterId), byteArrayOf(-1), *clusterBody)
        assertWebmRejected(concat(header(), id(segmentId), unknownSize8, info(), tracks(video), open, el(0x1254C367L, ByteArray(2))))
    }

    @Test
    fun `track names, foreign codecs and vorbis comments are rejected`() {
        assertWebmRejected(webm(info(), tracks(el(0xAEL, uint(0xD7L, 1), text(0x86L, "V_VP9"), text(0x536EL, "Secret"))), cluster))
        assertWebmRejected(webm(info(), tracks(el(0xAEL, uint(0xD7L, 3), text(0x86L, "S_TEXT/UTF8"))), cluster))
        assertWebmRejected(webm(info(), tracks(el(0xAEL, uint(0xD7L, 1))), cluster))
        assertWebmRejected(webm(info(), tracks(vorbis(comments = 1)), cluster))
        assertWebmRejected(webm(info(), tracks(el(0xAEL, text(0x86L, "V_VP8"), el(0xE0L, el(0x7670L, ByteArray(4))))), cluster))
    }

    @Test
    fun `malformed, truncated and trailing input is rejected`() {
        val whole = clean()
        for (cut in listOf(1, 3, 20, 60, whole.size / 2, whole.size - 1)) assertWebmRejected(whole.copyOf(cut))
        assertWebmRejected(concat(whole, byteArrayOf(0xEC.toByte(), 0x80.toByte())))
        assertWebmRejected(webm(info(), tracks(video), cluster, header = header("matroska")))
        assertWebmRejected(webm(info(), tracks(video), el(0xECL, ascii("SecretVoid")), cluster))
        assertWebmRejected(webm(concat(id(infoId), unknownSize8, uint(0x2AD7B1L, 1_000_000)), tracks(video), cluster))
        assertWebmRejected(webm(info(), tracks(video), el(clusterId, uint(0xE7L, 0), concat(byteArrayOf(0xA3.toByte()), byteArrayOf(-1)))))
        assertWebmRejected(webm(info(), tracks(video), concat(byteArrayOf(0), ByteArray(3)), cluster))
        assertWebmRejected(webm(info(), tracks(video), el(0xBFL, ByteArray(3)), cluster))
        assertWebmRejected(concat(el(segmentId, info()), header()))
    }

    private fun vorbis(comments: Int): ByteArray {
        val identification = concat(byteArrayOf(1), ascii("vorbis"), ByteArray(23))
        val comment = concat(byteArrayOf(3), ascii("vorbis"), bin { u32le(4) }, ascii("Xiph"), bin {
            u32le(comments.toLong())
            repeat(comments) { u32le(17); ascii("LOCATION=Secret!!") }
        }, byteArrayOf(1))
        val setup = concat(byteArrayOf(5), ascii("vorbis"), ByteArray(300))
        val laced = concat(bin { u8(2); u8(identification.size); u8(comment.size) }, identification, comment, setup)
        return el(0xAEL, uint(0xD7L, 2), uint(0x83L, 2), text(0x86L, "A_VORBIS"), el(0x63A2L, laced))
    }

    private fun inspect(bytes: ByteArray) = withFile(bytes) { WebmInspect.inspect(it) }

    private fun assertWebmRejected(bytes: ByteArray) = assertRejected { inspect(bytes) }
}
