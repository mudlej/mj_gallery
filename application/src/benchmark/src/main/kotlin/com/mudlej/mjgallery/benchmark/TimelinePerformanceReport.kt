package com.mudlej.mjgallery.benchmark

internal data class TimelinePerformanceReport(
    val sourceRevision: String,
    val sourceDirty: Boolean,
    val sourceManifestSha256: String,
    val targetApkSha256: String,
    val controllerApkSha256: String,
    val deviceFingerprint: String,
    val sdkInt: Int,
    val deviceIsEmulator: Boolean,
    val displayWidthPixels: Int,
    val displayHeightPixels: Int,
    val densityDpi: Int,
    val fontScalePermille: Int,
    val animationsDisabled: Boolean,
    val externalAccessibilityServicesEnabled: Boolean,
    val corpusRunToken: String,
    val corpusPublishMillis: Int,
    val controlRunMillis: Int,
    val scenarioRunMillis: Int,
    val corpusSize: Int,
    val columns: Int,
    val samples: List<TimelinePerformanceSample>,
) {
    fun toJson(): String = buildString {
        append("{\n")
        append("  \"schemaVersion\": 2,\n")
        append("  \"sourceRevision\": ").appendJsonString(sourceRevision).append(",\n")
        append("  \"sourceDirty\": ").append(sourceDirty).append(",\n")
        append("  \"sourceManifestSha256\": ").appendJsonString(sourceManifestSha256).append(",\n")
        append("  \"targetApkSha256\": ").appendJsonString(targetApkSha256).append(",\n")
        append("  \"controllerApkSha256\": ").appendJsonString(controllerApkSha256).append(",\n")
        append("  \"deviceFingerprint\": ").appendJsonString(deviceFingerprint).append(",\n")
        append("  \"sdkInt\": ").append(sdkInt).append(",\n")
        append("  \"deviceIsEmulator\": ").append(deviceIsEmulator).append(",\n")
        append("  \"displayWidthPixels\": ").append(displayWidthPixels).append(",\n")
        append("  \"displayHeightPixels\": ").append(displayHeightPixels).append(",\n")
        append("  \"densityDpi\": ").append(densityDpi).append(",\n")
        append("  \"fontScalePermille\": ").append(fontScalePermille).append(",\n")
        append("  \"animationsDisabled\": ").append(animationsDisabled).append(",\n")
        append("  \"externalAccessibilityServicesEnabled\": ")
            .append(externalAccessibilityServicesEnabled).append(",\n")
        append("  \"corpusRunToken\": ").appendJsonString(corpusRunToken).append(",\n")
        append("  \"controllerInclusiveTiming\": true,\n")
        append("  \"corpusPublishMillis\": ").append(corpusPublishMillis).append(",\n")
        append("  \"controlRunMillis\": ").append(controlRunMillis).append(",\n")
        append("  \"scenarioRunMillis\": ").append(scenarioRunMillis).append(",\n")
        append("  \"corpusSize\": ").append(corpusSize).append(",\n")
        append("  \"columns\": ").append(columns).append(",\n")
        append("  \"samples\": [\n")
        samples.forEachIndexed { index, sample ->
            append("    {\n")
            append("      \"name\": ").appendJsonString(sample.name).append(",\n")
            append("      \"firstCorrectMillis\": ").append(sample.firstCorrectMillis).append(",\n")
            append("      \"twoRowsCorrectMillis\": ").append(sample.twoRowsCorrectMillis).append(",\n")
            append("      \"wrongThumbnailCount\": ").append(sample.wrongThumbnailCount).append(",\n")
            append("      \"identityMismatchCount\": ").append(sample.identityMismatchCount).append(",\n")
            append("      \"expectedMinOrdinal\": ").append(sample.expectedMinOrdinal).append(",\n")
            append("      \"expectedMaxOrdinal\": ").append(sample.expectedMaxOrdinal).append(",\n")
            append("      \"observedMinOrdinal\": ").append(sample.observedMinOrdinal).append(",\n")
            append("      \"observedMaxOrdinal\": ").append(sample.observedMaxOrdinal).append('\n')
            append("    }")
            if (index != samples.lastIndex) append(',')
            append('\n')
        }
        append("  ]\n")
        append("}\n")
    }
}

private fun StringBuilder.appendJsonString(value: String): StringBuilder {
    append('"')
    value.forEach { character ->
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (character < ' ') {
                append("\\u").append(character.code.toString(16).padStart(4, '0'))
            } else {
                append(character)
            }
        }
    }
    return append('"')
}
