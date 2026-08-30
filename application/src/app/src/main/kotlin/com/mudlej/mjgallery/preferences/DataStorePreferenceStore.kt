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
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.io.File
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val STORE_FILE_NAME = "mj_gallery_preferences"

internal fun createPreferenceDataStore(
    scope: CoroutineScope,
    produceFile: () -> File,
): DataStore<Preferences> = PreferenceDataStoreFactory.create(
    migrations = listOf(AppearancePreferenceMigration, SettingsNavigationMigration),
    scope = scope,
    produceFile = produceFile,
)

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

internal object SettingsNavigationMigration : DataMigration<Preferences> {
    private val secondaryRoutes = stringPreferencesKey("secondary_routes")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[secondaryRoutes]?.let(::migrateSettingsRoutes) != null

    override suspend fun migrate(currentData: Preferences): Preferences {
        val encoded = currentData[secondaryRoutes] ?: return currentData
        val migratedRoutes = migrateSettingsRoutes(encoded) ?: return currentData
        return currentData.toMutablePreferences().apply {
            this[secondaryRoutes] = migratedRoutes
        }.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

internal fun migrateSettingsRoutes(encoded: String): String? {
    val routes = try {
        Json.parseToJsonElement(encoded) as? JsonArray
    } catch (_: SerializationException) {
        null
    } ?: return null
    val settings = routes.firstOrNull() as? JsonObject ?: return null
    if ((settings["type"] as? JsonPrimitive)?.content != "settings") return null
    val hub = JsonObject(mapOf("type" to JsonPrimitive("settings")))
    val legacySection = settings["section"]
    val migrated = if (legacySection != null) {
        val recognized = legacySection is JsonNull ||
            (legacySection is JsonPrimitive && legacySection.content in LEGACY_SETTINGS_SECTIONS)
        if (!recognized) return null
        val tail = routes.drop(1)
        when {
            tail.isNotEmpty() -> listOf(hub) + tail
            legacySection is JsonNull -> listOf(hub)
            legacySection.content == "DIAGNOSTICS" -> listOf(
                hub,
                JsonObject(mapOf("type" to JsonPrimitive("diagnostics"))),
            )
            else -> listOf(
                hub,
                JsonObject(mapOf("type" to JsonPrimitive("appearance"))),
            )
        }
    } else {
        val categoryRoute = routes.getOrNull(1) as? JsonObject ?: return null
        if ((categoryRoute["type"] as? JsonPrimitive)?.content != "settings_category") {
            return null
        }
        val category = (categoryRoute["category"] as? JsonPrimitive)?.content ?: return null
        if (category !in LEGACY_SETTINGS_CATEGORIES) return null
        val target = categoryRoute["target"]
        if (target != null && target !is JsonNull && target !is JsonPrimitive) return null
        val appearance = JsonObject(
            buildMap {
                put("type", JsonPrimitive("appearance"))
                if (target != null) put("target", target)
            },
        )
        listOf(hub, appearance) + routes.drop(2)
    }
    val candidate = JsonArray(migrated).toString()
    val decoded = try {
        Json.decodeFromString<List<SecondaryRouteDescriptor>>(candidate)
    } catch (_: SerializationException) {
        return null
    }
    return candidate.takeIf { decoded.isValidSecondaryRouteStack() }
}

private val LEGACY_SETTINGS_SECTIONS = setOf("LANGUAGE", "APPEARANCE", "DIAGNOSTICS")
private val LEGACY_SETTINGS_CATEGORIES = setOf("LANGUAGE", "TIMELINE_GRID", "APPEARANCE")

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PreferenceIo

@Singleton
class DataStorePreferenceStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    @PreferenceIo private val ioDispatcher: CoroutineDispatcher,
    private val diagnosticIdGenerator: DiagnosticIdGenerator,
) : PreferenceStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ApplicationScope applicationScope: CoroutineScope,
        @PreferenceIo ioDispatcher: CoroutineDispatcher,
        diagnosticIdGenerator: DiagnosticIdGenerator,
    ) : this(
        dataStore = createPreferenceDataStore(
            scope = applicationScope,
            produceFile = { context.preferencesDataStoreFile(STORE_FILE_NAME) },
        ),
        ioDispatcher = ioDispatcher,
        diagnosticIdGenerator = diagnosticIdGenerator,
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

    override suspend fun updateTimelineGridColumns(
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice,
    ): Either<PreferenceUpdateFailure, Unit> {
        if (!choice.isValidFor(profile)) return writeFailure().left()
        return update {
            val key = when (profile) {
                TimelineGridProfile.COMPACT -> Keys.compactTimelineGridColumns
                TimelineGridProfile.EXPANDED -> Keys.expandedTimelineGridColumns
            }
            it[key] = choice.name
        }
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
        val compactTimelineGridColumns = decodeTimelineGridColumnChoice(
            storedValue = stored[Keys.compactTimelineGridColumns],
            profile = TimelineGridProfile.COMPACT,
        ) ?: return null
        val expandedTimelineGridColumns = decodeTimelineGridColumnChoice(
            storedValue = stored[Keys.expandedTimelineGridColumns],
            profile = TimelineGridProfile.EXPANDED,
        ) ?: return null
        return AppPreferences(
            selectedRoot = root,
            locale = locale,
            theme = theme,
            palette = palette,
            compactTimelineGridColumns = compactTimelineGridColumns,
            expandedTimelineGridColumns = expandedTimelineGridColumns,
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
        val compactTimelineGridColumns = stringPreferencesKey("timeline_grid_compact_columns")
        val expandedTimelineGridColumns = stringPreferencesKey("timeline_grid_expanded_columns")
    }

    private class MalformedStoredPreferences : IOException()
}

internal fun decodeTimelineGridColumnChoice(
    storedValue: String?,
    profile: TimelineGridProfile,
): TimelineGridColumnChoice? {
    if (storedValue == null) return TimelineGridColumnChoice.AUTOMATIC
    return TimelineGridColumnChoice.entries
        .firstOrNull { it.name == storedValue }
        ?.takeIf { it.isValidFor(profile) }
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
