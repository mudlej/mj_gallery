package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import arrow.core.right
import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.domain.memories.memoryCohorts
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MemorySql
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoriesScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "memories-scale.db"
    private val volume = "external_primary"
    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 11, 17)
    private val bigDay = today.minusYears(1)

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun cardsStoryAndCompletionStayIndexedAndShortOnALargeLibrary(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            publish(database)
            val hiddenKeys = (1..HIDDEN / 2).flatMap { listOf(it * 10L, BIG + it * 250L) }.map { key(volume, MediaKind.IMAGE, it) }
            assertEquals(HIDDEN, RoomHiddenMedia(database) {}.hide(hiddenKeys))
            val reader = RoomMemoriesReader(database)
            val store = RoomMemoryProgressStore(database, IGNORED_DIAGNOSTICS)
            val cohort = memoryCohorts(today, 2019, zone.id).single { it.milestone == MemoryMilestone(MemoryMilestoneUnit.YEARS, 1) }
            val span = cohort.sortSpan()!!
            val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
            val members = database.query("""
                SELECT COUNT(*) FROM media_item AS m WHERE m.timelineInstant >= ${cohort.instantRange().startMillis}
                  AND m.timelineInstant < ${cohort.instantRange().endMillisExclusive} AND m.relativePath = 'DCIM/Camera/' AND NOT EXISTS (
                    SELECT 1 FROM hidden_item AS h WHERE h.kind = m.kind AND h.mediaStoreId = m.mediaStoreId)
            """.trimIndent(), emptyArray()).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            assertTrue("$members", members in BIG * 9 / 10 - HIDDEN / 2..BIG + 40)

            val oldest = database.memoryDao().playRows(revision, span.afterSort, span.throughSort, 1, 0).single().media()
            val cardsMillis = median {
                val cards = reader.observeCards(today, zone).first().getOrNull()!!
                assertEquals(CARDS, cards.size)
                assertEquals(members, cards.single { it.cohort == cohort }.count)
                val card = cards.single { it.cohort == cohort }
                assertEquals(oldest, card.start)
                assertEquals(oldest, card.cover)
            }
            val anchor = database.memoryDao().playRows(revision, span.afterSort, span.throughSort, 1, DEEP).single().position()
            val openMillis = median {
                val window = reader.observeStory(cohort, anchor).first().getOrNull()!!
                assertEquals(members, window.members?.keys?.size)
            }
            val fixed = reader.observeStory(cohort, null).first().getOrNull()!!.members!!
            val storyMillis = median {
                val window = reader.observeStory(cohort, anchor, fixed).first().getOrNull()!!
                assertEquals(anchor.key, window.current?.key)
                assertEquals(DEEP to members, window.ordinal to window.count)
                assertEquals(12 to 12, window.before.size to window.after.size)
            }
            store.saveResume(cohort, today, anchor.key, 1_000)
            val keys = database.memoryDao().playRows(revision, span.afterSort, span.throughSort, members, 0).map { it.media().key }
            val seenAllMillis = timedNanos { assertEquals(Unit.right(), store.markSeen(cohort, today, keys)) } / 1e6
            val seenOneMillis = median { store.markSeen(cohort, today, listOf(anchor.key)) }
            val completeMillis = timedNanos { assertEquals(Unit.right(), store.markCompleted(cohort, today)) } / 1e6
            val repeatMillis = timedNanos { store.markCompleted(cohort, today) } / 1e6
            val seenCardsMillis = median { assertTrue(reader.observeCards(today, zone).first().getOrNull()!!.single { it.cohort == cohort }.seen) }
            RoomMemorySources(database).setIncluded(com.mudlej.mjgallery.domain.media.AlbumId(volume, "Pictures/WhatsApp/"), true)
            val customizedCardsMillis = median {
                val count = reader.observeCards(today, zone).first().getOrNull()!!.single { it.cohort == cohort }.count
                assertTrue("$count", count >= members + BIG / 10)
            }
            Log.i(TAG, "customizedCards=${customizedCardsMillis}ms storyOpen=${openMillis}ms")
            insertEpochItem(database)
            val sparseCardsMillis = median {
                assertEquals(CARDS, reader.observeCards(today, zone).first().getOrNull()!!.size)
            }
            Log.i(TAG, "sparseCardsWithA1970Item=${sparseCardsMillis}ms")
            val neighbourMillis = median {
                val days = reader.neighbourDays(cohort).getOrNull()!!
                assertEquals(bigDay.minusDays(1) to bigDay.plusDays(1), days.earlier to days.later)
            }
            Log.i(TAG, "neighbourDays=${neighbourMillis}ms")
            assertTrue("neighbour days $neighbourMillis", neighbourMillis < STORY_LIMIT_MILLIS)
            Log.i(TAG, "items=$COUNT cohort=$members hidden=$HIDDEN cards=${cardsMillis}ms cardsWithSeenCheck=${seenCardsMillis}ms " +
                "storyWindowAtOrdinal$DEEP=${storyMillis}ms markSeenAll=${seenAllMillis}ms markSeenOne=${seenOneMillis}ms " +
                "markCompleted=${completeMillis}ms markCompletedAgain=${repeatMillis}ms")

            val plans = plans(database, revision, span, cohort.id)
            plans.forEach { (query, plan) -> Log.i(TAG, "plan $query=$plan") }
            for ((query, plan) in plans) {
                val grouping = query == "dayCounts"
                assertTrue("$query $plan", plan.none {
                    it == "SCAN m" || it.startsWith("SCAN m ") || "AUTOMATIC" in it || "TEMP B-TREE" in it && !(grouping && "GROUP BY" in it)
                })
                assertTrue("$query $plan", plan.any { SEEK_INDEX in it || COVERING_SEARCH in it ||
                    query in BY_KEY && "sqlite_autoindex_media_item_1" in it })
            }
            for (query in listOf("dayCounts", "dayKeys")) {
                assertTrue("$query ${plans[query]}", plans.getValue(query).any { "SEARCH m USING INDEX $SEEK_INDEX" in it })
            }
            assertTrue("countBefore ${plans["countBefore"]}", plans.getValue("countBefore").any { COVERING_SEARCH in it })
            assertTrue("countBefore ${plans["countBefore"]}", plans.getValue("countBefore").any { ROW_VALUE_SEEK in it })

            assertTrue("cards $cardsMillis", cardsMillis < CARDS_LIMIT_MILLIS)
            assertTrue("cards with seen check $seenCardsMillis", seenCardsMillis < CARDS_LIMIT_MILLIS)
            assertTrue("customized cards $customizedCardsMillis", customizedCardsMillis < CARDS_LIMIT_MILLIS)
            assertTrue("sparse cards $sparseCardsMillis", sparseCardsMillis < CARDS_LIMIT_MILLIS)
            assertTrue("story $storyMillis", storyMillis < STORY_LIMIT_MILLIS)
            assertTrue("story open $openMillis", openMillis < STORY_LIMIT_MILLIS)
            assertTrue("markCompleted $completeMillis", completeMillis < COMPLETE_LIMIT_MILLIS)
            assertTrue("markSeen one $seenOneMillis", seenOneMillis < COMPLETE_LIMIT_MILLIS)
        } finally { database.close() }
    }

    private fun plans(database: LibraryDatabase, revision: Long, span: MemorySortSpan, cohortId: String): Map<String, List<String>> {
        val day = arrayOf<Any>(revision, span.afterSort, span.throughSort)
        val anchor = arrayOf<Any>(span.throughSort - 1_000, descendingTimelineComponent(100), volume, "IMAGE", descendingTimelineComponent(100))
        return mapOf(
            "dayCounts" to SimpleSQLiteQuery(MemorySql.DAY_COUNTS, day),
            "play" to SimpleSQLiteQuery(MemorySql.PLAY, arrayOf(*day, 1, 3_000)),
            "playKeys" to SimpleSQLiteQuery(MemorySql.PLAY_KEYS, day),
            "firstCamera" to SimpleSQLiteQuery(MemorySql.FIRST_CAMERA, day),
            "member" to SimpleSQLiteQuery(MemorySql.MEMBER, arrayOf(*day, volume, "IMAGE", 100)),
            "dayKeys" to SimpleSQLiteQuery(MemorySql.DAY_KEYS, day),
            "countBefore" to SimpleSQLiteQuery(MemorySql.COUNT_BEFORE, arrayOf(revision, span.throughSort, *anchor)),
            "hasUnseen" to SimpleSQLiteQuery(MemorySql.HAS_UNSEEN, arrayOf(*day, cohortId)),
            "earlier" to SimpleSQLiteQuery(MemorySql.EARLIER, arrayOf(revision, span.throughSort)),
            "later" to SimpleSQLiteQuery(MemorySql.LATER, arrayOf(revision, span.afterSort)),
        ).mapValues { (_, query) -> database.plan(query) }
    }

    private fun insertEpochItem(database: LibraryDatabase) = database.openHelper.writableDatabase.execSQL("""
        INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, timelineSortInstant,
            dateAddedSortValue, mediaStoreIdSortValue, nameSortKey)
        SELECT volumeName, kind, ${COUNT + 1}, relativePath, 'epoch', mimeType, width, height, durationMillis, $EPOCH_ITEM_MILLIS,
            dateAdded, generationModified, size, accessEpoch, ${descendingTimelineComponent(EPOCH_ITEM_MILLIS)}, dateAddedSortValue,
            ${descendingTimelineComponent(COUNT + 1L)}, nameSortKey
        FROM media_item WHERE volumeName = '$volume' AND kind = 'IMAGE' AND mediaStoreId = 1
    """.trimIndent())

    private suspend fun median(block: suspend () -> Unit): Double {
        repeat(2) { block() }
        val samples = (1..RUNS).map { timedNanos { block() } / 1e6 }
        return samples.sorted()[samples.size / 2]
    }

    private inline fun timedNanos(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return SystemClock.elapsedRealtimeNanos() - start
    }

    private suspend fun publish(database: LibraryDatabase) {
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        val bigStart = bigDay.atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        val spreadStart = LocalDate.of(2016, 11, 1).atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli()
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence, nameSortKey, displayNameSearch)
            SELECT 'seed', '$volume', 'IMAGE', value,
                CASE WHEN value % 10 = 5 THEN 'Pictures/WhatsApp/' WHEN value % 2 = 0 OR value <= $BIG THEN 'DCIM/Camera/'
                    ELSE 'Pictures/A' || (value % 60) || '/' END,
                'IMG_' || value || '.jpg', 'image/jpeg', 1, 1, 0,
                CASE WHEN value <= $BIG THEN $bigStart + value * 10000 ELSE $spreadStart + (value - $BIG) * $SPREAD_STEP_MILLIS END,
                value, 1, value, 0, 0, $epoch, 0, '1img_0' || length(value) || value || '.jpg', 'img_' || value || '.jpg'
            FROM n
        """.trimIndent())
        assertTrue(dao.publishSnapshot("seed", epoch, listOf(VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch))))
    }

    private companion object {
        const val TAG = "MJMemoriesScale"
        const val SEEK_INDEX = "index_media_item_active_timeline_seek"
        const val ROW_VALUE_SEEK = "(timelineSortInstant,dateAddedSortValue,volumeName,kind,mediaStoreIdSortValue)"
        const val COVERING_SEARCH = "SEARCH m USING COVERING INDEX index_media_item_search"
        const val COUNT = 50_000
        const val CARDS = 30
        const val BIG = 5_000
        const val DEEP = 3_000
        const val HIDDEN = 300
        const val SPREAD_STEP_MILLIS = 7_000_000L
        const val EPOCH_ITEM_MILLIS = 100_000_000L
        val BY_KEY = setOf("member")
        const val RUNS = 9
        const val CARDS_LIMIT_MILLIS = 300.0
        const val STORY_LIMIT_MILLIS = 100.0
        const val COMPLETE_LIMIT_MILLIS = 500.0
    }
}
