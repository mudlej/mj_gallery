package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.MIGRATION_1_2
import com.mudlej.mjgallery.library.db.MIGRATION_2_3
import com.mudlej.mjgallery.library.db.MIGRATION_3_4
import com.mudlej.mjgallery.library.db.MIGRATION_4_5
import com.mudlej.mjgallery.library.db.MIGRATION_6_7
import com.mudlej.mjgallery.library.db.MIGRATION_7_8
import com.mudlej.mjgallery.library.db.MIGRATION_8_9
import com.mudlej.mjgallery.library.db.MIGRATION_9_10
import com.mudlej.mjgallery.library.db.MIGRATION_5_6
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.TimelineDao
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LibraryIo

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class LibraryDefault

@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryAuthorityBindings {
    @Binds internal abstract fun bindTransfers(coordinator: RoomMediaTransferCoordinator): MediaTransferCoordinator
    @Binds internal abstract fun bindTransferStorage(storage: AndroidTransferStorage): TransferStorage
    @Binds abstract fun bindMediaManagementGateway(gateway: AndroidMediaManagementGateway): MediaManagementGateway
    @Binds abstract fun bindMutationCoordinator(coordinator: RoomMutationCoordinator): MutationCoordinator
    @Binds abstract fun bindMutationConsentGateway(gateway: AndroidMutationConsentGateway): MutationConsentGateway
    @Binds abstract fun bindTrashReader(reader: RoomTrashReader): TrashReader
    @Binds abstract fun bindMediaShareValidator(validator: AndroidMediaShareValidator): MediaShareValidator
    @Binds abstract fun bindMediaDetailsGateway(gateway: AndroidMediaDetailsGateway): MediaDetailsGateway
    @Binds abstract fun bindMediaSelectionReader(reader: RoomMediaSelectionReader): MediaSelectionReader
    @Binds abstract fun bindCoverReader(reader: RoomCoverReader): CoverReader
    @Binds abstract fun bindMediaReadAuthority(authority: LibraryMediaReadAuthority): com.mudlej.mjgallery.domain.media.MediaReadAuthority
    @Binds abstract fun bindPermissionGateway(gateway: AndroidMediaPermissionGateway): MediaPermissionGateway
    @Binds abstract fun bindMountedVolumeGateway(gateway: AndroidMountedVolumeGateway): MountedVolumeGateway
    @Binds abstract fun bindMediaStoreGateway(gateway: AndroidMediaStoreGateway): MediaStoreGateway
    @Binds
    abstract fun bindInvalidationSource(
        source: AndroidLibraryInvalidationSource,
    ): LibraryInvalidationSource
    @Binds abstract fun bindTimelineReader(reader: RoomTimelineReader): TimelineReader
    @Binds abstract fun bindAlbumReader(reader: RoomAlbumReader): AlbumReader
    @Binds abstract fun bindAlbumWarmupReader(reader: RoomAlbumReader): AlbumWarmupReader
    @Binds abstract fun bindAlbumDetailsReader(reader: RoomAlbumReader): AlbumDetailsReader
    @Binds abstract fun bindStorageVolumeLabels(labels: AndroidStorageVolumeLabels): StorageVolumeLabels
    @Binds abstract fun bindTimelineWarmupReader(reader: RoomTimelineReader): TimelineWarmupReader
    @Binds abstract fun bindFolderReader(reader: RoomFolderReader): FolderReader
    @Binds abstract fun bindStartupPreviewWarmupReader(reader: RoomStartupPreviewWarmupReader): StartupPreviewWarmupReader
    @Binds abstract fun bindViewerReader(reader: RoomViewerReader): ViewerReader
    @Binds abstract fun bindHiddenMedia(media: RoomHiddenMedia): HiddenMedia
}

@Module
@InstallIn(SingletonComponent::class)
object LibraryModule {
    @Provides
    @LibraryIo
    fun libraryIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @LibraryDefault
    fun libraryDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    fun libraryDatabase(@ApplicationContext context: Context): LibraryDatabase =
        Room.databaseBuilder(context, LibraryDatabase::class.java, "mj-library.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addCallback(COLLECTION_PROJECTION_CALLBACK)
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
            .build()

    @Provides
    fun projectionDao(database: LibraryDatabase): LibraryProjectionDao = database.libraryDao()

    @Provides
    fun timelineDao(database: LibraryDatabase): TimelineDao = database.timelineDao()

    @Provides
    fun albumDao(database: LibraryDatabase): AlbumDao = database.albumDao()
}
