package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.AlbumDetails
import com.mudlej.mjgallery.library.AlbumDetailsReader
import com.mudlej.mjgallery.library.AlbumReaderFailure
import com.mudlej.mjgallery.library.StorageVolumeLabels
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AlbumDetailsTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val camera = AlbumId("external_primary", "DCIM/Camera/")
    private val trips = AlbumId("external_primary", "Pictures/Trips/")
    private val utc = ZoneId.of("UTC")
    private val us = detailsFormatter("MMM d, y", Locale.US, java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)

    @Test fun `date range collapses to one date on the same day`() {
        val morning = millis(2024, 6, 1, 8)
        val night = millis(2024, 6, 1, 23)
        assertEquals("Jun 1, 2024" to null, albumDateRange(morning, night, us, utc))
        assertEquals("Jan 2, 2023" to "Jun 1, 2024", albumDateRange(millis(2023, 1, 2, 12), night, us, utc))
        assertNull(albumDateRange(null, null, us, utc))
    }

    @Test fun `date range uses the device zone for day boundaries`() {
        val late = millis(2024, 6, 1, 23)
        val next = millis(2024, 6, 2, 1)
        assertEquals("Jun 1, 2024" to "Jun 2, 2024", albumDateRange(late, next, us, utc))
        assertEquals("Jun 2, 2024" to null, albumDateRange(late, next, us, ZoneId.of("Asia/Beirut")))
    }

    @Test fun `details load then dismiss`() = runBlocking {
        val reader = Reader()
        val model = AlbumDetailsViewModel(reader, Labels("Internal shared storage"))
        model.show(camera, "Camera")
        assertEquals(AlbumDetailsState.Loading(camera, "Camera"), model.state.value)
        val details = AlbumDetails(camera, 3, 1, 4_000, 10, 20)
        reader.result.complete(details.right())
        assertEquals(AlbumDetailsState.Ready(camera, "Camera", details, "Internal shared storage"), model.state.value)
        assertEquals(4, details.items)
        model.dismiss()
        assertEquals(AlbumDetailsState.Idle, model.state.value)
    }

    @Test fun `failure keeps the album identity`() = runBlocking {
        val reader = Reader().apply { result.complete(AlbumReaderFailure.STALE_GENERATION.left()) }
        val model = AlbumDetailsViewModel(reader, Labels(null))
        model.show(camera, "Camera")
        assertEquals(AlbumDetailsState.Failed(camera, "Camera", null), model.state.value)
    }

    @Test fun `a stale result never replaces a newer album`() = runBlocking {
        val reader = Reader()
        val model = AlbumDetailsViewModel(reader, Labels(null))
        model.show(camera, "Camera")
        val first = reader.result
        reader.result = CompletableDeferred()
        model.show(trips, "Trips")
        first.complete(AlbumDetails(camera, 1, 0, 1, 1, 1).right())
        assertEquals(AlbumDetailsState.Loading(trips, "Trips"), model.state.value)
        val details = AlbumDetails(trips, 0, 2, 9, 5, 6)
        reader.result.complete(details.right())
        assertEquals(AlbumDetailsState.Ready(trips, "Trips", details, null), model.state.value)
        assertEquals(listOf(camera, trips), reader.requests)
        model.dismiss()
    }

    private class Reader : AlbumDetailsReader {
        var result = CompletableDeferred<Either<AlbumReaderFailure, AlbumDetails>>()
        val requests = mutableListOf<AlbumId>()
        override suspend fun details(album: AlbumId): Either<AlbumReaderFailure, AlbumDetails> {
            requests += album
            return result.await()
        }
    }

    private class Labels(private val label: String?) : StorageVolumeLabels {
        override suspend fun describe(volumeName: String): String? = label
    }

    private fun millis(year: Int, month: Int, day: Int, hour: Int) =
        LocalDateTime.of(year, month, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
}
