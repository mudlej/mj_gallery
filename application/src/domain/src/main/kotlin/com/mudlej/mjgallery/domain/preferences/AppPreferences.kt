package com.mudlej.mjgallery.domain.preferences

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
enum class AppLocale {
    SYSTEM,
    ENGLISH,
    ARABIC,
}

@Serializable
enum class AppTheme {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
enum class AppPalette {
    DYNAMIC,
    VIOLET,
    INDIGO,
    BLUE,
    OCEAN,
    TEAL,
    FOREST,
    LIME,
    AMBER,
    ORANGE,
    RED,
    ROSE,
}


@Serializable
data class AppPreferences(
    val selectedRoot: RootDestination = RootDestination.TIMELINE,
    val locale: AppLocale = AppLocale.SYSTEM,
    val theme: AppTheme = AppTheme.SYSTEM,
    val palette: AppPalette = AppPalette.DYNAMIC,
    val secondaryRoutes: List<SecondaryRouteDescriptor> = emptyList(),
)

sealed interface PreferenceLoadState {
    data object Loading : PreferenceLoadState
    data class Ready(val preferences: AppPreferences) : PreferenceLoadState
    data class Failed(val failure: PreferenceReadFailure) : PreferenceLoadState
}

enum class PreferenceFailureCode {
    STORAGE_UNAVAILABLE,
    MALFORMED_STORED_VALUE,
    WRITE_REJECTED,
}

data class PreferenceReadFailure(
    val code: PreferenceFailureCode,
    val diagnosticId: DiagnosticId,
)

data class PreferenceUpdateFailure(
    val code: PreferenceFailureCode,
    val diagnosticId: DiagnosticId,
)

interface PreferenceStore {
    val state: Flow<PreferenceLoadState>

    suspend fun updateNavigation(
        selectedRoot: RootDestination,
        secondaryRoutes: List<SecondaryRouteDescriptor>,
    ): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit>

    suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit>

    suspend fun updatePalette(palette: AppPalette): Either<PreferenceUpdateFailure, Unit>
}
