package com.mudlej.mjgallery.benchmark

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.provider.MediaStore
import java.time.Instant
import java.time.ZoneId

internal data class TimelineCorpusEntry(
    val ordinal: Int,
    val mediaStoreId: Long,
    val displayName: String,
    val runToken: String,
    val expectedPrimaryColor: Int,
    val expectedSecondaryColor: Int,
)

internal data class TimelineCorpusManifest(
    val entries: List<TimelineCorpusEntry>,
) {
    init {
        require(entries.size == TimelineMediaStoreCorpus.CORPUS_SIZE)
        entries.forEachIndexed { index, entry -> require(entry.ordinal == index) }
        require(entries.map(TimelineCorpusEntry::runToken).distinct().size == 1)
        val mediaStoreIds = entries.map(TimelineCorpusEntry::mediaStoreId)
        require(
            mediaStoreIds.all { mediaStoreId -> mediaStoreId == UNPUBLISHED_MEDIA_STORE_ID } ||
                mediaStoreIds.all { mediaStoreId -> mediaStoreId > 0L } &&
                mediaStoreIds.distinct().size == entries.size,
        )
    }

    val runToken: String = entries.first().runToken

    val primaryColorsByOrdinal: IntArray = IntArray(entries.size) { index ->
        entries[index].expectedPrimaryColor and 0x00ffffff
    }

    val secondaryColorsByOrdinal: IntArray = IntArray(entries.size) { index ->
        entries[index].expectedSecondaryColor and 0x00ffffff
    }

    val identityColorsByOrdinal: IntArray = IntArray(entries.size) { index ->
        entries[index].mediaStoreId
            .takeIf { mediaStoreId -> mediaStoreId > 0L }
            ?.let { mediaStoreId -> TimelineMediaStoreCorpus.renderIdentityColor(mediaStoreId) }
            ?.and(0x00ffffff)
            ?: 0
    }

    private companion object {
        const val UNPUBLISHED_MEDIA_STORE_ID = -1L
    }
}

