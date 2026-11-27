package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import arrow.core.Either
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsPage
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppLocaleAdapter
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceReadFailure
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.preferences.persistAndApplyLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface SettingsPageAction {
    data class Locale(val value: AppLocale) : SettingsPageAction
    data class Theme(val value: AppTheme) : SettingsPageAction
    data class Palette(val value: AppPalette) : SettingsPageAction
    data class TimelineGrid(
        val profile: TimelineGridProfile,
        val value: TimelineGridColumnChoice,
    ) : SettingsPageAction
    data class MediaGrid(
        val surface: MediaGridSurface,
        val profile: TimelineGridProfile,
        val value: MediaGridDensity,
    ) : SettingsPageAction
    data class NavigationAnimations(val enabled: Boolean) : SettingsPageAction
    data class ConfirmTrash(val enabled: Boolean) : SettingsPageAction
    data object AskHowToShare : SettingsPageAction
    data class CleanSharedVideos(val enabled: Boolean) : SettingsPageAction
    data class AlbumsLayout(val value: CollectionLayout) : SettingsPageAction
    data class Toggle(val toggle: AppToggle, val enabled: Boolean) : SettingsPageAction
    data class Choice(val choice: AppChoice, val value: Enum<*>) : SettingsPageAction
}

internal data class SettingsPageWorkflowState(
    val preferences: AppPreferences? = null,
    val loading: Boolean = true,
    val updating: Boolean = false,
    val readFailure: PreferenceReadFailure? = null,
    val updateFailure: PreferenceUpdateFailure? = null,
)

@HiltViewModel
internal class SettingsPageViewModel @Inject constructor(
    private val store: PreferenceStore,
    private val localeAdapter: AppLocaleAdapter,
) : ViewModel() {
    private val mutableState = MutableStateFlow(SettingsPageWorkflowState())
    val state: StateFlow<SettingsPageWorkflowState> = mutableState.asStateFlow()
    private var preferenceJob: Job? = null
    private var updateJob: Job? = null
    private var lastAction: SettingsPageAction? = null

    init {
        observePreferences()
    }

    private fun observePreferences() {
        preferenceJob?.cancel()
        mutableState.update { it.copy(loading = true, readFailure = null) }
        preferenceJob = viewModelScope.launch {
            store.state.collect { loaded ->
                mutableState.update { current ->
                    when (loaded) {
                        PreferenceLoadState.Loading -> current
                        is PreferenceLoadState.Ready -> current.copy(
                            preferences = loaded.preferences,
                            loading = false,
                            readFailure = null,
                        )
                        is PreferenceLoadState.Failed -> current.copy(
                            preferences = null,
                            loading = false,
                            readFailure = loaded.failure,
                        )
                    }
                }
            }
        }
    }

    fun selectLocale(value: AppLocale) = admit(SettingsPageAction.Locale(value))

    fun selectTheme(value: AppTheme) = admit(SettingsPageAction.Theme(value))

    fun selectPalette(value: AppPalette) = admit(SettingsPageAction.Palette(value))

    fun selectGrid(profile: TimelineGridProfile, value: TimelineGridColumnChoice) =
        admit(SettingsPageAction.TimelineGrid(profile, value))

    fun selectMediaGrid(
        surface: MediaGridSurface,
        profile: TimelineGridProfile,
        value: MediaGridDensity,
    ) = admit(SettingsPageAction.MediaGrid(surface, profile, value))

    fun setNavigationAnimations(enabled: Boolean) = admit(SettingsPageAction.NavigationAnimations(enabled))

    fun setConfirmTrash(enabled: Boolean) = admit(SettingsPageAction.ConfirmTrash(enabled))

    fun setCleanSharedVideos(enabled: Boolean) = admit(SettingsPageAction.CleanSharedVideos(enabled))

    fun selectAlbumsLayout(value: CollectionLayout) = admit(SettingsPageAction.AlbumsLayout(value))

    fun setToggle(toggle: AppToggle, enabled: Boolean) = admit(SettingsPageAction.Toggle(toggle, enabled))

    fun selectChoice(choice: AppChoice, value: Enum<*>) = admit(SettingsPageAction.Choice(choice, value))

    fun setAskHowToShare(enabled: Boolean) {
        if (enabled && mutableState.value.preferences?.shareChoice != null) admit(SettingsPageAction.AskHowToShare)
    }

    fun retry() {
        if (mutableState.value.readFailure != null) {
            observePreferences()
            return
        }
        val action = lastAction ?: return
        admit(action)
    }

    private fun admit(action: SettingsPageAction) {
        if (
            mutableState.value.preferences == null ||
            updateJob?.isActive == true ||
            mutableState.value.updating
        ) return
        lastAction = action
        mutableState.update { it.copy(updating = true, updateFailure = null) }
        updateJob = viewModelScope.launch {
            val result = when (action) {
                is SettingsPageAction.Locale -> persistAndApplyLocale(action.value, store, localeAdapter)
                is SettingsPageAction.Theme -> store.updateTheme(action.value)
                is SettingsPageAction.Palette -> store.updatePalette(action.value)
                is SettingsPageAction.TimelineGrid -> store.updateTimelineGridColumns(action.profile, action.value)
                is SettingsPageAction.MediaGrid -> store.updateMediaGridDensity(action.surface, action.profile, action.value)
                is SettingsPageAction.NavigationAnimations -> store.updateNavigationAnimations(action.enabled)
                is SettingsPageAction.ConfirmTrash -> store.updateConfirmTrash(action.enabled)
                SettingsPageAction.AskHowToShare -> store.updateShareChoice(null)
                is SettingsPageAction.CleanSharedVideos -> store.updateCleanSharedVideos(action.enabled)
                is SettingsPageAction.AlbumsLayout -> store.updateAlbumsLayout(action.value)
                is SettingsPageAction.Toggle -> store.updateToggle(action.toggle, action.enabled)
                is SettingsPageAction.Choice -> store.updateChoice(action.choice, action.value)
            }
            mutableState.update {
                it.copy(
                    updating = false,
                    updateFailure = when (result) {
                        is Either.Left -> result.value
                        is Either.Right -> null
                    },
                )
            }
        }
    }
}

