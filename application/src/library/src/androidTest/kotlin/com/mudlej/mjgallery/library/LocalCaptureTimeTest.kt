package com.mudlej.mjgallery.library

import android.content.ContentValues
import android.graphics.Bitmap
import android.media.ExifInterface
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDateSources
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.localCaptureMillis
import com.mudlej.mjgallery.domain.media.timelineInstant
import com.mudlej.mjgallery.library.db.PendingDateEntity
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.applyPendingDates
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalCaptureTimeTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val losAngeles = ZoneId.of("America/Los_Angeles")
    private val newYork = ZoneId.of("America/New_York")
    private val taken = LocalDateTime.of(2026, 7, 4, 1, 0).atZone(newYork).toInstant().toEpochMilli()
    private val wall = LocalDateTime.of(2026, 7, 4, 1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val july4 = LocalDate.of(2026, 7, 4).toEpochDay()
    private val now = LocalDateTime.of(2026, 11, 18, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val inserted = ArrayList<android.net.Uri>()
    private val fixture = LibraryCoordinatorFixture()

    @After fun close() {
        inserted.forEach { context.contentResolver.delete(it, null, null) }
        fixture.close()
    }

    @Test fun theExifWallClockIsReadWithOrWithoutItsOffsetTag() {
        val source = AndroidCaptureDateSource(context)
        for (offset in listOf("-04:00", null)) {
            val id = publishJpeg("mj-local-${offset != null}-${System.nanoTime()}.jpg", offset)
            val read = source.probe(MediaStore.VOLUME_EXTERNAL_PRIMARY, id) as CaptureProbe.Read
            assertEquals(wall, read.date?.localMillis)
            assertEquals(offset?.let { -4 * 3_600 }, read.date?.offsetSeconds)
            assertEquals(false, read.date?.weak)
        }
    }

    @Test fun aFileDateAheadOfTheClockIsStoredAsWrittenAndJudgedOnlyWhenUsed() {
        val id = publishJpeg("mj-local-future-${System.nanoTime()}.jpg", null, "2099:07:04 01:00:00")
        val read = AndroidCaptureDateSource(context).probe(MediaStore.VOLUME_EXTERNAL_PRIMARY, id) as CaptureProbe.Read
        val future = LocalDateTime.of(2099, 7, 4, 1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(future, read.date?.localMillis)
        val sources = TimelineDateSources(taken, taken / 1_000L, taken / 1_000L, "IMG.jpg", read.date)
        assertEquals(localCaptureMillis(taken, newYork), timelineInstant(sources, now, newYork))
    }

    @Test fun aVideoKeepsItsLocalTimeThroughAnEditTrashAndRestoreWhileDateTakenAndDateAddedStay() = runBlocking {
        val video = row("external_primary", MediaKind.VIDEO, 2)
            .copy(relativePath = "DCIM/Camera/", timelineInstant = local(taken, "VID.mp4", losAngeles), dateTakenMillis = taken)
        val kept = video.timelineInstant
        fun inNewYork(generation: Long, dateTaken: Long = taken) =
            video.copy(generationModified = generation, dateTakenMillis = dateTaken, timelineInstant = local(dateTaken, "VID.mp4", newYork))
        sync(listOf(video), 1)

        sync(listOf(inNewYork(2)), 2)
        assertEquals(kept, instant(MediaKind.VIDEO, 2))
        sync(listOf(inNewYork(3).copy(isTrashed = true, expiresAtSeconds = 2_000_000_000L)), 3)
        assertEquals(kept, scalar("SELECT timelineInstant FROM trash_item WHERE mediaStoreId = 2"))
        assertEquals(0L, scalar("SELECT COUNT(*) FROM media_item"))
        sync(listOf(inNewYork(4)), 4)
        assertEquals(kept, instant(MediaKind.VIDEO, 2))

        val database = fixture.database
        val epoch = requireNotNull(database.libraryDao().accessState()).accessEpoch
        val checkpoint = requireNotNull(database.libraryDao().checkpoint("external_primary"))
        assertTrue(database.libraryDao().commitExact(epoch, FULL, checkpoint, inNewYork(5).toMediaItem(epoch), MediaKind.VIDEO, 2))
        assertEquals(kept, instant(MediaKind.VIDEO, 2))

        val day = 86_400_000L
        sync(listOf(inNewYork(6, taken + day)), 6)
        assertEquals(local(taken + day, "VID.mp4", newYork), instant(MediaKind.VIDEO, 2))
    }

    @Test fun anotherFileReusingAnIdAndGenerationAfterAMediaStoreRebuildDoesNotInheritItsTime() = runBlocking {
        val first = row("external_primary", MediaKind.VIDEO, 2)
            .copy(relativePath = "DCIM/Camera/", timelineInstant = local(taken, "VID.mp4", losAngeles), dateTakenMillis = taken)
        sync(listOf(first), 1)
        val other = first.copy(dateAdded = first.dateAdded + 60, timelineInstant = local(taken, "VID.mp4", newYork))
        fixture.mediaStore.rows = listOf(other)
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v2", 1)
        fixture.coordinator.refreshForTest()
        assertEquals(other.timelineInstant, instant(MediaKind.VIDEO, 2))
    }

    @Test fun aRowDatedByItsOwnExifIsNotHeldAtAnEarlierGuess() = runBlocking {
        val photo = row("external_primary", MediaKind.IMAGE, 1)
            .copy(relativePath = "DCIM/Camera/", timelineInstant = local(taken, "IMG.jpg", losAngeles), dateTakenMillis = taken)
        sync(listOf(photo), 1)
        val database = fixture.database
        val epoch = requireNotNull(database.libraryDao().accessState()).accessEpoch
        val checkpoint = requireNotNull(database.libraryDao().checkpoint("external_primary"))
        val dated = photo.copy(timelineInstant = wall, fileDated = true)
        assertTrue(database.libraryDao().commitExact(epoch, FULL, checkpoint, dated.toMediaItem(epoch), MediaKind.IMAGE, 1, fileDated = true))
        assertEquals(wall, instant(MediaKind.IMAGE, 1))
    }

    private suspend fun sync(rows: List<StagedMedia>, generation: Long) {
        fixture.mediaStore.rows = rows
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v1", generation)
        fixture.coordinator.refreshForTest()
    }

    private fun scalar(sql: String): Long = fixture.database.openHelper.readableDatabase.query(sql)
        .use { assertTrue(it.moveToFirst()); it.getLong(0) }

    @Test fun thePhotoShowsOn4JulyInLosAngelesAndAVideoKeepsItsDayAcrossAZoneChange() = runBlocking {
        val photo = row("external_primary", MediaKind.IMAGE, 1)
            .copy(relativePath = "DCIM/Camera/", timelineInstant = local(taken, "IMG_0001.jpg", losAngeles))
        val video = row("external_primary", MediaKind.VIDEO, 2)
            .copy(relativePath = "DCIM/Camera/", timelineInstant = local(taken + 3_600_000L, "VID.mp4", losAngeles))
        assertEquals(LocalDateTime.of(2026, 7, 3, 22, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), photo.timelineInstant)
        fixture.mediaStore.rows = listOf(photo, video)
        fixture.coordinator.refreshForTest()
        val database = fixture.database
        val epoch = requireNotNull(database.libraryDao().accessState()).accessEpoch
        RoomCaptureDateStore(database).save(emptyList(), listOf(PendingDateEntity("external_primary", MediaKind.IMAGE, 1, 1, wall)))
        assertTrue(database.applyPendingDates(epoch))

        val reader = RoomTimelineReader(database, database.timelineDao())
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, losAngeles.id)
        val days = requireNotNull(reader.prepareNavigation(query).getOrNull())
        assertEquals(listOf(july4 - 1 to 1, july4 to 1), (0 until days.size).map { days.epochDay(it) to days.count(it) })
        val cards = RoomMemoriesReader(database).observeCards(LocalDate.of(2027, 7, 4), losAngeles).first().getOrNull().orEmpty()
        assertEquals(listOf(1L), cards.filter { it.cohort.targetEpochDay == july4 }.map { it.cover.key.mediaStoreId })

        val revision = requireNotNull(database.timelineDao().presentationSnapshot()).presentationRevision
        val inNewYork = video.copy(timelineInstant = local(taken + 3_600_000L, "VID.mp4", newYork))
        val checkpoint = requireNotNull(database.libraryDao().checkpoint("external_primary"))
        assertTrue(database.libraryDao().commitExact(epoch, FULL, checkpoint, inNewYork.toMediaItem(epoch), MediaKind.VIDEO, 2))
        assertEquals(video.timelineInstant, instant(MediaKind.VIDEO, 2))
        assertEquals(revision, requireNotNull(database.timelineDao().presentationSnapshot()).presentationRevision)
        assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()?.status)
        assertTrue(days === reader.prepareNavigation(query.copy(timeZoneId = newYork.id)).getOrNull())

        fixture.mediaStore.rows = listOf(photo.copy(timelineInstant = wall), inNewYork)
        fixture.mediaStore.fence = fixture.mediaStore.fence.withFence("external_primary", "v2", 1)
        fixture.coordinator.refreshForTest()
        assertEquals(video.timelineInstant, instant(MediaKind.VIDEO, 2))
        assertEquals(wall, instant(MediaKind.IMAGE, 1))
    }

    private fun instant(kind: MediaKind, id: Long): Long = fixture.database.openHelper.readableDatabase
        .query("SELECT timelineInstant FROM media_item WHERE kind = ? AND mediaStoreId = ?", arrayOf<Any?>(kind.name, id))
        .use { assertTrue(it.moveToFirst()); it.getLong(0) }

    private fun local(absolute: Long, name: String, zone: ZoneId) =
        timelineInstant(TimelineDateSources(absolute, absolute / 1_000L, absolute / 1_000L, name), now, zone)

    private fun publishJpeg(name: String, offset: String?, original: String = "2026:07:04 01:00:00"): Long {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, original)
            offset?.let { setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
            saveAttributes()
        }
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJLocalCapture/")
        }))
        inserted += uri
        resolver.openOutputStream(uri, "w").use { output -> file.inputStream().use { it.copyTo(requireNotNull(output)) } }
        file.delete()
        return uri.lastPathSegment!!.toLong()
    }
}
