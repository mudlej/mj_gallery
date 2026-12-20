package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.ExifDateTags
import com.mudlej.mjgallery.domain.media.embeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.privacy.ImageContainer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

sealed interface ImportOutcome {
    data class Imported(val subject: EditSubject.Imported) : ImportOutcome
    data class Refused(val reason: ImportRefusal, val capBytes: Long = 0) : ImportOutcome
}

fun interface ImportProgress {
    fun copied(bytes: Long, total: Long?)
}

@Singleton
class EditInbox @Inject constructor(@ApplicationContext private val context: Context) {
    private val root get() = directory(context)

    fun newSlot(): String = UUID.randomUUID().toString()

    suspend fun import(uri: Uri, slot: String, limits: InboxLimits = InboxLimits(), progress: ImportProgress): ImportOutcome {
        val directory = slotDirectory(slot) ?: return ImportOutcome.Refused(ImportRefusal.FAILED)
        var imported = false
        try {
            withContext(Dispatchers.IO) {
                directory.deleteRecursively()
                directory.mkdirs()
            }
            val source = ProviderSource(uri)
            val part = File(directory, PART)
            val copy = InboxCopy(limits, { directory.usableSpace }, ::headKind)
            val outcome = when (val copied = copy.copy(source, part) { progress.copied(it, source.claimedSize) }) {
                is CopyResult.Refused -> ImportOutcome.Refused(copied.reason, copied.capBytes)
                is CopyResult.Copied -> withContext(Dispatchers.IO) { finish(part, copied.kind, source.claimedName) }
            }
            imported = outcome is ImportOutcome.Imported
            return outcome
        } finally {
            if (!imported) withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
        }
    }

    suspend fun discard(slot: String) = withContext(Dispatchers.IO) {
        slotDirectory(slot)?.deleteRecursively()
        Unit
    }

    suspend fun touch(subject: EditSubject) = withContext(Dispatchers.IO) {
        if (subject is EditSubject.Imported) file(context, subject.path)?.parentFile?.setLastModified(System.currentTimeMillis())
        Unit
    }

    suspend fun sweep(keep: EditSubject? = null, keepSlot: String? = null) = withContext(Dispatchers.IO) {
        val kept = setOfNotNull(keepSlot, (keep as? EditSubject.Imported)?.let { file(context, it.path)?.parentFile?.name })
        val cutoff = System.currentTimeMillis() - SWEEP_AGE_MILLIS
        root.listFiles()?.forEach { entry ->
            if (entry.name !in kept && entry.lastModified() < cutoff) entry.deleteRecursively()
        }
        Unit
    }

    fun slotOf(subject: EditSubject.Imported): String? = file(context, subject.path)?.parentFile?.name

    private fun slotDirectory(slot: String): File? =
        slot.takeIf { it.matches(SLOT) }?.let { File(root, it) }

    private fun finish(part: File, kind: MediaKind, claimedName: String?): ImportOutcome {
        val format = try {
            format(part, kind)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } ?: run {
            part.delete()
            return ImportOutcome.Refused(ImportRefusal.FORMAT)
        }
        val target = File(part.parentFile, "source.${format.second}")
        if (!part.renameTo(target)) {
            part.delete()
            return ImportOutcome.Refused(ImportRefusal.FAILED)
        }
        val captured = captured(target, kind)
        return ImportOutcome.Imported(EditSubject.Imported(target.path, sanitizeImportName(claimedName, format.second), kind,
            format.first, target.length(), target.lastModified(), captured))
    }

    private fun format(file: File, kind: MediaKind): Pair<String, String>? = RandomAccessFile(file, "r").use { random ->
        val channel = random.channel
        when (kind) {
            MediaKind.IMAGE -> {
                val container = ImageContainer.sniff(channel) ?: return@use null
                if (container == ImageContainer.WEBP && StillFormat.probe(channel) == null) return@use null
                container.mimeType to container.extension
            }
            MediaKind.VIDEO -> {
                val media = VideoExtraction.read(channel) ?: return@use null
                if (media.tracks.none { it.type == C.TRACK_TYPE_VIDEO }) return@use null
                VIDEO_EXTENSIONS[media.container]?.let { media.container to it }
            }
        }
    }

