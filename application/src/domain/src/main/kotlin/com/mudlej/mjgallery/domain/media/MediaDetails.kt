package com.mudlej.mjgallery.domain.media

import java.time.LocalDateTime
import java.time.ZoneOffset

data class MediaDetails(
    val file: FileDetails,
    val dates: DateDetails,
    val image: ImageDetails? = null,
    val camera: CameraDetails? = null,
    val video: VideoDetails? = null,
    val location: LocationDetails? = null,
)

data class FileDetails(
    val name: String,
    val mimeType: String,
    val size: Long?,
    val relativePath: String? = null,
    val volume: String? = null,
)

sealed interface TakenTime {
    data class Recorded(val dateTime: LocalDateTime, val offset: ZoneOffset?) : TakenTime
}

data class DateDetails(val taken: TakenTime? = null, val addedMillis: Long? = null, val modifiedMillis: Long? = null)

data class ImageOrientation(val degrees: Int, val mirrored: Boolean)

data class ImageDetails(val width: Int?, val height: Int?, val orientation: ImageOrientation? = null)

data class CameraDetails(
    val make: String? = null,
    val model: String? = null,
    val lens: String? = null,
    val fNumber: Double? = null,
    val exposureSeconds: Double? = null,
    val iso: Int? = null,
    val focalLengthMm: Double? = null,
    val focalLength35Mm: Int? = null,
) {
    val empty get() = this == CameraDetails()
}

enum class HdrFormat { HDR10, HLG, DOLBY_VISION }

data class VideoDetails(
    val durationMillis: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val rotationDegrees: Int? = null,
    val frameRate: Double? = null,
    val bitrate: Long? = null,
    val videoCodec: String? = null,
    val audioCodecs: List<String>? = null,
    val audioTracks: Int? = null,
    val colorStandard: String? = null,
    val hdr: HdrFormat? = null,
)

sealed interface LocationDetails {
    data class Coordinates(val latitude: Double, val longitude: Double) : LocationDetails
    data object PermissionNeeded : LocationDetails
}

data class ProbedMetadata(
    val recorded: TakenTime.Recorded? = null,
    val orientation: ImageOrientation? = null,
    val camera: CameraDetails? = null,
    val video: VideoDetails? = null,
    val location: LocationDetails? = null,
)

data class MediaStoreDetails(
    val relativePath: String? = null,
    val volume: String? = null,
    val dateTakenMillis: Long? = null,
    val dateModifiedSeconds: Long? = null,
    val orientationDegrees: Int? = null,
)

fun MediaTile.tileDetails(): MediaDetails = MediaDetails(
    file = FileDetails(displayName, mimeType, size.takeIf { it > 0L }),
    dates = DateDetails(addedMillis = secondsMillis(dateAdded)),
    image = if (key.kind == MediaKind.IMAGE) ImageDetails(width.takeIf { it > 0 }, height.takeIf { it > 0 }) else null,
    video = if (key.kind == MediaKind.VIDEO) VideoDetails(durationMillis = durationMillis.takeIf { it > 0L },
        width = width.takeIf { it > 0 }, height = height.takeIf { it > 0 }) else null,
)

fun MediaTile.details(store: MediaStoreDetails?, probed: ProbedMetadata?, nowMillis: Long = System.currentTimeMillis()): MediaDetails {
    val base = tileDetails()
    val latest = if (nowMillis > Long.MAX_VALUE - FUTURE_SLACK_MILLIS) Long.MAX_VALUE else nowMillis + FUTURE_SLACK_MILLIS
    val taken = acceptedCaptureDate(probed?.recorded, nowMillis) ?: store?.dateTakenMillis?.takeIf { it in 1L..latest }?.let {
        TakenTime.Recorded(LocalDateTime.ofEpochSecond(Math.floorDiv(timelineInstant, 1_000L), 0, ZoneOffset.UTC), null)
    }
    val orientation = probed?.orientation ?: store?.orientationDegrees?.let { ImageOrientation(it, false) }
    val video = base.video?.let { tile ->
        val probe = probed?.video ?: return@let tile
        probe.copy(durationMillis = probe.durationMillis ?: tile.durationMillis,
            width = probe.width ?: tile.width, height = probe.height ?: tile.height)
    }
    return base.copy(
        file = base.file.copy(relativePath = store?.relativePath?.takeIf { it.isNotBlank() }, volume = store?.volume?.takeIf { it.isNotBlank() }),
        dates = base.dates.copy(taken = taken, modifiedMillis = secondsMillis(store?.dateModifiedSeconds)),
        image = base.image?.copy(orientation = orientation),
        camera = probed?.camera?.takeUnless { it.empty },
        video = video,
        location = probed?.location,
    )
}

private fun secondsMillis(seconds: Long?): Long? =
    seconds?.takeIf { it in 1L..Long.MAX_VALUE / 1_000L }?.times(1_000L)
