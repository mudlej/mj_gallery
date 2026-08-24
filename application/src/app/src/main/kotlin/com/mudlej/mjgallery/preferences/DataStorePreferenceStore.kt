package com.mudlej.mjgallery.preferences

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.di.ApplicationScope
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticIdGenerator
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.isValidSecondaryRouteStack
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.PreferenceFailureCode
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.PreferenceReadFailure
import com.mudlej.mjgallery.domain.preferences.PreferenceStore
import com.mudlej.mjgallery.domain.preferences.PreferenceUpdateFailure
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val STORE_FILE_NAME = "mj_gallery_preferences"

internal object AppearancePreferenceMigration : DataMigration<Preferences> {
    private val palette = stringPreferencesKey("palette")
    private val pinnedPaletteSeed = longPreferencesKey("pinned_palette_seed")
    private val effect = stringPreferencesKey("effect")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[palette] == "PINNED" ||
            currentData[pinnedPaletteSeed] != null ||
            currentData[effect] != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val migrated = currentData.toMutablePreferences()
        if (currentData[palette] == "PINNED") {
            migrated[palette] = when (currentData[pinnedPaletteSeed]) {
                0xff6750a4L -> AppPalette.VIOLET
                0xff006874L -> AppPalette.OCEAN
                0xff386a20L -> AppPalette.FOREST
                0xff984061L -> AppPalette.ROSE
                else -> AppPalette.VIOLET
            }.name
        }
        migrated.remove(pinnedPaletteSeed)
        migrated.remove(effect)
        return migrated.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceIo

@Singleton
class DataStorePreferenceStore @Inject constructor(
    @ApplicationContext context: Context,
    @ApplicationScope applicationScope: CoroutineScope,
    @PreferenceIo private val ioDispatcher: CoroutineDispatcher,
    private val diagnosticIdGenerator: DiagnosticIdGenerator,
) : PreferenceStore {
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        migrations = listOf(AppearancePreferenceMigration),
        scope = applicationScope,
        produceFile = { context.preferencesDataStoreFile(STORE_FILE_NAME) },
    )

    override val state: Flow<PreferenceLoadState> = dataStore.data
        .map(::decodeLoadState)
        .catch { failure ->
            when (failure) {
                is CancellationException -> throw failure
                is IOException, is SecurityException -> emit(readFailure(PreferenceFailureCode.STORAGE_UNAVAILABLE))
                else -> throw failure
            }
        }
        .onStart { emit(PreferenceLoadState.Loading) }
        .flowOn(ioDispatcher)

    override suspend fun updateNavigation(
        selectedRoot: RootDestination,
        secondaryRoutes: List<SecondaryRouteDescriptor>,
    ): Either<PreferenceUpdateFailure, Unit> {
        if (!secondaryRoutes.isValidSecondaryRouteStack()) {
            return PreferenceUpdateFailure(
                code = PreferenceFailureCode.WRITE_REJECTED,
                diagnosticId = diagnosticIdGenerator.nextId(),
            ).left()
        }
        return update {
            it[Keys.selectedRoot] = selectedRoot.name
            it[Keys.secondaryRoutes] = Json.encodeToString(secondaryRoutes)
        }
    }


    override suspend fun updateLocale(locale: AppLocale): Either<PreferenceUpdateFailure, Unit> =
        update { it[Keys.locale] = locale.name }

    override suspend fun updateTheme(theme: AppTheme): Either<PreferenceUpdateFailure, Unit> =
        update { it[Keys.theme] = theme.name }

    override suspend fun updatePalette(
        palette: AppPalette,
    ): Either<PreferenceUpdateFailure, Unit> = update {
        it[Keys.palette] = palette.name
    }

    private suspend fun update(
        mutate: (MutablePreferences) -> Unit,
    ): Either<PreferenceUpdateFailure, Unit> = withContext(ioDispatcher) {
        try {
            dataStore.edit { stored ->
                if (decode(stored) == null) throw MalformedStoredPreferences()
                mutate(stored)
            }
            Unit.right()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: MalformedStoredPreferences) {
            PreferenceUpdateFailure(
                code = PreferenceFailureCode.MALFORMED_STORED_VALUE,
                diagnosticId = diagnosticIdGenerator.nextId(),
            ).left()
        } catch (_: IOException) {
            writeFailure().left()
        } catch (_: SecurityException) {
            writeFailure().left()
        }
    }

    private fun decodeLoadState(stored: Preferences): PreferenceLoadState =
        decode(stored)?.let(PreferenceLoadState::Ready)
            ?: readFailure(PreferenceFailureCode.MALFORMED_STORED_VALUE)

    private fun decode(stored: Preferences): AppPreferences? {
        val root = stored.enumValue(Keys.selectedRoot, RootDestination.TIMELINE) ?: return null
        val secondaryRoutes = stored.secondaryRoutes() ?: return null
        val locale = stored.enumValue(Keys.locale, AppLocale.SYSTEM) ?: return null
        val theme = stored.enumValue(Keys.theme, AppTheme.SYSTEM) ?: return null
        val palette = stored.enumValue(Keys.palette, AppPalette.DYNAMIC) ?: return null
        return AppPreferences(
            selectedRoot = root,
            locale = locale,
            theme = theme,
            palette = palette,
            secondaryRoutes = secondaryRoutes,
        )
    }

    private fun Preferences.secondaryRoutes(): List<SecondaryRouteDescriptor>? {
        val encoded = this[Keys.secondaryRoutes] ?: return emptyList()
        return try {
            Json.decodeFromString<List<SecondaryRouteDescriptor>>(encoded)
                .takeIf { it.isValidSecondaryRouteStack() }
        } catch (_: SerializationException) {
            null
        }
    }

    private inline fun <reified T : Enum<T>> Preferences.enumValue(
        key: Preferences.Key<String>,
        default: T,
    ): T? {
        val value = this[key] ?: return default
        return enumValues<T>().firstOrNull { it.name == value }
    }

    private fun readFailure(code: PreferenceFailureCode): PreferenceLoadState.Failed =
        PreferenceLoadState.Failed(PreferenceReadFailure(code, diagnosticIdGenerator.nextId()))

    private fun writeFailure(): PreferenceUpdateFailure = PreferenceUpdateFailure(
        code = PreferenceFailureCode.WRITE_REJECTED,
        diagnosticId = diagnosticIdGenerator.nextId(),
    )

    private object Keys {
        val selectedRoot = stringPreferencesKey("selected_root")
        val secondaryRoutes = stringPreferencesKey("secondary_routes")
        val locale = stringPreferencesKey("locale")
        val theme = stringPreferencesKey("theme")
        val palette = stringPreferencesKey("palette")
    }

    private class MalformedStoredPreferences : IOException()
}


@Module
@InstallIn(SingletonComponent::class)
abstract class PreferenceBindings {
    @Binds
    @Singleton
    abstract fun bindPreferenceStore(store: DataStorePreferenceStore): PreferenceStore
}

@Module
@InstallIn(SingletonComponent::class)
object PreferenceModule {
    @Provides
    @PreferenceIo
    fun preferenceIoDispatcher(): CoroutineDispatcher = Dispatchers.IO
}
