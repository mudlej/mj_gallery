package com.mudlej.mjgallery.feature.settings

import android.content.Context
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val INDEX_ASSET = "release-licenses.tsv"
private const val NOTICES_ASSET = "THIRD_PARTY_NOTICES.txt"
private const val INDEX_HEADER = "coordinate\tlicense\tcopyright\tsource\tlicenseText"

enum class LicenseInventoryFailure { UNAVAILABLE, MALFORMED }

internal fun interface LicenseInventoryReader {
    suspend fun load(): Either<LicenseInventoryFailure, List<LicenseEntry>>
}

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class SettingsIo

@Singleton
internal class PackagedLicenseInventory @Inject constructor(
    @ApplicationContext private val context: Context,
    @SettingsIo private val ioDispatcher: CoroutineDispatcher,
) : LicenseInventoryReader {
    override suspend fun load(): Either<LicenseInventoryFailure, List<LicenseEntry>> = withContext(ioDispatcher) {
        try {
            parsePackagedLicenseInventory(
                index = context.assets.open(INDEX_ASSET).bufferedReader().use { it.readText() },
                notices = context.assets.open(NOTICES_ASSET).bufferedReader().use { it.readText() },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            LicenseInventoryFailure.UNAVAILABLE.left()
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SettingsLicenseModule {
    @Binds
    abstract fun licenseInventoryReader(inventory: PackagedLicenseInventory): LicenseInventoryReader

    companion object {
        @dagger.Provides
        @SettingsIo
        fun settingsIoDispatcher(): CoroutineDispatcher = Dispatchers.IO
    }
}

internal fun parsePackagedLicenseInventory(
    index: String,
    notices: String,
): Either<LicenseInventoryFailure, List<LicenseEntry>> {
    val indexLines = index.lineSequence().toList()
    if (indexLines.firstOrNull() != INDEX_HEADER || indexLines.size < 2) {
        return LicenseInventoryFailure.MALFORMED.left()
    }
    val licenseTexts = parseLicenseTexts(notices) ?: return LicenseInventoryFailure.MALFORMED.left()
    val entries = ArrayList<LicenseEntry>(indexLines.size - 1)
    for (line in indexLines.drop(1).filter(String::isNotEmpty)) {
        val fields = line.split('\t')
        if (fields.size != 5 || fields.any(String::isBlank)) {
            return LicenseInventoryFailure.MALFORMED.left()
        }
        val coordinate = fields[0]
        val coordinateParts = coordinate.split(':')
        if (coordinateParts.size != 3) return LicenseInventoryFailure.MALFORMED.left()
        val licenseText = licenseTexts[fields[4]] ?: return LicenseInventoryFailure.MALFORMED.left()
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
        return LicenseInventoryFailure.MALFORMED.left()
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
