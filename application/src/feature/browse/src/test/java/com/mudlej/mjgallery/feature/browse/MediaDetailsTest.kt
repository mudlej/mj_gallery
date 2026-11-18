package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.LocationDetails
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaStoreDetails
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ProbedMetadata
import com.mudlej.mjgallery.domain.media.TakenTime
import com.mudlej.mjgallery.library.MediaDetailsFailure
import com.mudlej.mjgallery.library.MediaDetailsGateway
import com.mudlej.mjgallery.media.details.MediaMetadataProbe
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaDetailsTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val a = tile(1)
    private val b = tile(2)

    @Test fun `exposure and aperture formatting`() {
        assertEquals("1/250", exposureText(0.004, Locale.US))
        assertEquals("1/60", exposureText(1 / 60.0, Locale.US))
        assertEquals("2", exposureText(2.0, Locale.US))
        assertEquals("1.5", exposureText(1.5, Locale.US))
        assertEquals("1.8", apertureText(1.8, Locale.US))
        assertEquals("2", apertureText(2.0, Locale.US))
        assertEquals("2.2", apertureText(2.24, Locale.US))
        assertEquals("Google Pixel 8", cameraName("Google", "Pixel 8"))
        assertEquals("Canon EOS R5", cameraName("Canon", "Canon EOS R5"))
        assertEquals("Apple", cameraName("Apple", null))
        assertNull(cameraName(null, null))
        assertEquals("33.888630, 35.495480", coordinatesText(33.88863, 35.49548))
    }

    @Test fun `arabic exposure and coordinates use one digit script and keep their order`() {
        val arabic = Locale.forLanguageTag("ar-u-nu-arab")
        val exposure = exposureText(0.004, arabic)
        assertEquals("\u0661/\u0662\u0665\u0660", exposure)
        val coordinates = coordinatesText(-33.86882, 151.20929, arabic)
        assertTrue(coordinates.none { it in '0'..'9' }, coordinates)
        assertEquals("\u2066-\u0663\u0663\u066b\u0668\u0666\u0668\u0668\u0662\u0660\u2069, " +
            "\u2066\u0661\u0665\u0661\u066b\u0662\u0660\u0669\u0662\u0669\u0660\u2069", coordinates)
        assertEquals("-33.868820, 151.209290", coordinatesText(-33.86882, 151.20929, Locale.forLanguageTag("ar-u-nu-latn")))
    }

    @Test fun `recorded taken time keeps wall clock and reports its offset`() {
        val format = detailsFormatter("MMM d, y, h:mm:ss a", Locale.US, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        val utc = ZoneId.of("UTC")
        val (time, offset) = takenText(TakenTime.Recorded(LocalDateTime.of(2024, 6, 1, 18, 30), ZoneOffset.ofHours(3)), format)
        assertEquals("Jun 1, 2024, 6:30:00 PM", time)
        assertEquals("+03:00", offset)
        assertEquals("+00:00", takenText(TakenTime.Recorded(LocalDateTime.of(2024, 6, 1, 18, 30), ZoneOffset.UTC), format).second)
        assertNull(takenText(TakenTime.Recorded(LocalDateTime.of(2024, 6, 1, 18, 30), null), format).second)
        assertEquals("Jan 1, 1970, 12:00:00 AM", dateTimeText(0, format, utc))
    }

    @Test fun `arabic dates use month names and the locale digits`() {
        val arabic = Locale.forLanguageTag("ar")
        val zero = DecimalStyle.of(arabic).zeroDigit
        val format = detailsFormatter("d MMM y، h:mm:ss a", arabic, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        val text = dateTimeText(0, format, ZoneId.of("UTC"))
        assertTrue(text.none { it in '0'..'9' } || zero == '0', text)
        assertTrue("يناير" in text, text)
        assertEquals(if (zero == '0') "+03:00" else "+${zero}${zero + 3}:${zero}${zero}", localizedDigits("+03:00", arabic))
        val fallback = detailsFormatter("not a ' valid pattern", Locale.US, DateTimeFormatter.ISO_LOCAL_DATE)
        assertEquals("1970-01-01", dateTimeText(0, fallback, ZoneId.of("UTC")))
    }

    @Test fun `folder display drops the trailing slash`() {
        assertEquals("Pictures/MJDemo/Camera", folderText("Pictures/MJDemo/Camera/"))
        assertEquals("DCIM", folderText("DCIM"))
        assertEquals("/", folderText(""))
    }

    @Test fun `details shows tile facts while loading then fills in`() = runBlocking {
        val gateway = Gateway()
        val probe = Probe()
        val model = MediaDetailsViewModel(gateway, probe)
        model.show(a)
        val loading = model.state.value as MediaDetailsState.Loading
        assertEquals("1.jpg", loading.details.file.name)
        assertNull(loading.details.dates.taken)
        gateway.result.complete(MediaStoreDetails(relativePath = "DCIM/", dateTakenMillis = 42).right())
        probe.result.complete(ProbedMetadata(location = LocationDetails.PermissionNeeded))
        val ready = model.state.value as MediaDetailsState.Ready
        assertEquals("DCIM/", ready.details.file.relativePath)
        assertEquals(TakenTime.Recorded(LocalDateTime.ofEpochSecond(a.timelineInstant / 1_000L, 0, ZoneOffset.UTC), null),
            ready.details.dates.taken)
        assertEquals(LocationDetails.PermissionNeeded, ready.details.location)
        model.dismiss()
        assertEquals(MediaDetailsState.Idle, model.state.value)
    }

    @Test fun `store failure is reported but keeps what is known`() = runBlocking {
        val gateway = Gateway().apply { result.complete(MediaDetailsFailure.NOT_FOUND.left()) }
        val model = MediaDetailsViewModel(gateway, Probe().apply { result.complete(null) })
        model.show(a)
        val failed = model.state.value as MediaDetailsState.Failed
        assertEquals("1.jpg", failed.details.file.name)
        assertNull(failed.details.dates.taken)
    }

    @Test fun `stale results never replace a newer item and grant reloads`() = runBlocking {
        val gateway = Gateway()
        val model = MediaDetailsViewModel(gateway, Probe().apply { result.complete(null) })
        model.show(a)
        val first = gateway.result
        gateway.result = CompletableDeferred()
        model.show(b)
        first.complete(MediaStoreDetails(relativePath = "old/").right())
        assertEquals(b, (model.state.value as MediaDetailsState.Loading).tile)
        gateway.result.complete(MediaStoreDetails(relativePath = "new/").right())
        assertEquals("new/", (model.state.value as MediaDetailsState.Ready).details.file.relativePath)
        model.locationAccessResult(false)
        assertTrue(model.state.value is MediaDetailsState.Ready)
        gateway.result = CompletableDeferred()
        model.locationAccessResult(true)
        assertEquals("new/", (model.state.value as MediaDetailsState.Loading).details.file.relativePath)
        assertEquals(2, gateway.requests.count { it == b.key })
        model.dismiss()
    }

    @Test fun `selection details needs exactly one verified item`() {
        assertNull(MediaSelectionState().detailsTarget())
        assertEquals(a, MediaSelectionState(mapOf(a.key to a), verified = true).detailsTarget())
        assertNull(MediaSelectionState(mapOf(a.key to a), verified = false).detailsTarget())
        assertNull(MediaSelectionState(mapOf(a.key to a, b.key to b), verified = true).detailsTarget())
    }

    private class Gateway : MediaDetailsGateway {
        var result = CompletableDeferred<Either<MediaDetailsFailure, MediaStoreDetails>>()
        val requests = mutableListOf<MediaKey>()
        override suspend fun details(key: MediaKey): Either<MediaDetailsFailure, MediaStoreDetails> {
            requests += key
            return result.await()
        }
    }

    private class Probe : MediaMetadataProbe {
        val result = CompletableDeferred<ProbedMetadata?>()
        override suspend fun probe(key: MediaKey): ProbedMetadata? = result.await()
    }

    private fun tile(id: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 20, 20, 0, 1, 1, 1, 30)
}
