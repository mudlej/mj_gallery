package com.mudlej.mjgallery.library

import android.content.Context
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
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
    @Binds internal abstract fun bindEditCommits(coordinator: RoomEditCommitCoordinator): EditCommitCoordinator
    @Binds internal abstract fun bindEditStorage(storage: AndroidEditStorage): EditStorage
    @Binds internal abstract fun bindEditJournal(journal: RoomEditJournal): EditJournal
    @Binds abstract fun bindMediaManagementGateway(gateway: AndroidMediaManagementGateway): MediaManagementGateway
    @Binds abstract fun bindMutationCoordinator(coordinator: RoomMutationCoordinator): MutationCoordinator
    @Binds abstract fun bindMutationConsentGateway(gateway: AndroidMutationConsentGateway): MutationConsentGateway
    @Binds abstract fun bindTrashReader(reader: RoomTrashReader): TrashReader
    @Binds abstract fun bindSearchReader(reader: RoomSearchReader): SearchReader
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
    @Binds abstract fun bindTimelineReader(reader: SortRoutingTimelineReader): TimelineReader
    @Binds abstract fun bindAlbumReader(reader: RoomAlbumReader): AlbumReader
    @Binds abstract fun bindAlbumWarmupReader(reader: RoomAlbumReader): AlbumWarmupReader
    @Binds abstract fun bindAlbumDetailsReader(reader: RoomAlbumReader): AlbumDetailsReader
    @Binds abstract fun bindStorageVolumeLabels(labels: AndroidStorageVolumeLabels): StorageVolumeLabels
    @Binds abstract fun bindTimelineWarmupReader(reader: SortRoutingTimelineReader): TimelineWarmupReader
    @Binds abstract fun bindFolderReader(reader: RoomFolderReader): FolderReader
    @Binds abstract fun bindStartupPreviewWarmupReader(reader: RoomStartupPreviewWarmupReader): StartupPreviewWarmupReader
    @Binds abstract fun bindViewerReader(reader: RoomViewerReader): ViewerReader
    @Binds abstract fun bindHiddenMedia(media: RoomHiddenMedia): HiddenMedia
    @Binds abstract fun bindPins(pins: RoomPins): Pins
    @Binds abstract fun bindFavorites(favorites: RoomFavorites): Favorites
    @Binds abstract fun bindShareLockStore(store: FileShareLockStore): ShareLockStore
    @Binds abstract fun bindLockedMedia(media: RoomLockedMedia): LockedMedia
    @Binds abstract fun bindAlbumLastVisited(store: RoomAlbumLastVisited): AlbumLastVisited
    @Binds abstract fun bindAlbumPlacement(store: RoomAlbumPlacement): AlbumPlacement
    @Binds abstract fun bindMemoriesReader(reader: RoomMemoriesReader): MemoriesReader
    @Binds abstract fun bindFavoritesStoryReader(reader: RoomFavoritesStoryReader): FavoritesStoryReader
    @Binds abstract fun bindMemoryProgressStore(store: RoomMemoryProgressStore): MemoryProgressStore
    @Binds abstract fun bindMemorySources(sources: RoomMemorySources): MemorySources
    @Binds abstract fun bindDateCorrections(resolver: CaptureDateResolver): DateCorrections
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
        buildLibraryDatabase(context)

    @Provides
    fun projectionDao(database: LibraryDatabase): LibraryProjectionDao = database.libraryDao()

    @Provides
    fun timelineDao(database: LibraryDatabase): TimelineDao = database.timelineDao()

    @Provides
    fun captureDateDao(database: LibraryDatabase): com.mudlej.mjgallery.library.db.CaptureDateDao = database.captureDateDao()

    @Provides
    fun albumDao(database: LibraryDatabase): AlbumDao = database.albumDao()
}
