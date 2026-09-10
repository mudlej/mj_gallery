package com.mudlej.mjgallery.preferences

import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import arrow.core.Either
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface AppLocaleAdapter {
    val platformIsAuthoritative: Boolean

    suspend fun currentLocale(): AppLocale

    suspend fun applyLocale(locale: AppLocale)
}

sealed interface LocaleStartupResult {
    data class Ready(val preferences: AppPreferences) : LocaleStartupResult
    data object RecreationRequested : LocaleStartupResult
    data class Failed(val failure: PreferenceUpdateFailure) : LocaleStartupResult
}

fun createAppLocaleAdapter(apiLevel: Int = Build.VERSION.SDK_INT): AppLocaleAdapter =
    AppCompatLocaleAdapter(apiLevel)

suspend fun reconcileLocaleAtStartup(
    stored: AppPreferences,
    store: PreferenceStore,
    adapter: AppLocaleAdapter,
): LocaleStartupResult {
    val current = adapter.currentLocale()
    if (adapter.platformIsAuthoritative) {
        if (current == stored.locale) return LocaleStartupResult.Ready(stored)
        return when (val updated = store.updateLocale(current)) {
            is Either.Right -> LocaleStartupResult.Ready(stored.copy(locale = current))
            is Either.Left -> LocaleStartupResult.Failed(updated.value)
        }
    }
    if (current == stored.locale) return LocaleStartupResult.Ready(stored)
    adapter.applyLocale(stored.locale)
    return LocaleStartupResult.RecreationRequested
}

suspend fun persistAndApplyLocale(
    locale: AppLocale,
    store: PreferenceStore,
    adapter: AppLocaleAdapter,
): Either<PreferenceUpdateFailure, Unit> {
    currentCoroutineContext().ensureActive()
    return withContext(NonCancellable) {
        val updated = store.updateLocale(locale)
        if (updated is Either.Right) {
            adapter.applyLocale(locale)
        }
        updated
    }
}

private class AppCompatLocaleAdapter(
    apiLevel: Int,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : AppLocaleAdapter {
    override val platformIsAuthoritative: Boolean = apiLevel >= Build.VERSION_CODES.TIRAMISU

    override suspend fun currentLocale(): AppLocale = withContext(mainDispatcher) {
        AppCompatDelegate.getApplicationLocales().toAppLocale()
    }

    override suspend fun applyLocale(locale: AppLocale) = withContext(mainDispatcher) {
        AppCompatDelegate.setApplicationLocales(locale.toLocaleList())
    }
}

private fun LocaleListCompat.toAppLocale(): AppLocale {
    if (isEmpty) return AppLocale.SYSTEM
    return when (get(0)?.language) {
        "ar" -> AppLocale.ARABIC
        "en" -> AppLocale.ENGLISH
        else -> AppLocale.SYSTEM
    }
}

private fun AppLocale.toLocaleList(): LocaleListCompat = LocaleListCompat.forLanguageTags(
    when (this) {
        AppLocale.SYSTEM -> ""
        AppLocale.ENGLISH -> "en"
        AppLocale.ARABIC -> "ar"
    },
)
