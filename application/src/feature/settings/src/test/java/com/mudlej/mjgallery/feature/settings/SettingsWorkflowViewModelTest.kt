package com.mudlej.mjgallery.feature.settings

import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.diagnostics.DiagnosticCapability
import com.mudlej.mjgallery.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.diagnostics.DiagnosticExportRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticStoreFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.DoubleTapZoom
import com.mudlej.mjgallery.preferences.GridSetting
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsWorkflowViewModelTest {
    @JvmField
    @RegisterExtension
    val main = MainDispatcherExtension()

    @Test
    fun `hub query is owned by saved state and Back clears it before navigation`() {
        val handle = SavedStateHandle()
        val model = SettingsHubViewModel(handle)
        var backCalls = 0
        model.updateQuery("theme")

        val recreated = SettingsHubViewModel(handle)
        assertEquals("theme", recreated.query.value)
        recreated.requestBack { backCalls += 1 }
        assertEquals("", recreated.query.value)
        assertEquals(0, backCalls)
        recreated.requestBack { backCalls += 1 }
        assertEquals(1, backCalls)
    }

    @Test
    fun `appearance admits one write and retries the same typed failed action`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakePreferenceStore()
            val firstWrite = CompletableDeferred<Either<PreferenceUpdateFailure, Unit>>()
            store.nextWrite = firstWrite
            val model = SettingsPageViewModel(store, FakeLocaleAdapter())
            runCurrent()

            model.selectTheme(AppTheme.DARK)
            model.selectPalette(AppPalette.ROSE)
            runCurrent()
            assertEquals(listOf("theme:DARK"), store.calls)
            assertTrue(model.state.value.updating)

            firstWrite.complete(preferenceFailure("theme-failed").left())
            runCurrent()
            assertEquals("theme-failed", model.state.value.updateFailure?.diagnosticId?.value)

            store.nextWrite = CompletableDeferred(Unit.right())
            model.retry()
            runCurrent()
            assertEquals(listOf("theme:DARK", "theme:DARK"), store.calls)
            assertFalse(model.state.value.updating)
        }

    @Test
    fun `a read failure and its recovery clear an old write failure and retry action`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakePreferenceStore()
            val model = SettingsPageViewModel(store, FakeLocaleAdapter())
            runCurrent()

            store.nextWrite = CompletableDeferred(preferenceFailure("write-failed").left())
            model.selectTheme(AppTheme.DARK)
            runCurrent()
            assertEquals("write-failed", model.state.value.updateFailure?.diagnosticId?.value)
            assertEquals(listOf("theme:DARK"), store.calls)

            store.emit(
                PreferenceLoadState.Failed(
                    com.mudlej.mjgallery.preferences.PreferenceReadFailure(
                        com.mudlej.mjgallery.preferences.PreferenceFailureCode.STORAGE_UNAVAILABLE,
                        diagnosticId("read-failed"),
                    ),
                ),
            )
            runCurrent()
            assertEquals(null, model.state.value.updateFailure)
            assertTrue(model.state.value.readFailure != null)

            store.emit(PreferenceLoadState.Ready(AppPreferences(theme = AppTheme.LIGHT)))
            runCurrent()
            assertEquals(null, model.state.value.readFailure)
            assertEquals(null, model.state.value.updateFailure)

            store.nextWrite = CompletableDeferred(preferenceFailure("write-failed-again").left())
            model.selectPalette(AppPalette.ROSE)
            runCurrent()
            assertEquals("write-failed-again", model.state.value.updateFailure?.diagnosticId?.value)

            store.emit(PreferenceLoadState.Ready(AppPreferences(palette = AppPalette.BLUE)))
            runCurrent()
            assertEquals(null, model.state.value.updateFailure)
            model.retry()
            runCurrent()
            assertEquals(listOf("theme:DARK", "palette:ROSE"), store.calls)
        }

    @Test
    fun `the trash confirmation switch writes its own preference`() = runTest(main.dispatcher.scheduler) {
        val store = FakePreferenceStore()
        val model = SettingsPageViewModel(store, FakeLocaleAdapter())
        runCurrent()

        model.setConfirmTrash(false)
        runCurrent()
        model.setConfirmTrash(true)
        runCurrent()

        assertEquals(listOf("confirm-trash:false", "confirm-trash:true"), store.calls)
    }

    @Test
    fun `the double-tap dialog saves its style and zoom level together`() = runTest(main.dispatcher.scheduler) {
        val store = FakePreferenceStore()
        val model = SettingsPageViewModel(store, FakeLocaleAdapter())
        runCurrent()

        model.setDoubleTap(true, DoubleTapZoom.X2)
        runCurrent()

        assertEquals(listOf("toggle:DOUBLE_TAP_STEPS:true", "choice:DOUBLE_TAP_ZOOM:X2"), store.calls)
        assertFalse(model.state.value.updating)
    }

    @Test
    fun `the video metadata switch writes its own preference`() = runTest(main.dispatcher.scheduler) {
        val store = FakePreferenceStore()
        val model = SettingsPageViewModel(store, FakeLocaleAdapter())
        runCurrent()

        model.setCleanSharedVideos(true)
        runCurrent()
        model.setCleanSharedVideos(false)
        runCurrent()

        assertEquals(listOf("clean-videos:true", "clean-videos:false"), store.calls)
    }

    @Test
    fun `turning on ask how to share clears a remembered choice and cannot turn it off`() = runTest(main.dispatcher.scheduler) {
        val store = FakePreferenceStore()
        val model = SettingsPageViewModel(store, FakeLocaleAdapter())
        runCurrent()

        model.setAskHowToShare(true)
        model.setAskHowToShare(false)
        runCurrent()
        assertEquals(emptyList<String>(), store.calls)

        store.emit(PreferenceLoadState.Ready(AppPreferences(shareChoice = com.mudlej.mjgallery.preferences.ShareChoice.ORIGINAL)))
        runCurrent()
        model.setAskHowToShare(false)
        runCurrent()
        model.setAskHowToShare(true)
        runCurrent()

        assertEquals(listOf("share-choice:null"), store.calls)
    }

    @Test
    fun `feature locale action persists before applying locale`() = runTest(main.dispatcher.scheduler) {
        val effects = mutableListOf<String>()
        val store = FakePreferenceStore(effects)
        val adapter = FakeLocaleAdapter(effects)
        val model = SettingsPageViewModel(store, adapter)
        runCurrent()

        model.selectLocale(AppLocale.ARABIC)
        runCurrent()

        assertEquals(listOf("write:ARABIC", "apply:ARABIC"), effects)
    }

    @Test
    fun `appearance routes media density choices to their independent surface and width profile`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakePreferenceStore()
            val model = SettingsPageViewModel(store, FakeLocaleAdapter())
            runCurrent()

            model.setGrid(GridSetting(MediaGridSurface.ALBUM_CONTENT, 3, 9))
            runCurrent()
            model.setGrid(GridSetting(MediaGridSurface.ALBUMS, null, 4, CollectionLayout.LIST))
            runCurrent()

            assertEquals(listOf(
                "grid:GridSetting(surface=ALBUM_CONTENT, compact=3, expanded=9, layout=null)",
                "grid:GridSetting(surface=ALBUMS, compact=null, expanded=4, layout=LIST)",
            ), store.calls)
        }

    @Test
    fun `appearance never exposes defaults as current after a preference read failure`() =
        runTest(main.dispatcher.scheduler) {
            var collections = 0
            val store = FakePreferenceStore(
                stateSource = {
                    flow {
                        collections += 1
                        emit(
                            if (collections == 1) {
                                PreferenceLoadState.Failed(
                                    com.mudlej.mjgallery.preferences.PreferenceReadFailure(
                                        com.mudlej.mjgallery.preferences.PreferenceFailureCode.STORAGE_UNAVAILABLE,
                                        diagnosticId("read-failed"),
                                    ),
                                )
                            } else {
                                PreferenceLoadState.Ready(AppPreferences(theme = AppTheme.LIGHT))
                            },
                        )
                    }
                },
            )
            val model = SettingsPageViewModel(store, FakeLocaleAdapter())
            runCurrent()

            assertEquals(null, model.state.value.preferences)
            model.selectTheme(AppTheme.DARK)
            assertTrue(store.calls.isEmpty())

            model.retry()
            runCurrent()
            assertEquals(2, collections)
            assertEquals(AppTheme.LIGHT, model.state.value.preferences?.theme)
        }

    @Test
    fun `license list and exact details expose typed retry without duplicate in-flight reads`() =
        runTest(main.dispatcher.scheduler) {
            val reader = FakeLicenseReader()
            reader.results += LicenseInventoryFailure.UNAVAILABLE.left()
            reader.results += listOf(license("a.group:first:1"), license("b.group:second:2")).right()
            val list = LicensesViewModel(reader)
            runCurrent()
            assertEquals(LicensesContent.Error, list.content.value)

            list.retry()
            list.retry()
            runCurrent()
            val ready = assertInstanceOf(LicensesContent.Ready::class.java, list.content.value)
            assertEquals(listOf("a.group", "b.group"), ready.projects.map { it.stableId })
            assertEquals(2, reader.calls)

            val details = LicenseDetailsViewModel(reader)
            reader.results += LicenseInventoryFailure.UNAVAILABLE.left()
            details.show("b.group")
            details.show("a.group")
            runCurrent()
            assertEquals(LicenseDetailsContent.Error, details.content.value)
            details.show("b.group")
            assertEquals(3, reader.calls, "route recreation must not retry failed I/O")

            reader.results += listOf(license("a.group:first:1"), license("b.group:second:2")).right()
            details.retry()
            runCurrent()
            val detail = assertInstanceOf(LicenseDetailsContent.Ready::class.java, details.content.value)
            assertEquals("b.group", detail.project.stableId)

            details.sourceOpenFailed(LicenseSourceFailure.NO_HANDLER)
            val sourceFailed = assertInstanceOf(
                LicenseDetailsContent.Ready::class.java,
                details.content.value,
            )
            assertEquals(LicenseSourceFailure.NO_HANDLER, sourceFailed.sourceFailure)
            details.sourceOpened()
            val sourceCleared = assertInstanceOf(
                LicenseDetailsContent.Ready::class.java,
                details.content.value,
            )
            assertEquals(null, sourceCleared.sourceFailure)
        }

    @Test
    fun `unavailable diagnostics store renders an error instead of ready with zeros`() {
        val ready = DiagnosticsContent.Ready(
            health = DiagnosticHealth.HEALTHY,
            retainedPeriod = "none",
            retainedSize = "0 B",
            eventCounts = emptyList(),
            lastExitCategory = null,
            clearEnabled = true,
            exportEnabled = true,
        )
        assertEquals(
            DiagnosticsContent.Error("store unavailable"),
            diagnosticsContent(
                loading = false,
                summary = DiagnosticSummary.EMPTY.copy(
                    health = com.mudlej.mjgallery.diagnostics.DiagnosticHealth.UNAVAILABLE,
                ),
                unavailableMessage = "store unavailable",
                ready = ready,
            ),
        )
        assertEquals(
            ready,
            diagnosticsContent(
                loading = false,
                summary = DiagnosticSummary.EMPTY,
                unavailableMessage = "store unavailable",
                ready = ready,
            ),
        )
        assertEquals(
            DiagnosticsContent.Loading,
            diagnosticsContent(
                loading = true,
                summary = DiagnosticSummary.EMPTY,
                unavailableMessage = "store unavailable",
                ready = null,
            ),
        )
    }

    @Test
    fun `diagnostics refreshes explicitly and Clear has one admitted typed failure`() =
        runTest(main.dispatcher.scheduler) {
            val diagnostics = FakeDiagnostics()
            val model = DiagnosticsViewModel(diagnostics)
            runCurrent()
            assertEquals(1, diagnostics.refreshCalls)
            assertFalse(model.state.value.loading)

            val clear = CompletableDeferred<Either<DiagnosticStoreFailure, Unit>>()
            diagnostics.nextClear = clear
            model.clear()
            model.clear()
            runCurrent()
            assertEquals(1, diagnostics.clearCalls)
            assertTrue(model.state.value.actionInProgress)

            clear.complete(storeFailure("clear-failed").left())
            runCurrent()
            assertEquals("clear-failed", model.state.value.failure?.diagnosticId?.value)

            model.retry()
            runCurrent()
            assertEquals(2, diagnostics.refreshCalls)
            assertEquals(null, model.state.value.failure)
        }

    private class FakePreferenceStore(
        private val effects: MutableList<String>? = null,
        private val stateSource: (() -> Flow<PreferenceLoadState>)? = null,
    ) : PreferenceStore {
        private val mutablePreferences = MutableStateFlow<PreferenceLoadState>(
            PreferenceLoadState.Ready(AppPreferences()),
        )
        override val state: Flow<PreferenceLoadState>
            get() = stateSource?.invoke() ?: mutablePreferences
        val calls = mutableListOf<String>()
        var nextWrite = CompletableDeferred<Either<PreferenceUpdateFailure, Unit>>(Unit.right())

        fun emit(state: PreferenceLoadState) {
            mutablePreferences.value = state
        }

        override suspend fun updateNavigation(
            selectedRoot: RootDestination,
            secondaryRoutes: List<SecondaryRouteDescriptor>,
        ): Either<PreferenceUpdateFailure, Unit> = Unit.right()

        override suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit> {
            effects?.add("write:$locale")
            return nextWrite.await()
        }

        override suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit> {
            calls += "theme:$theme"
            return nextWrite.await()
        }

        override suspend fun updatePalette(palette: AppPalette): Either<PreferenceUpdateFailure, Unit> {
            calls += "palette:$palette"
            return nextWrite.await()
        }

        override suspend fun updateTimelineGridColumns(
            profile: TimelineGridProfile,
            choice: TimelineGridColumnChoice,
        ): Either<PreferenceUpdateFailure, Unit> {
            calls += "timeline-grid:$profile:$choice"
            return nextWrite.await()
        }

        override suspend fun updateMediaGridDensity(
            surface: MediaGridSurface,
            profile: TimelineGridProfile,
            density: MediaGridDensity,
        ): Either<PreferenceUpdateFailure, Unit> {
            calls += "media-grid:$surface:$profile:$density"
            return nextWrite.await()
        }

        override suspend fun updateAlbumsLayout(
            layout: CollectionLayout,
        ): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun updateGrid(grid: GridSetting): Either<PreferenceUpdateFailure, Unit> {
            calls += "grid:$grid"
            return nextWrite.await()
        }

        override suspend fun updateFoldersLayout(
            layout: CollectionLayout,
        ): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun updateSort(
            surface: com.mudlej.mjgallery.preferences.MediaSortSurface,
            field: com.mudlej.mjgallery.domain.media.MediaSortField,
            direction: com.mudlej.mjgallery.domain.media.TimelineDirection,
        ): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun updateTrashSort(
            field: com.mudlej.mjgallery.domain.media.TrashSortField,
            direction: com.mudlej.mjgallery.domain.media.TimelineDirection,
        ): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun updateNavigationAnimations(
            enabled: Boolean,
        ): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun updateConfirmTrash(
            enabled: Boolean,
        ): Either<PreferenceUpdateFailure, Unit> {
            calls += "confirm-trash:$enabled"
            return nextWrite.await()
        }

        override suspend fun updateShareChoice(
            choice: com.mudlej.mjgallery.preferences.ShareChoice?,
        ): Either<PreferenceUpdateFailure, Unit> {
            calls += "share-choice:$choice"
            return nextWrite.await()
        }

        override suspend fun updateCleanSharedVideos(enabled: Boolean): Either<PreferenceUpdateFailure, Unit> {
            calls += "clean-videos:$enabled"
            return nextWrite.await()
        }

        override suspend fun updateToggle(toggle: AppToggle, enabled: Boolean): Either<PreferenceUpdateFailure, Unit> {
            calls += "toggle:${toggle.name}:$enabled"
            return nextWrite.await()
        }

        override suspend fun updateChoice(choice: AppChoice, value: Enum<*>): Either<PreferenceUpdateFailure, Unit> {
            calls += "choice:${choice.name}:${value.name}"
            return nextWrite.await()
        }

        override suspend fun recordHideTipShown(): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()

        override suspend fun disableHideTip(): Either<PreferenceUpdateFailure, Unit> = nextWrite.await()
    }

    private class FakeLocaleAdapter(
        private val effects: MutableList<String>? = null,
    ) : AppLocaleAdapter {
        override val platformIsAuthoritative = true
        override suspend fun currentLocale() = AppLocale.SYSTEM
        override suspend fun applyLocale(locale: AppLocale) {
            effects?.add("apply:$locale")
        }
    }

    private class FakeLicenseReader : LicenseInventoryReader {
        val results = ArrayDeque<Either<LicenseInventoryFailure, List<LicenseEntry>>>()
        var calls = 0
        override suspend fun load(): Either<LicenseInventoryFailure, List<LicenseEntry>> {
            calls += 1
            return results.removeFirst()
        }
    }

    private inner class FakeDiagnostics : DiagnosticCapability {
        override val summary: StateFlow<DiagnosticSummary> = MutableStateFlow(DiagnosticSummary.EMPTY)
        var refreshCalls = 0
        var clearCalls = 0
        var nextClear = CompletableDeferred<Either<DiagnosticStoreFailure, Unit>>(Unit.right())

        override fun record(event: com.mudlej.mjgallery.diagnostics.DiagnosticEvent) = Unit
        override suspend fun refresh() {
            refreshCalls += 1
        }
        override suspend fun clear(): Either<DiagnosticStoreFailure, Unit> {
            clearCalls += 1
            return nextClear.await()
        }
        override fun prepareExport() = object : DiagnosticExportRequest {}
        override suspend fun createExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, DiagnosticExport> = error("Not used")
        override suspend fun discardExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, Unit> = error("Not used")
    }

    private fun license(id: String) = LicenseEntry(
        stableId = id,
        componentName = id.substringBeforeLast(':'),
        exactVersionOrRevision = id.substringAfterLast(':'),
        copyrightNotice = "Copyright",
        licenseName = "Apache-2.0",
        sourceUrl = "https://example.invalid",
        licenseText = "License text",
    )

    private fun diagnosticId(value: String) = DiagnosticId.create(value).getOrNull()!!
    private fun preferenceFailure(value: String) = PreferenceUpdateFailure(
        com.mudlej.mjgallery.preferences.PreferenceFailureCode.WRITE_REJECTED,
        diagnosticId(value),
    )
    private fun storeFailure(value: String) = DiagnosticStoreFailure.Storage(
        diagnosticId(value),
        DiagnosticStoreFailureCode.WRITE_FAILED,
    )
    private fun exportHandle(value: String) = DiagnosticExportHandle.create(value).getOrNull()!!
}
