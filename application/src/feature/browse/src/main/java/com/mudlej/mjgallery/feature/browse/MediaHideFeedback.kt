package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import android.icu.text.NumberFormat
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.TimedSnackbarVisuals
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.preferences.HIDDEN_ENTRY_TAP_COUNT
import com.mudlej.mjgallery.preferences.HideTip
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.nextHideTip
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class HideTipRequests @Inject constructor() {
    private val pending = Channel<Unit>(Channel.CONFLATED)
    internal val requests: Flow<Unit> = pending.receiveAsFlow()

    fun request() {
        pending.trySend(Unit)
    }
}

@HiltViewModel
class MediaHideViewModel @Inject constructor(
    private val hidden: HiddenMedia,
    private val preferences: PreferenceStore? = null,
    requests: HideTipRequests? = null,
) : ViewModel() {
    private val failures = Channel<Unit>(Channel.CONFLATED)
    internal val hideFailed: Flow<Unit> = failures.receiveAsFlow()
    private val offers = Channel<HideTip>(Channel.CONFLATED)
    internal val tips: Flow<HideTip> = offers.receiveAsFlow()
    private val hiddenAlbums = Channel<Unit>(Channel.CONFLATED)
    internal val albumHidden: Flow<Unit> = hiddenAlbums.receiveAsFlow()
    private val mutableWorking = MutableStateFlow(false)
    internal val working: StateFlow<Boolean> = mutableWorking.asStateFlow()

    init {
        if (requests != null) viewModelScope.launch { requests.requests.collect { offerTip() } }
    }

    fun hide(items: List<MediaTile>, done: (hidden: List<MediaKey>) -> Unit) {
        viewModelScope.launch {
            val changed = try {
                withContext(NonCancellable) { hidden.hideChanged(items.map { it.key }) }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
                return@launch
            }
            done(changed)
            offerTip()
        }
    }

    fun hideAlbum(album: AlbumId, onHidden: () -> Unit = {}) {
        viewModelScope.launch {
            mutableWorking.value = true
            val changed = try {
                withContext(NonCancellable) { hidden.hideAlbumChanged(album) }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
                return@launch
            } finally {
                mutableWorking.value = false
            }
            if (changed) {
                onHidden()
                hiddenAlbums.trySend(Unit)
            }
        }
    }

    fun hidden() {
        viewModelScope.launch { offerTip() }
    }

    internal fun tipShown() {
        viewModelScope.launch { withContext(NonCancellable) { preferences?.recordHideTipShown() } }
    }

    internal fun disableTip() {
        viewModelScope.launch { withContext(NonCancellable) { preferences?.disableHideTip() } }
    }

    private suspend fun offerTip() {
        preferences?.nextHideTip()?.let(offers::trySend)
    }
}

@Composable
fun MediaHideFeedback(model: MediaHideViewModel, snackbar: SnackbarHostState) {
    val message = stringResource(R.string.browse_hide_failed)
    val tip = hideTipMessage()
    val albumTip = albumHiddenMessage()
    val optOut = stringResource(R.string.browse_hide_tip_opt_out)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, snackbar, message) { model.hideFailed.collect { snackbar.show(message, MessageLength.MEDIUM) } }
    SlowChangeNotice(model.working, snackbar, stringResource(R.string.browse_hiding_album))
    LaunchedEffect(model, snackbar, tip, albumTip, optOut, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { model.albumHidden.collect { snackbar.showSnackbar(HideTipVisuals(albumTip, null)) } }
            model.tips.collect { offer ->
                val visuals = HideTipVisuals(tip, optOut.takeIf { offer.offersOptOut })
                if (snackbar.showCounted(visuals, model::tipShown) == SnackbarResult.ActionPerformed) model.disableTip()
            }
        }
    }
}

@Composable
private fun hideTipMessage(): String = pluralStringResource(
    R.plurals.browse_hide_tip,
    HIDDEN_ENTRY_TAP_COUNT,
    stringResource(com.mudlej.mjgallery.design.R.string.design_nav_trash),
    NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(HIDDEN_ENTRY_TAP_COUNT),
)

@Composable
private fun albumHiddenMessage(): String = pluralStringResource(
    R.plurals.browse_album_hidden_tip,
    HIDDEN_ENTRY_TAP_COUNT,
    stringResource(R.string.browse_title_hidden),
    stringResource(com.mudlej.mjgallery.design.R.string.design_nav_trash),
    NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(HIDDEN_ENTRY_TAP_COUNT),
)

internal class HideTipVisuals(override val message: String, override val actionLabel: String?) : TimedSnackbarVisuals {
    override val withDismissAction = true
    override val length = MessageLength.LONG
}

internal suspend fun SnackbarHostState.showCounted(visuals: SnackbarVisuals, onVisible: () -> Unit): SnackbarResult =
    coroutineScope {
        val visible = launch {
            snapshotFlow { currentSnackbarData?.visuals }.first { it === visuals }
            onVisible()
        }
        try {
            showSnackbar(visuals)
        } finally {
            visible.cancel()
        }
    }

@Composable
internal fun SlowChangeNotice(working: StateFlow<Boolean>, snackbar: SnackbarHostState, message: String) {
    val busy by working.collectAsStateWithLifecycle()
    LaunchedEffect(busy, snackbar, message) {
        if (!busy) return@LaunchedEffect
        delay(SLOW_CHANGE_NOTICE_MILLIS)
        snackbar.showSnackbar(message, duration = SnackbarDuration.Indefinite)
    }
}

internal const val SLOW_CHANGE_NOTICE_MILLIS = 400L
