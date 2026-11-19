package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.domain.memories.memoryCohorts
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal class MemoriesTestLibrary(val zone: ZoneId = ZoneId.of("Asia/Kolkata")) {
    val fixture = TimelineReaderRoomFixture()
    val database get() = fixture.database
    val reader = RoomMemoriesReader(database)
    val progress = RoomMemoryProgressStore(database, IGNORED_DIAGNOSTICS)
    val hidden = RoomHiddenMedia(database) {}
    val sources = RoomMemorySources(database)
    private var epoch = 0L

    fun close() = fixture.close()

    fun at(date: LocalDate, offsetMillis: Long = 0L): Long = date.atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli() + offsetMillis

    fun row(id: Long, instant: Long, added: Long = id, kind: MediaKind = MediaKind.IMAGE, volume: String = PRIMARY,
        path: String? = CAMERA) = fixture.staged(volume, kind, id, instant, added).copy(relativePath = path)

    suspend fun publish(rows: List<ReconcileStagingEntity>) { epoch = fixture.publish(rows) }

    suspend fun add(id: Long, instant: Long, added: Long = id, kind: MediaKind = MediaKind.IMAGE, path: String? = CAMERA) = assertTrue(
        fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(PRIMARY, epoch), MediaItemEntity(volumeName = PRIMARY,
            kind = kind, mediaStoreId = id, relativePath = path, displayName = "$id", mimeType = "image/jpeg", width = 1, height = 1,
            durationMillis = 0, timelineInstant = instant, dateAdded = added, generationModified = 1, size = 1, accessEpoch = epoch),
            kind, id))

    suspend fun remove(id: Long, kind: MediaKind = MediaKind.IMAGE) = assertTrue(
        fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(PRIMARY, epoch), null, kind, id))

    fun redate(id: Long, instant: Long) = database.openHelper.writableDatabase.execSQL(
        "UPDATE media_item SET timelineInstant = ?, timelineSortInstant = ? WHERE volumeName = ? AND mediaStoreId = ?",
        arrayOf<Any>(instant, descendingTimelineComponent(instant), PRIMARY, id),
    )

    fun cohort(unit: MemoryMilestoneUnit, amount: Int, today: LocalDate, zone: ZoneId = this.zone): MemoryCohort =
        memoryCohorts(today, 1970, zone.id).single { it.milestone == MemoryMilestone(unit, amount) }

    suspend fun cards(today: LocalDate, zone: ZoneId = this.zone): List<MemoryCard> =
        requireNotNull(reader.observeCards(today, zone).first().getOrNull())

    suspend fun story(cohort: MemoryCohort, anchor: TimelinePosition?, members: MemoryStoryMembers? = null): MemoryStoryWindow =
        requireNotNull(reader.observeStory(cohort, anchor, members).first().getOrNull())

    suspend fun choices(): List<MemoryAlbumChoice> = requireNotNull(sources.observeChoices().first().getOrNull())

    suspend fun play(cohort: MemoryCohort): List<MediaTile> {
        val played = ArrayList<MediaTile>()
        var window = story(cohort, null)
        val members = window.members
        while (true) {
            val current = window.current ?: return played
            assertEquals(played.size, window.ordinal)
            assertEquals(played.takeLast(12), window.before)
            played += current
            window = story(cohort, position(window.after.firstOrNull() ?: return played), members)
        }
    }

    fun rowCount(table: String): Int = database.query("SELECT COUNT(*) FROM $table", emptyArray()).use { cursor ->
        assertTrue(cursor.moveToFirst())
        cursor.getInt(0)
    }

    companion object {
        const val PRIMARY = "external_primary"
        const val CARD = "1234-5678"
        const val CAMERA = "DCIM/Camera/"
        const val HOUR = 3_600_000L

        fun position(tile: MediaTile) = TimelinePosition(tile.timelineInstant, tile.dateAdded, tile.key)
    }
}
