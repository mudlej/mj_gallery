package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.mudlej.mjgallery.library.db.LibraryDao
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MIGRATION_1_2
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

@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryAuthorityBindings {
    @Binds abstract fun bindPermissionGateway(gateway: AndroidMediaPermissionGateway): MediaPermissionGateway
    @Binds abstract fun bindMountedVolumeGateway(gateway: AndroidMountedVolumeGateway): MountedVolumeGateway
    @Binds abstract fun bindMediaStoreGateway(gateway: AndroidMediaStoreGateway): MediaStoreGateway
    @Binds
    abstract fun bindInvalidationSource(
        source: AndroidLibraryInvalidationSource,
    ): LibraryInvalidationSource
}

@Module
@InstallIn(SingletonComponent::class)
object LibraryModule {
    @Provides
    @LibraryIo
    fun libraryIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun libraryDatabase(@ApplicationContext context: Context): LibraryDatabase =
        Room.databaseBuilder(context, LibraryDatabase::class.java, "mj-library.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(MIGRATION_1_2)
            .build()

    @Provides
    fun libraryDao(database: LibraryDatabase): LibraryDao = database.libraryDao()
}
