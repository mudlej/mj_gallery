package com.mudlej.mjgallery.di

import android.content.Context
import com.mudlej.mjgallery.diagnostics.AndroidDiagnosticClock
import com.mudlej.mjgallery.diagnostics.AndroidProcessExitSource
import com.mudlej.mjgallery.diagnostics.AndroidProcessSummaryPlatform
import com.mudlej.mjgallery.diagnostics.BuildVariantDiagnosticMirror
import com.mudlej.mjgallery.diagnostics.DiagnosticEncodedMirror
import com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorder
import com.mudlej.mjgallery.diagnostics.RandomDiagnosticIdGenerator
import com.mudlej.mjgallery.diagnostics.SecureDiagnosticRandom
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticClock
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticKeyMaterialSource
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticRandom
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitSource
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryPlatform
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryEncoder
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryStateMachine
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DiagnosticIo

@Module
@InstallIn(SingletonComponent::class)
abstract class DiagnosticBindings {
    @Binds
    @Singleton
    abstract fun bindDiagnosticSink(recorder: LocalDiagnosticRecorder): DiagnosticSink

    @Binds
    @Singleton
    abstract fun bindDiagnosticStore(recorder: LocalDiagnosticRecorder): DiagnosticStore
}

@Module
@InstallIn(SingletonComponent::class)
object DiagnosticModule {
    @Provides
    @Singleton
    @ApplicationScope
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @DiagnosticIo
    fun diagnosticIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    fun diagnosticClock(): DiagnosticClock = AndroidDiagnosticClock

    @Provides
    @Singleton
    fun diagnosticRandom(): SecureDiagnosticRandom = SecureDiagnosticRandom()

    @Provides
    fun randomInterface(random: SecureDiagnosticRandom): DiagnosticRandom = random

    @Provides
    fun keyMaterialSource(random: SecureDiagnosticRandom): DiagnosticKeyMaterialSource = random

    @Provides
    @Singleton
    fun diagnosticIdGenerator(random: DiagnosticRandom): DiagnosticIdGenerator = RandomDiagnosticIdGenerator(random)

    @Provides
    @Singleton
    fun processExitSource(
        @ApplicationContext context: Context,
        idGenerator: DiagnosticIdGenerator,
        @DiagnosticIo ioDispatcher: CoroutineDispatcher,
    ): ProcessExitSource = AndroidProcessExitSource(context, idGenerator, ioDispatcher)

    @Provides
    @Singleton
    fun processSummaryPlatform(
        @ApplicationContext context: Context,
        idGenerator: DiagnosticIdGenerator,
    ): ProcessSummaryPlatform = AndroidProcessSummaryPlatform(context, idGenerator)

    @Provides
    @Singleton
    fun processSummaryStateMachine(platform: ProcessSummaryPlatform): ProcessSummaryStateMachine =
        ProcessSummaryStateMachine(ProcessSummaryEncoder(), platform)

    @Provides
    @Singleton
    fun mediaKeyCodec(): MediaKeyCodec = MediaKeyCodec()

    @Provides
    @Singleton
    fun encodedMirror(): DiagnosticEncodedMirror = BuildVariantDiagnosticMirror()
}
