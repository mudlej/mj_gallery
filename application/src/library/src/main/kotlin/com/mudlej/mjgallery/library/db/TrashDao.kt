package com.mudlej.mjgallery.library.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.flow.Flow

internal const val TRASH_FROM = """ FROM trash_item m
 JOIN access_state a ON a.singletonId=1 AND a.phase='READY' AND a.accessEpoch=m.accessEpoch
 JOIN volume_checkpoint v ON v.volumeName=m.volumeName AND v.mounted=1 AND v.reconcileState='READY'
 AND v.committedAccessEpoch=a.accessEpoch
 WHERE ((m.kind='IMAGE' AND a.imageGrant!='DENIED') OR (m.kind='VIDEO' AND a.videoGrant!='DENIED')) """ + NOT_HIDDEN + NOT_IN_HIDDEN_ALBUM

@Dao
abstract class TrashDao {
    @Query("SELECT m.generationModified,m.size,m.accessEpoch,v.opaqueVersion AS volumeVersion" + TRASH_FROM +
        " AND m.volumeName=:volumeName AND m.kind=:kind AND m.mediaStoreId=:mediaStoreId")
    abstract fun observePreviewSource(volumeName: String, kind: MediaKind, mediaStoreId: Long): Flow<PreviewReadSnapshot?>
    @Query("SELECT m.*" + TRASH_FROM + " AND m.volumeName=:volume AND m.kind=:kind AND m.mediaStoreId=:id")
    abstract suspend fun exact(volume: String, kind: MediaKind, id: Long): TrashItemEntity?
    @Query("SELECT revision FROM trash_state WHERE singletonId=1")
    abstract suspend fun revision(): Long?
    @Query("SELECT initialized FROM trash_state WHERE singletonId=1")
    abstract suspend fun initialized(): Boolean?
    @RawQuery(observedEntities = [TrashItemEntity::class, AccessStateEntity::class, VolumeCheckpointEntity::class,
        HiddenAlbumEntity::class])
    abstract fun paging(query: SupportSQLiteQuery): PagingSource<Int, TrashItemEntity>
    @RawQuery abstract suspend fun rows(query: SupportSQLiteQuery): List<TrashItemEntity>
    @RawQuery abstract suspend fun count(query: SupportSQLiteQuery): Int
    @RawQuery abstract suspend fun summary(query: SupportSQLiteQuery): TrashSummaryRow
}

data class TrashSummaryRow(val count: Int, val totalSize: Long, val soonestExpiry: Long?)