    private fun captured(file: File, kind: MediaKind): Long? = try {
        when (kind) {
            MediaKind.IMAGE -> ExifInterface(file.path).let { exif ->
                val tags = ExifDateTags(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL), exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED))
                embeddedCaptureDate(tags, System.currentTimeMillis())?.takeIf { !it.weak }?.let { date ->
                    val local = LocalDateTime.ofEpochSecond(Math.floorDiv(date.localMillis, 1000L), 0, ZoneOffset.UTC)
                    val zone = date.offsetSeconds?.let { ZoneOffset.ofTotalSeconds(it) } ?: ZoneId.systemDefault()
                    local.atZone(zone).toInstant().toEpochMilli() + Math.floorMod(date.localMillis, 1000L)
                }
            }
            MediaKind.VIDEO -> MediaMetadataRetriever().run {
                try {
                    setDataSource(file.path)
                    VideoContainers.date(extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
                } finally {
                    release()
                }
            }
        }?.takeIf { it > 0 }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private inner class ProviderSource(private val uri: Uri) : ImportSource {
        private val signal = CancellationSignal()
        @Volatile var claimedName: String? = null
        @Volatile var claimedSize: Long? = null

        override fun open(): InputStream {
            describe()
            signal.throwIfCanceled()
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
                ?: throw FileNotFoundException("No descriptor")
            return try {
                descriptor.createInputStream()
            } catch (failure: IOException) {
                descriptor.close()
                throw failure
            }
        }

        override fun abort() = signal.cancel()

        private fun describe() {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), Bundle(), signal)?.use {
                    if (!it.moveToFirst()) return
                    claimedName = it.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { index -> index >= 0 && !it.isNull(index) }
                        ?.let(it::getString)?.take(NAME_READ_LIMIT)
                    claimedSize = it.getColumnIndex(OpenableColumns.SIZE).takeIf { index -> index >= 0 && !it.isNull(index) }
                        ?.let(it::getLong)?.takeIf { size -> size > 0 }
                }
            } catch (_: RuntimeException) {
            }
        }
    }

    companion object {
        private const val DIRECTORY = "edit-inbox"
        private const val PART = "part"
        private const val NAME_READ_LIMIT = 1024
        private const val SWEEP_AGE_MILLIS = 24L * 60 * 60 * 1000
        private val SLOT = Regex("[0-9a-f-]{36}")
        private val VIDEO_EXTENSIONS = mapOf(
            VideoContainers.MP4 to "mp4", VideoContainers.QUICKTIME to "mov", VideoContainers.THREE_GPP to "3gp",
            VideoContainers.THREE_GPP2 to "3g2", VideoContainers.M4V to "m4v", VideoContainers.WEBM to "webm",
            VideoContainers.MATROSKA to "mkv", VideoExtraction.MP2T to "ts", VideoExtraction.MP2P to "mpg",
            VideoExtraction.AVI to "avi", VideoExtraction.FLV to "flv", VideoExtraction.OGG to "ogv",
        )

        fun directory(context: Context) = File(context.noBackupFilesDir, DIRECTORY)

        fun file(context: Context, path: String): File? {
            val file = try { File(path).canonicalFile } catch (_: IOException) { return null }
            val inbox = try { directory(context).canonicalFile } catch (_: IOException) { return null }
            return file.takeIf { it.parentFile?.parentFile == inbox && it.parentFile?.name?.matches(SLOT) == true }
        }
    }
}

@OptIn(UnstableApi::class)
internal fun headKind(file: File): MediaKind? = try {
    RandomAccessFile(file, "r").use { random ->
        val channel = random.channel
        if (ImageContainer.sniff(channel) != null) return@use MediaKind.IMAGE
        val size = channel.size()
        val extractors = VideoExtraction.extractors()
        try {
            if (extractors.any { sniffs(it, channel, size) }) MediaKind.VIDEO else null
        } finally {
            extractors.forEach { runCatching { it.release() } }
        }
    }
} catch (_: IOException) {
    null
}

@OptIn(UnstableApi::class)
private fun sniffs(extractor: androidx.media3.extractor.Extractor, channel: FileChannel, size: Long): Boolean = try {
    extractor.sniff(DefaultExtractorInput(HeadReader(channel), 0, size))
} catch (_: EOFException) {
    false
} catch (_: ParserException) {
    false
} catch (_: IOException) {
    false
}

@OptIn(UnstableApi::class)
private class HeadReader(private val channel: FileChannel) : DataReader {
    private var position = 0L

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val read = channel.read(ByteBuffer.wrap(buffer, offset, length), position)
        if (read <= 0) return C.RESULT_END_OF_INPUT
        position += read
        return read
    }
}
