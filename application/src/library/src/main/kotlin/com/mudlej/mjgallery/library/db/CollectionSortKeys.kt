package com.mudlej.mjgallery.library.db

import java.text.Collator
import java.util.Locale

internal const val TIMELINE_SEEK_STRIDE = 512

internal fun checkpointsDiffer(
    current: List<VolumeCheckpointEntity>,
    replacement: List<VolumeCheckpointEntity>,
    accessEpoch: Long,
) = current.mapNotNull { it.presentationAt(accessEpoch) }.toSet() !=
    replacement.mapNotNull { it.presentationAt(accessEpoch) }.toSet()

internal suspend fun LibraryProjectionDao.publishMissingFolderSortKeys() {
    val version = currentFolderSortKeyVersion()
    if (collectionSortKeyVersion() == version) return
    val english = Collator.getInstance(Locale.ENGLISH)
    val arabic = Collator.getInstance(Locale.forLanguageTag("ar"))
    var afterVolume = ""
    var afterPath = ""
    do {
        val missing = missingFolderSortKeys(version, afterVolume, afterPath, FOLDER_SORT_KEY_BATCH_SIZE)
        if (missing.isEmpty()) {
            writeCollectionSortKeyVersion(version)
            return
        }
        writeFolderSortKeys(missing.map { row ->
            FolderSortKeyEntity(
                volumeName = row.volumeName,
                relativePath = row.relativePath,
                parentPath = row.parentPath,
                englishKey = english.getCollationKey(row.displayName).toByteArray(),
                arabicKey = arabic.getCollationKey(row.displayName).toByteArray(),
                keysReady = true,
                keyVersion = version,
            )
        })
        afterVolume = missing.last().volumeName
        afterPath = missing.last().relativePath
    } while (missing.size == FOLDER_SORT_KEY_BATCH_SIZE)
    writeCollectionSortKeyVersion(version)
}

internal suspend fun LibraryProjectionDao.beginBulkCollectionProjection(volumeName: String?) {
    setCollectionTriggers(false)
    writeCollectionSortKeyVersion("")
    clearAlbumProjection(volumeName)
    clearFolderProjection(volumeName)
    clearFolderMembershipProjection(volumeName)
}

internal suspend fun LibraryProjectionDao.finishBulkCollectionProjection(volumeName: String?) {
    rebuildAlbumProjection(volumeName)
    rebuildFolderMemberships(volumeName)
    rebuildFolderNodes(volumeName)
    updateFolderNodeCounts(volumeName)
    publishMissingFolderSortKeys()
    setCollectionTriggers(true)
}

private const val FOLDER_SORT_KEY_BATCH_SIZE = 512

internal fun currentFolderSortKeyVersion() = "icu-${android.icu.util.VersionInfo.ICU_VERSION}-v1"
