package com.mudlej.mjgallery.di

import android.content.Context
import com.mudlej.mjgallery.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.createAppLocaleAdapter
import com.mudlej.mjgallery.preferences.createPreferenceStore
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
    fun preferenceStore(
        @ApplicationContext context: Context,
        @ApplicationScope applicationScope: CoroutineScope,
        @AppIo ioDispatcher: CoroutineDispatcher,
        diagnosticIdGenerator: DiagnosticIdGenerator,
    ): PreferenceStore = createPreferenceStore(
        context = context,
        processScope = applicationScope,
        ioDispatcher = ioDispatcher,
        nextDiagnosticId = diagnosticIdGenerator::nextId,
    )

    @Provides
    @Singleton
    fun appLocaleAdapter(): AppLocaleAdapter = createAppLocaleAdapter()
}
