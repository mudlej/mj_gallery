package com.mudlej.mjgallery.benchmark

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
internal annotation class TimelinePerformanceControl

internal object TimelinePerformanceContract {
    const val TARGET_PACKAGE = "com.mudlej.mjgallery.benchmark"
    const val SCRUBBER_DESCRIPTION = "Timeline date scrubber"
    const val REPORT_STATUS_KEY = "timelinePerformanceReport"
    const val SOURCE_REVISION_ARGUMENT = "sourceRevision"
    const val SOURCE_DIRTY_ARGUMENT = "sourceDirty"
    const val SOURCE_MANIFEST_ARGUMENT = "sourceManifestSha256"
    const val TARGET_APK_ARGUMENT = "targetApkSha256"
    const val CONTROLLER_APK_ARGUMENT = "controllerApkSha256"
    const val ACTIVE_RUN_MARKER = "timeline-performance-active"
    const val EXPECTED_SDK_INT = 34
    const val EXPECTED_DISPLAY_WIDTH_PIXELS = 1_440
    const val EXPECTED_DISPLAY_HEIGHT_PIXELS = 3_120
    const val EXPECTED_DENSITY_DPI = 560
    const val FONT_SCALE_DENOMINATOR = 1_000
    const val EXPECTED_FONT_SCALE_PERMILLE = 1_000
    const val EXPECTED_COLUMNS = 2
    const val INDEX_TIMEOUT_MILLIS = 60_000L
    const val SCRUBBER_TIMEOUT_MILLIS = 10_000L
    const val SAMPLE_TIMEOUT_MILLIS = 5_000L
    const val POLL_INTERVAL_MILLIS = 25L
    const val NANOS_PER_MILLI = 1_000_000L
    const val COLOR_TOLERANCE = 8
    const val COLOR_BASE = 32
    const val RED_COLOR_STEP = 64
    const val GREEN_BLUE_COLOR_STEP = 12
    const val IDENTITY_MARKER_CENTER_DP = 12f
    const val EXPECTED_ORDINAL_RADIUS = 60
    val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    val ANIMATION_SCALE_SETTINGS = listOf(
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
    )
    val FILE_PATTERN = TimelineMediaStoreCorpus.FILE_PATTERN
    val SCENARIOS = listOf(
        jumpScenario("cold-deep", 75),
        jumpScenario("cold-reverse", 35),
        jumpScenario("warm-deep", 75),
        jumpScenario("warm-reverse", 35),
    )

    private fun jumpScenario(name: String, progressPercent: Int): JumpScenario {
        val corpusSize = TimelineMediaStoreCorpus.CORPUS_SIZE
        val center = corpusSize * progressPercent / 100
        return JumpScenario(
            name = name,
            progress = progressPercent / 100f,
            expectedOrdinals = (center - EXPECTED_ORDINAL_RADIUS).coerceAtLeast(0)..
                (center + EXPECTED_ORDINAL_RADIUS).coerceAtMost(corpusSize - 1),
        )
    }
}

internal data class JumpScenario(
    val name: String,
    val progress: Float,
    val expectedOrdinals: IntRange,
)

internal data class VisibleCorpusTile(val ordinal: Int, val bounds: android.graphics.Rect)

internal data class EvaluatedTile(
    val tile: VisibleCorpusTile,
    val frameAligned: Boolean,
    val correct: Boolean,
    val wrong: Boolean,
)

internal data class TimelinePerformanceSample(
    val name: String,
    val firstCorrectMillis: Int,
    val twoRowsCorrectMillis: Int,
    val wrongThumbnailCount: Int,
    val identityMismatchCount: Int,
    val expectedMinOrdinal: Int,
    val expectedMaxOrdinal: Int,
    val observedMinOrdinal: Int,
    val observedMaxOrdinal: Int,
) {
    fun failure(): String? {
        val completeLimit = if (name.startsWith("warm-")) 500 else 2_000
        return when {
            firstCorrectMillis > 500 -> "$name first=$firstCorrectMillis ms"
            twoRowsCorrectMillis > completeLimit -> "$name twoRows=$twoRowsCorrectMillis ms (limit=$completeLimit ms)"
            wrongThumbnailCount != 0 -> "$name wrong=$wrongThumbnailCount"
            else -> null
        }
    }
}
