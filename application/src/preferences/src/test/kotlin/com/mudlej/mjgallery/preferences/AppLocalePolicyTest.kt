package com.mudlej.mjgallery.preferences

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppLocalePolicyTest {
    @Test
    fun `cancellation before locale action admission performs no work`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(true, AppLocale.SYSTEM, events)
        val job = launch(start = CoroutineStart.LAZY) {
            persistAndApplyLocale(AppLocale.ARABIC, store, adapter)
        }

        job.cancel()
        job.start()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `platform locale authority begins exactly at api 33`() {
        assertFalse(createAppLocaleAdapter(apiLevel = 32).platformIsAuthoritative)
        assertTrue(createAppLocaleAdapter(apiLevel = 33).platformIsAuthoritative)
    }

    @Test
    fun `api 33 platform authority is persisted before shell becomes ready`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(
            platformIsAuthoritative = true,
            current = AppLocale.ARABIC,
            events = events,
        )

        val result = reconcileLocaleAtStartup(AppPreferences(locale = AppLocale.ENGLISH), store, adapter)

        assertEquals(
            LocaleStartupResult.Ready(AppPreferences(locale = AppLocale.ARABIC)),
            result,
        )
        assertEquals(listOf("persist:ARABIC"), events)
    }

    @Test
    fun `api 30 to 32 stored locale applies through AppCompat before shell exposure`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(
            platformIsAuthoritative = false,
            current = AppLocale.SYSTEM,
            events = events,
        )

        val result = reconcileLocaleAtStartup(AppPreferences(locale = AppLocale.ENGLISH), store, adapter)

        assertEquals(LocaleStartupResult.RecreationRequested, result)
        assertEquals(listOf("apply:ENGLISH"), events)
    }

    @Test
    fun `api 33 startup stays ready with the platform locale when its copy cannot be saved`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events, failLocaleWrite = true)
        val adapter = RecordingLocaleAdapter(true, AppLocale.ARABIC, events)

        val result = reconcileLocaleAtStartup(AppPreferences(locale = AppLocale.ENGLISH), store, adapter)

        assertEquals(LocaleStartupResult.Ready(AppPreferences(locale = AppLocale.ARABIC)), result)
        assertEquals(listOf("persist:ARABIC"), events)
    }

    @Test
    fun `api 30 to 32 stored locale already in effect is ready without another apply`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(false, AppLocale.ARABIC, events)

        val result = reconcileLocaleAtStartup(AppPreferences(locale = AppLocale.ARABIC), store, adapter)

        assertEquals(LocaleStartupResult.Ready(AppPreferences(locale = AppLocale.ARABIC)), result)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `user locale write completes before platform side effect`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(true, AppLocale.SYSTEM, events)

        val result = persistAndApplyLocale(AppLocale.ARABIC, store, adapter)

        assertTrue(result is Either.Right)
        assertEquals(listOf("persist:ARABIC", "apply:ARABIC"), events)
    }

    @Test
    fun `failed user locale write never invokes platform side effect`() = runBlocking {
        val events = mutableListOf<String>()
        val store = RecordingPreferenceStore(events, failLocaleWrite = true)
        val adapter = RecordingLocaleAdapter(true, AppLocale.SYSTEM, events)

        val result = persistAndApplyLocale(AppLocale.ENGLISH, store, adapter)

        assertTrue(result is Either.Left)
        assertEquals(listOf("persist:ENGLISH"), events)
    }

    @Test
    fun `cancellation after locale action admission cannot split persistence from platform effect`() = runBlocking {
        val events = mutableListOf<String>()
        val writeStarted = CompletableDeferred<Unit>()
        val allowWriteToReturn = CompletableDeferred<Unit>()
        val store = RecordingPreferenceStore(events) {
            writeStarted.complete(Unit)
            allowWriteToReturn.await()
        }
        val adapter = RecordingLocaleAdapter(true, AppLocale.SYSTEM, events)
        val job = launch {
            persistAndApplyLocale(AppLocale.ARABIC, store, adapter)
        }

        writeStarted.await()
        job.cancel()
        allowWriteToReturn.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf("persist:ARABIC", "apply:ARABIC"), events)
    }

    @Test
    fun `cancellation after successful locale write cannot skip admitted platform effect`() = runBlocking {
        val events = mutableListOf<String>()
        val applyStarted = CompletableDeferred<Unit>()
        val allowApplyToReturn = CompletableDeferred<Unit>()
        val store = RecordingPreferenceStore(events)
        val adapter = RecordingLocaleAdapter(true, AppLocale.SYSTEM, events) {
            applyStarted.complete(Unit)
            allowApplyToReturn.await()
        }
        val job = launch {
            persistAndApplyLocale(AppLocale.ARABIC, store, adapter)
        }

        applyStarted.await()
        job.cancel()
        allowApplyToReturn.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf("persist:ARABIC", "apply:ARABIC"), events)
    }

    private class RecordingLocaleAdapter(
        override val platformIsAuthoritative: Boolean,
        private val current: AppLocale,
        private val events: MutableList<String>,
        private val beforeApplyReturns: suspend () -> Unit = {},
    ) : AppLocaleAdapter {
        override suspend fun currentLocale(): AppLocale = current

        override suspend fun applyLocale(locale: AppLocale) {
            beforeApplyReturns()
            events += "apply:${locale.name}"
        }
    }

    private class RecordingPreferenceStore(
        private val events: MutableList<String>,
        private val failLocaleWrite: Boolean = false,
        private val beforeLocaleWriteReturns: suspend () -> Unit = {},
    ) : PreferenceStore {
        override val state: Flow<PreferenceLoadState> = flowOf(PreferenceLoadState.Ready(AppPreferences()))

        override suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit> {
            beforeLocaleWriteReturns()
            events += "persist:${locale.name}"
            return if (failLocaleWrite) failure().left() else Unit.right()
        }

        override suspend fun updateNavigation(
            selectedRoot: RootDestination,
            secondaryRoutes: List<SecondaryRouteDescriptor>,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updatePalette(palette: AppPalette): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateTimelineGridColumns(
            profile: TimelineGridProfile,
            choice: TimelineGridColumnChoice,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateMediaGridDensity(
            surface: MediaGridSurface,
            profile: TimelineGridProfile,
            density: MediaGridDensity,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateAlbumsLayout(
            layout: CollectionLayout,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateSort(
            surface: MediaSortSurface,
            field: com.mudlej.mjgallery.domain.media.MediaSortField,
            direction: com.mudlej.mjgallery.domain.media.TimelineDirection,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateFoldersLayout(
            layout: CollectionLayout,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateTrashSort(
            field: com.mudlej.mjgallery.domain.media.TrashSortField,
            direction: com.mudlej.mjgallery.domain.media.TimelineDirection,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateNavigationAnimations(
            enabled: Boolean,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateConfirmTrash(
            enabled: Boolean,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateShareChoice(
            choice: ShareChoice?,
        ): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateCleanSharedVideos(enabled: Boolean): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateToggle(toggle: AppToggle, enabled: Boolean): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun updateChoice(choice: AppChoice, value: Enum<*>): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun recordHideTipShown(): Either<PreferenceUpdateFailure, Unit> = error("Not used")

        override suspend fun disableHideTip(): Either<PreferenceUpdateFailure, Unit> = error("Not used")
    }

    private companion object {
        fun failure() = PreferenceUpdateFailure(
            code = PreferenceFailureCode.WRITE_REJECTED,
            diagnosticId = requireNotNull(DiagnosticId.create("locale-test").getOrNull()),
        )
    }
}