internal class TimelineMediaStoreCorpus(
    private val context: Context,
) {
    private val resolver = context.contentResolver
    private val ownerPackage = context.packageName
    private val collection = MediaStore.Images.Media.getContentUri(
        MediaStore.VOLUME_EXTERNAL_PRIMARY,
    )
    private val externalCollections = MediaStore.getExternalVolumeNames(context).map { volumeName ->
        MediaStore.Images.Media.getContentUri(volumeName)
    }

    fun ensurePublished(): TimelineCorpusManifest {
        checkNoImages()
        val runToken = System.currentTimeMillis().toString(radix = 36)
        val manifest = expectedManifest(runToken)
        val bitmap = Bitmap.createBitmap(IMAGE_EDGE_PX, IMAGE_EDGE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        try {
            manifest.entries.asReversed().forEach { entry ->
                bitmap.eraseColor(entry.expectedPrimaryColor)
                paint.color = entry.expectedSecondaryColor
                canvas.drawRect(
                    IMAGE_EDGE_PX / 2f,
                    0f,
                    IMAGE_EDGE_PX.toFloat(),
                    IMAGE_EDGE_PX.toFloat(),
                    paint,
                )
                publish(entry, bitmap)
            }
        } finally {
            bitmap.recycle()
        }
        val published = publishedManifest()
        check(published != null) {
            val publishedEntries = publishedEntries()
            val publishedOrdinals = publishedEntries.mapTo(HashSet()) { it.ordinal }
            val missing = ((0 until CORPUS_SIZE).toSet() - publishedOrdinals).take(5)
            "MediaStore did not publish the complete Timeline performance corpus: " +
                "expected=$CORPUS_SIZE, actual=${publishedEntries.size}, missing=$missing, " +
                "raw=${rawPublishedSummary()}"
        }
        check(publishedTimelineDays().size == 1) {
            "Timeline performance corpus must resolve to exactly one device-local day"
        }
        checkNoForeignImages()
        return published
    }

    fun deleteAll() {
        deletePublished()
        val retained = ownedRowCount(FILE_PREFIX)
        check(retained == 0) {
            "MediaStore retained Timeline performance rows after explicit cleanup"
        }
    }

    private fun publish(entry: TimelineCorpusEntry, bitmap: Bitmap) {
        val uri = requireNotNull(
            resolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, entry.displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH)
                    put(MediaStore.Images.Media.WIDTH, IMAGE_EDGE_PX)
                    put(MediaStore.Images.Media.HEIGHT, IMAGE_EDGE_PX)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                },
            ),
        )
        var published = false
        var primaryFailure: Throwable? = null
        try {
            resolver.openOutputStream(uri, "w").use { stream ->
                checkNotNull(stream)
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream))
            }
            check(
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null,
                ) == 1,
            )
            published = true
        } catch (failure: Exception) {
            primaryFailure = failure
            throw failure
        } finally {
            if (!published) {
                try {
                    resolver.delete(uri, null, null)
                } catch (cleanupFailure: RuntimeException) {
                    if (primaryFailure == null) throw cleanupFailure
                    primaryFailure.addSuppressed(cleanupFailure)
                }
            }
        }
    }

    private fun publishedManifest(): TimelineCorpusManifest? {
        val entries = publishedEntries()
        if (entries.size != CORPUS_SIZE) return null
        val byOrdinal = entries.associateBy(TimelineCorpusEntry::ordinal)
        if (byOrdinal.size != CORPUS_SIZE) return null
        if (publishedTimelineOrdinals() != (0 until CORPUS_SIZE).toList()) return null
        return TimelineCorpusManifest(
            entries = List(CORPUS_SIZE) { ordinal -> byOrdinal.getValue(ordinal) },
        )
    }

    private fun publishedEntries(): List<TimelineCorpusEntry> {
        val entries = ArrayList<TimelineCorpusEntry>(CORPUS_SIZE)
        resolver.query(
            collection,
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.IS_PENDING,
                MediaStore.Images.Media.IS_TRASHED,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            ),
            prefixQueryArguments(),
            null,
        ).use { cursor ->
            checkNotNull(cursor)
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val dateColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
            val pendingColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.IS_PENDING)
            val trashedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.IS_TRASHED)
            val ownerColumn = cursor.getColumnIndexOrThrow(
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            )
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameColumn)
                val match = FILE_PATTERN.matchEntire(displayName) ?: continue
                val ordinal = match.groupValues[1].toIntOrNull() ?: continue
                if (ordinal !in 0 until CORPUS_SIZE) continue
                val runToken = match.groupValues[2]
                if (
                    cursor.getString(mimeColumn) != "image/jpeg" ||
                    cursor.getInt(widthColumn) != IMAGE_EDGE_PX ||
                    cursor.getInt(heightColumn) != IMAGE_EDGE_PX ||
                    (!cursor.isNull(dateColumn) && cursor.getLong(dateColumn) > 0L) ||
                    cursor.getLong(dateAddedColumn) <= 0L ||
                    cursor.getString(pathColumn) != RELATIVE_PATH ||
                    cursor.getInt(pendingColumn) != 0 ||
                    cursor.getInt(trashedColumn) != 0 ||
                    !ownerMatches(cursor.getString(ownerColumn))
                ) {
                    continue
                }
                entries += TimelineCorpusEntry(
                    ordinal = ordinal,
                    mediaStoreId = cursor.getLong(idColumn),
                    displayName = displayName,
                    runToken = runToken,
                    expectedPrimaryColor = fingerprintColor(ordinal / COLOR_TOKEN_COUNT),
                    expectedSecondaryColor = fingerprintColor(ordinal % COLOR_TOKEN_COUNT),
                )
            }
        }
        return entries
    }

    private fun deletePublished(prefix: String = FILE_PREFIX) {
        benchmarkRowIds(prefix).forEach { mediaStoreId ->
            resolver.delete(ContentUris.withAppendedId(collection, mediaStoreId), null, null)
        }
    }

    private fun ownedRowCount(prefix: String): Int = benchmarkRowIds(prefix).size

    private fun benchmarkRowIds(prefix: String): List<Long> {
        val ids = ArrayList<Long>()
        val namePattern = ownedNamePattern(prefix)
        resolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME),
            prefixQueryArguments(prefix),
            null,
        ).use { cursor ->
            checkNotNull(cursor)
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                if (isBenchmarkName(cursor.getString(nameColumn), namePattern)) {
                    ids += cursor.getLong(idColumn)
                }
            }
        }
        return ids
    }

    private fun publishedTimelineOrdinals(): List<Int> {
        val ordinals = ArrayList<Int>(CORPUS_SIZE)
        resolver.query(
            collection,
            arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
            Bundle(prefixQueryArguments()).apply {
                putString(
                    android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                    "${MediaStore.Images.Media.DATE_ADDED} DESC, " +
                        "${MediaStore.Images.Media._ID} DESC",
                )
            },
            null,
        ).use { cursor ->
            checkNotNull(cursor)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val displayName = cursor.getString(nameColumn)
                val ordinal = FILE_PATTERN.matchEntire(displayName)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
                    ?: continue
                ordinals += ordinal
            }
        }
        return ordinals
    }

    private fun publishedTimelineDays(): Set<Long> {
        val zone = ZoneId.systemDefault()
        val days = HashSet<Long>()
        resolver.query(
            collection,
            arrayOf(MediaStore.Images.Media.DATE_ADDED),
            prefixQueryArguments(),
            null,
        ).use { cursor ->
            checkNotNull(cursor)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            while (cursor.moveToNext()) {
                days += Instant.ofEpochSecond(cursor.getLong(dateAddedColumn))
                    .atZone(zone)
                    .toLocalDate()
                    .toEpochDay()
            }
        }
        return days
    }

    private fun rawPublishedSummary(): String {
        resolver.query(
            collection,
            arrayOf(
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.IS_PENDING,
                MediaStore.Images.Media.IS_TRASHED,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            ),
            prefixQueryArguments(),
            null,
        ).use { cursor ->
            checkNotNull(cursor)
            if (!cursor.moveToFirst()) return "empty"
            return (0 until cursor.columnCount).joinToString(prefix = "{", postfix = "}") { index ->
                "${cursor.getColumnName(index)}=${cursor.getString(index)}"
            }
        }
    }

    private fun prefixQueryArguments(prefix: String = FILE_PREFIX): Bundle = Bundle().apply {
        putString(
            android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
            "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND " +
                "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND " +
                "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
        )
        putStringArray(
            android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
            arrayOf(RELATIVE_PATH, "$prefix%", ownerPackage),
        )
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }

    private fun expectedManifest(runToken: String): TimelineCorpusManifest = TimelineCorpusManifest(
        entries = List(CORPUS_SIZE) { ordinal ->
            TimelineCorpusEntry(
                ordinal = ordinal,
                mediaStoreId = -1L,
                displayName = "$FILE_PREFIX${ordinal.toString().padStart(6, '0')}-$runToken.jpg",
                runToken = runToken,
                expectedPrimaryColor = fingerprintColor(ordinal / COLOR_TOKEN_COUNT),
                expectedSecondaryColor = fingerprintColor(ordinal % COLOR_TOKEN_COUNT),
            )
        },
    )

    companion object {
        const val CORPUS_SIZE = 25_000
        const val COLOR_TOKEN_COUNT = 1_024
        const val FILE_PREFIX = "mj-perf-25k-v1-"
        const val RELATIVE_PATH = "Pictures/MJGalleryPerformance/"
        private const val IMAGE_EDGE_PX = 256
        private const val FOREIGN_MEDIA_MESSAGE =
            "Timeline performance requires a dedicated device with no foreign image rows"
        val FILE_PATTERN = Regex(
            "${FILE_PREFIX}(\\d{6})-([a-z0-9]+)(?: \\(\\d+\\))?\\.jpg",
        )
        fun fingerprintColor(token: Int): Int {
            require(token in 0 until COLOR_TOKEN_COUNT)
            val red = 32 + ((token shr 8) and 0x03) * 64
            val green = 32 + ((token shr 4) and 0x0f) * 12
            val blue = 32 + (token and 0x0f) * 12
            return Color.rgb(red, green, blue)
        }

        fun renderIdentityColor(mediaStoreId: Long): Int {
            require(mediaStoreId > 0L)
            return fingerprintColor((mediaStoreId and 0x3ffL).toInt())
        }
    }

    private fun foreignImageCount(): Int {
        var count = 0
        externalCollections.forEach { externalCollection ->
            resolver.query(
                externalCollection,
                arrayOf(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.RELATIVE_PATH,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                ),
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                },
                null,
            ).use { cursor ->
                checkNotNull(cursor)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
                val ownerColumn = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameColumn)
                    val path = cursor.getString(pathColumn)
                    val owner = cursor.getString(ownerColumn)
                    val benchmarkOwnedName = isBenchmarkName(
                        name,
                        ownedNamePattern(FILE_PREFIX),
                    )
                    val benchmarkOwned = externalCollection == collection &&
                        ownerMatches(owner) &&
                        path == RELATIVE_PATH &&
                        benchmarkOwnedName
                    if (!benchmarkOwned) count += 1
                }
            }
        }
        return count
    }

    private fun checkNoForeignImages() {
        val foreignCount = foreignImageCount()
        check(foreignCount == 0) {
            "$FOREIGN_MEDIA_MESSAGE: count=$foreignCount, first=${firstForeignImage()}"
        }
    }

    private fun checkNoImages() {
        val imageCount = externalCollections.sumOf { externalCollection ->
            resolver.query(
                externalCollection,
                arrayOf(MediaStore.Images.Media._ID),
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                },
                null,
            ).use { cursor ->
                checkNotNull(cursor)
                cursor.count
            }
        }
        check(imageCount == 0) {
            "$FOREIGN_MEDIA_MESSAGE: count=$imageCount, first=${firstForeignImage()}"
        }
    }

    private fun ownerMatches(owner: String?): Boolean = owner == ownerPackage

    private fun ownedNamePattern(prefix: String): Regex = Regex(
        "${Regex.escape(prefix)}(\\d{6})-[a-z0-9]+(?: \\(\\d+\\))?\\.jpg",
    )

    private fun isBenchmarkName(name: String, pattern: Regex): Boolean = pattern
        .matchEntire(name)
        ?.groupValues
        ?.get(1)
        ?.toIntOrNull()
        ?.let { ordinal -> ordinal in 0 until CORPUS_SIZE }
        ?: false

    private fun firstForeignImage(): String {
        externalCollections.forEach { externalCollection ->
            resolver.query(
                externalCollection,
                arrayOf(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.RELATIVE_PATH,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                ),
                null,
                null,
                null,
            ).use { cursor ->
                checkNotNull(cursor)
                if (cursor.moveToFirst()) {
                    return "volume=$externalCollection," +
                        "name=${cursor.getString(0)},path=${cursor.getString(1)}," +
                        "owner=${cursor.getString(2)}"
                }
            }
        }
        return "unavailable"
    }

}
