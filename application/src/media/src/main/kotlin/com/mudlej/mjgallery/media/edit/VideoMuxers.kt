package com.mudlej.mjgallery.media.edit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import com.google.common.collect.ImmutableList
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
internal object VideoMuxers {
    fun factory(format: VideoOutputFormat, mp4: Muxer.Factory): Muxer.Factory = when (format) {
        VideoOutputFormat.MP4 -> mp4
        VideoOutputFormat.WEBM -> WebmFactory
        VideoOutputFormat.THREE_GPP -> ThreeGppFactory(mp4)
    }

    private fun types(format: VideoOutputFormat, trackType: Int): ImmutableList<String> = when (trackType) {
        C.TRACK_TYPE_VIDEO -> ImmutableList.copyOf(format.video)
        C.TRACK_TYPE_AUDIO -> ImmutableList.copyOf(format.audio)
        else -> ImmutableList.of()
    }

    private object WebmFactory : Muxer.Factory {
        override fun create(path: String): Muxer = VideoWebmWriter(path)

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> = types(VideoOutputFormat.WEBM, trackType)
    }

    private class ThreeGppFactory(private val mp4: Muxer.Factory) : Muxer.Factory {
        override fun create(path: String): Muxer = ThreeGpp(mp4.create(path), path)

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> = types(VideoOutputFormat.THREE_GPP, trackType)

        override fun supportsWritingNegativeTimestampsInEditList() = mp4.supportsWritingNegativeTimestampsInEditList()
    }

    private class ThreeGpp(private val muxer: Muxer, private val path: String) : Muxer {
        private var avc = false

        override fun addTrack(format: Format): Int {
            if (format.sampleMimeType == VideoCodecs.AVC) avc = true
            return muxer.addTrack(format)
        }

        override fun writeSampleData(trackId: Int, data: ByteBuffer, bufferInfo: BufferInfo) = muxer.writeSampleData(trackId, data, bufferInfo)

        override fun addMetadataEntry(metadataEntry: Metadata.Entry) = muxer.addMetadataEntry(metadataEntry)

        override fun close() {
            muxer.close()
            try {
                RandomAccessFile(path, "rw").use { file ->
                    val head = ByteArray(ISOM_FTYP.size)
                    file.readFully(head)
                    if (!head.contentEquals(ISOM_FTYP)) throw MuxerException("Unexpected file type box", IllegalStateException())
                    file.seek(0)
                    file.write(ftyp(if (avc) "3gp6" else "3gp4"))
                }
            } catch (failure: IOException) {
                throw MuxerException("3GP brand not written", failure)
            }
        }
    }

    private val ISOM_FTYP = ftyp("isom", 0x20000, "isom", "iso2", "mp41")

    fun ftyp(brand: String, minor: Int = 0, vararg compatible: String = arrayOf(brand, "isom", "iso2")): ByteArray =
        ByteBuffer.allocate(28).putInt(28).put("ftyp".toByteArray(Charsets.US_ASCII)).put(brand.toByteArray(Charsets.US_ASCII))
            .putInt(minor).apply { compatible.forEach { put(it.toByteArray(Charsets.US_ASCII)) } }.array()
}
