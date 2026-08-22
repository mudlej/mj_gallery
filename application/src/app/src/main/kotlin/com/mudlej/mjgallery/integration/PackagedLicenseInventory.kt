package com.mudlej.mjgallery.integration

import android.content.Context
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.feature.settings.LicenseEntry
import com.mudlej.mjgallery.preferences.PreferenceIo
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val INDEX_ASSET = "release-licenses.tsv"
private const val NOTICES_ASSET = "THIRD_PARTY_NOTICES.txt"
private const val INDEX_HEADER = "coordinate\tlicense\tcopyright\tsource\tlicenseText"

sealed interface LicenseInventoryFailure {
    data object Unavailable : LicenseInventoryFailure
    data object Malformed : LicenseInventoryFailure
}

@Singleton
class PackagedLicenseInventory @Inject constructor(
    @ApplicationContext private val context: Context,
    @PreferenceIo private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun load(): Either<LicenseInventoryFailure, List<LicenseEntry>> = withContext(ioDispatcher) {
        try {
            parse(
                index = context.assets.open(INDEX_ASSET).bufferedReader().use { it.readText() },
                notices = context.assets.open(NOTICES_ASSET).bufferedReader().use { it.readText() },
            )
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: IOException) {
            LicenseInventoryFailure.Unavailable.left()
        }
    }

    private fun parse(
        index: String,
        notices: String,
    ): Either<LicenseInventoryFailure, List<LicenseEntry>> {
        val indexLines = index.lineSequence().toList()
        if (indexLines.firstOrNull() != INDEX_HEADER || indexLines.size < 2) {
            return LicenseInventoryFailure.Malformed.left()
        }
        val licenseTexts = parseLicenseTexts(notices) ?: return LicenseInventoryFailure.Malformed.left()
        val entries = ArrayList<LicenseEntry>(indexLines.size - 1)
        for (line in indexLines.drop(1).filter(String::isNotEmpty)) {
            val fields = line.split('\t')
            if (fields.size != 5 || fields.any(String::isBlank)) {
                return LicenseInventoryFailure.Malformed.left()
            }
            val coordinate = fields[0]
            val coordinateParts = coordinate.split(':')
            if (coordinateParts.size != 3) return LicenseInventoryFailure.Malformed.left()
            val licenseText = licenseTexts[fields[4]] ?: return LicenseInventoryFailure.Malformed.left()
            entries += LicenseEntry(
                stableId = coordinate,
                componentName = "${coordinateParts[0]}:${coordinateParts[1]}",
                exactVersionOrRevision = coordinateParts[2],
                copyrightNotice = fields[2],
                licenseName = fields[1],
                sourceUrl = fields[3],
                licenseText = licenseText,
            )
        }
        if (entries.isEmpty() || entries.zipWithNext().any { (first, second) -> first.stableId >= second.stableId }) {
            return LicenseInventoryFailure.Malformed.left()
        }
        return entries.right()
    }

    private fun parseLicenseTexts(notices: String): Map<String, String>? {
        val marker = "===== "
        val suffix = " ====="
        val lines = notices.lines()
        val result = linkedMapOf<String, String>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            if (!line.startsWith(marker) || !line.endsWith(suffix)) {
                index += 1
                continue
            }
            val path = line.substring(marker.length, line.length - suffix.length)
            index += 1
            if (index < lines.size && lines[index].isEmpty()) index += 1
            val start = index
            while (index < lines.size && !(lines[index].startsWith(marker) && lines[index].endsWith(suffix))) {
                index += 1
            }
            val text = lines.subList(start, index).joinToString("\n").trimEnd()
            if (path.isBlank() || text.isBlank() || result.put(path, text) != null) return null
        }
        return result.takeIf(Map<String, String>::isNotEmpty)
    }
}
