package com.mudlej.mjgallery.di

import android.content.Context
import com.mudlej.mjgallery.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.LastViewedMediaStore
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.createAppLocaleAdapter
import com.mudlej.mjgallery.preferences.PreferenceStores
import com.mudlej.mjgallery.preferences.createPreferenceStores
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppIo

@Module
@InstallIn(SingletonComponent::class)
object PreferenceModule {
    @Provides
    @AppIo
    fun appIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun preferenceStores(
        @ApplicationContext context: Context,
        @ApplicationScope applicationScope: CoroutineScope,
        @AppIo ioDispatcher: CoroutineDispatcher,
        diagnosticIdGenerator: DiagnosticIdGenerator,
    ): PreferenceStores = createPreferenceStores(
        context = context,
        processScope = applicationScope,
        ioDispatcher = ioDispatcher,
        nextDiagnosticId = diagnosticIdGenerator::nextId,
    )

    @Provides
    @Singleton
    fun preferenceStore(stores: PreferenceStores): PreferenceStore = stores.preferences

    @Provides
    @Singleton
    fun lastViewedMediaStore(stores: PreferenceStores): LastViewedMediaStore = stores.lastViewed

    @Provides
    @Singleton
    fun appLocaleAdapter(): AppLocaleAdapter = createAppLocaleAdapter()
}
