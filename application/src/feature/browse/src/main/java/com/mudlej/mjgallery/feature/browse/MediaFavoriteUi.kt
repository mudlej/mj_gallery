package com.mudlej.mjgallery.feature.browse

import android.app.Activity
import android.content.ActivityNotFoundException
import android.database.sqlite.SQLiteException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.Favorites
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

@Composable
fun MediaFavoriteFeedback(model: MediaFavoriteViewModel, snackbar: SnackbarHostState, offersView: Boolean = true) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true) {
            model.launchFailed()
        } else model.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    val consent by model.consent.collectAsStateWithLifecycle()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(consent?.token, lifecycleState) {
        if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val sender = consent?.let { model.takeConsent(it.token) } ?: return@LaunchedEffect
        try {
            launcher.launch(IntentSenderRequest.Builder(sender).build())
        } catch (_: ActivityNotFoundException) { model.launchFailed() }
        catch (_: SecurityException) { model.launchFailed() }
    }
    val added = stringResource(R.string.browse_favorites_added)
    val view = stringResource(R.string.browse_favorites_view)
    val failed = stringResource(R.string.browse_favorites_failed)
    LaunchedEffect(model, snackbar, added, view, failed, offersView) {
        model.messages.collect { message ->
            when (message) {
                FavoriteMessage.FIRST_ADDED -> {
                    val result = snackbar.show(added, MessageLength.MEDIUM, actionLabel = view.takeIf { offersView })
                    if (result == SnackbarResult.ActionPerformed) model.openFavorites()
                }
                FavoriteMessage.FAILED -> snackbar.show(failed, MessageLength.MEDIUM)
            }
        }
    }
}

internal enum class SelectionFavoriteLookup { Pending, Mixed, AllFavorite, Failed }

internal fun SelectionFavoriteLookup.adds(): Boolean? = when (this) {
    SelectionFavoriteLookup.Mixed -> true
    SelectionFavoriteLookup.AllFavorite -> false
    SelectionFavoriteLookup.Pending, SelectionFavoriteLookup.Failed -> null
}

internal class SelectionFavorite(val lookup: SelectionFavoriteLookup, val toggle: () -> Unit, val remove: () -> Unit)

@HiltViewModel
internal class SelectionFavoriteViewModel @Inject constructor(private val favorites: Favorites) : ViewModel() {
    fun lookup(keys: Set<MediaKey>): Flow<SelectionFavoriteLookup> = flow {
        emit(SelectionFavoriteLookup.Pending)
        favorites.observeChanges().collect {
            emit(
                try {
                    if (keys.isNotEmpty() && favorites.favoritesAmong(keys).size == keys.size) SelectionFavoriteLookup.AllFavorite
                    else SelectionFavoriteLookup.Mixed
                } catch (_: SQLiteException) {
                    SelectionFavoriteLookup.Failed
                },
            )
        }
    }.distinctUntilChanged()

    val count: Flow<Int> get() = favorites.observeCount()
}

@Composable
internal fun rememberSelectionFavorite(
    factory: ViewModelProvider.Factory,
    selected: MediaSelectionState,
    onFavorite: MediaFavoriteAction?,
    onClear: () -> Unit,
): SelectionFavorite? {
    if (onFavorite == null) return null
    val model: SelectionFavoriteViewModel = viewModel(factory = factory)
    val keys = selected.items.keys
    val lookup by remember(keys) {
        if (keys.isEmpty()) flowOf(SelectionFavoriteLookup.Pending) else model.lookup(keys.toSet())
    }.collectAsStateWithLifecycle(SelectionFavoriteLookup.Pending)
    if (keys.isEmpty()) return null
    return SelectionFavorite(
        lookup,
        toggle = { lookup.adds()?.let { add -> onFavorite(keys.toList(), add, onClear) } },
        remove = { onFavorite(keys.toList(), false, onClear) },
    )
}