@Composable
fun SettingsPageRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    page: SettingsPage,
    target: SettingTarget?,
    onBack: () -> Unit,
) {
    val model: SettingsPageViewModel = viewModel(factory = hiltViewModelFactory)
    val workflow by model.state.collectAsStateWithLifecycle()
    val preferences = workflow.preferences
    if (preferences == null) {
        Column(modifier = androidx.compose.ui.Modifier.fillMaxSize()) {
            SettingsHeader(
                title = stringResource(SettingsCatalog.page(page).titleResource),
                onBack = onBack,
            )
            if (workflow.loading) {
                MjLoadingState(
                    status = stringResource(R.string.settings_loading_preferences),
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                )
            } else {
                MjErrorState(
                    message = stringResource(
                        R.string.settings_preference_load_failed,
                        BidiFormatter.getInstance().unicodeWrap(
                            requireNotNull(workflow.readFailure).diagnosticId.value,
                        ),
                    ),
                    onRetry = model::retry,
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                )
            }
        }
        return
    }
    val failureId = workflow.updateFailure?.diagnosticId
    SettingsPageScreen(
        state = SettingsPageState(
            page = page,
            target = target,
            locale = preferences.locale,
            theme = preferences.theme,
            palette = preferences.palette,
            compactTimelineGridColumns = preferences.compactTimelineGridColumns,
            expandedTimelineGridColumns = preferences.expandedTimelineGridColumns,
            albumContentGridDensity = preferences.albumContentGridDensity,
            expandedAlbumContentGridDensity = preferences.expandedAlbumContentGridDensity,
            folderMediaGridDensity = preferences.folderMediaGridDensity,
            expandedFolderMediaGridDensity = preferences.expandedFolderMediaGridDensity,
            navigationAnimations = preferences.navigationAnimations,
            confirmTrash = preferences.confirmTrash,
            askHowToShare = preferences.shareChoice == null,
            cleanSharedVideos = preferences.cleanSharedVideos,
            albumsLayout = preferences.albumsLayout,
            albumsGridDensity = preferences.albumsGridDensity,
            expandedAlbumsGridDensity = preferences.expandedAlbumsGridDensity,
            toggles = AppToggle.entries.associateWith(preferences::isOn),
            choices = AppChoice.entries.associateWith(preferences::choice),
            loading = workflow.loading,
            updateInProgress = workflow.updating,
            failureMessage = failureId?.let {
                stringResource(
                    R.string.settings_preference_update_failed,
                    BidiFormatter.getInstance().unicodeWrap(it.value),
                )
            },
        ),
        callbacks = SettingsPageCallbacks(
            onBack = onBack,
            onSelectLocale = model::selectLocale,
            onSelectTheme = model::selectTheme,
            onSelectPalette = model::selectPalette,
            onSelectTimelineGridColumns = model::selectGrid,
            onSelectMediaGridDensity = model::selectMediaGrid,
            onSetNavigationAnimations = model::setNavigationAnimations,
            onSetConfirmTrash = model::setConfirmTrash,
            onSetAskHowToShare = model::setAskHowToShare,
            onSetCleanSharedVideos = model::setCleanSharedVideos,
            onSelectAlbumsLayout = model::selectAlbumsLayout,
            onSetToggle = model::setToggle,
            onSelectChoice = model::selectChoice,
            onRetry = model::retry,
        ),
    )
}
