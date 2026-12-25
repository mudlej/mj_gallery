package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import android.text.BidiFormatter
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.Pins
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.NumberFormat
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface PinRemoval {
    data class Items(val keys: List<MediaKey>) : PinRemoval {
        fun limitedTo(changed: Collection<MediaKey>): Items = changed.toHashSet().let { done -> Items(keys.filter { it in done }) }
    }
    data class Directory(val album: AlbumId, val marks: AlbumMarks) : PinRemoval
    data class Shortcut(val folder: FolderId) : PinRemoval
}

enum class AlbumMarks(val albumPin: Boolean, val folderPin: Boolean, val shortcut: Boolean) {
    PIN(true, false, false),
    FOLDER_PIN(false, true, false),
    SHORTCUT(false, false, true),
    PIN_AND_FOLDER(true, true, false),
    PIN_AND_SHORTCUT(true, false, true),
    FOLDER_AND_SHORTCUT(false, true, true),
    PIN_AND_FOLDER_AND_SHORTCUT(true, true, true);

    companion object {
        fun of(albumPin: Boolean, folderPin: Boolean, shortcut: Boolean): AlbumMarks? =
            entries.firstOrNull { it.albumPin == albumPin && it.folderPin == folderPin && it.shortcut == shortcut }
    }
}

data class PinGuardAsk(val pinned: Int, val total: Int, val name: String? = null)

typealias PinGuardedAction = (removal: PinRemoval?) -> Unit

@HiltViewModel
class PinGuardViewModel @Inject constructor(private val pins: Pins) : ViewModel() {
    private val askingState = MutableStateFlow<PinGuardAsk?>(null)
    val asking: StateFlow<PinGuardAsk?> = askingState.asStateFlow()
    private val failures = Channel<Unit>(Channel.CONFLATED)
    internal val removalFailed: Flow<Unit> = failures.receiveAsFlow()

    private class Pending(val removal: PinRemoval, val proceed: PinGuardedAction)
    private var pending: Pending? = null
    private var checking = false

    fun items(keys: List<MediaKey>, name: String? = null, proceed: PinGuardedAction) = guard(proceed) {
        val pinned = pins.pinnedAmong(keys)
        if (pinned.isEmpty()) null
        else PinGuardAsk(pinned.size, keys.size, name.takeIf { keys.size == 1 }) to PinRemoval.Items(keys.filter { it in pinned })
    }

    fun trash(keys: List<MediaKey>, proceed: (pinned: Int) -> Unit) {
        if (checking || pending != null) return
        checking = true
        viewModelScope.launch {
            val pinned = try {
                pins.pinnedAmong(keys).size
            } catch (_: SQLiteException) {
                0
            } finally {
                checking = false
            }
            proceed(pinned)
        }
    }

    suspend fun albumMarks(album: AlbumId): AlbumMarks? = try {
        albumRemoval(album)?.first
    } catch (_: SQLiteException) {
        null
    }

    fun removeAlbumPins(album: AlbumId) {
        viewModelScope.launch {
            val removal = try { albumRemoval(album)?.second } catch (_: SQLiteException) { null }
            removal?.let(::removePins)
        }
    }

    private suspend fun albumRemoval(album: AlbumId): Pair<AlbumMarks, PinRemoval>? {
        if (!pins.directoryPinned(album)) return null
        val folder = FolderId(album.volumeName, album.relativePath)
        val marks = AlbumMarks.of(
            albumPin = pins.manualAlbumPinned(album),
            folderPin = pins.folderPinned(folder),
            shortcut = pins.hasShortcut(folder),
        ) ?: return null
        return marks to if (marks == AlbumMarks.SHORTCUT) PinRemoval.Shortcut(folder) else PinRemoval.Directory(album, marks)
    }

    fun hide(removePins: Boolean) {
        val chosen = take() ?: return
        chosen.proceed(chosen.removal.takeIf { removePins })
    }

    fun dismiss() {
        take()
    }

    fun removePins(removal: PinRemoval) {
        removePins(removal) {}
    }

    fun removePins(removal: PinRemoval, finished: () -> Unit) {
        if (removal is PinRemoval.Items && removal.keys.isEmpty()) return finished()
        viewModelScope.launch {
            try {
                withContext(NonCancellable) {
                    when (removal) {
                        is PinRemoval.Items -> pins.removeAllPins(removal.keys)
                        is PinRemoval.Directory -> {
                            val folder = FolderId(removal.album.volumeName, removal.album.relativePath)
                            if (removal.marks.albumPin) pins.unpinAlbum(removal.album)
                            if (removal.marks.folderPin) pins.unpinFolder(folder)
                            if (removal.marks.shortcut) pins.removeShortcut(folder)
                        }
                        is PinRemoval.Shortcut -> pins.removeShortcut(removal.folder)
                    }
                }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
            }
            finished()
        }
    }

    private fun guard(proceed: PinGuardedAction, lookup: suspend () -> Pair<PinGuardAsk, PinRemoval>?) {
        if (checking || pending != null) return
        checking = true
        viewModelScope.launch {
            val found = try {
                lookup()
            } catch (_: SQLiteException) {
                null
            } finally {
                checking = false
            }
            if (found == null) {
                proceed(null)
                return@launch
            }
            pending = Pending(found.second, proceed)
            askingState.value = found.first
        }
    }

    private fun take(): Pending? {
        val taken = pending
        pending = null
        askingState.value = null
        return taken
    }
}

@Composable
fun UnpinAfterTrash(model: PinGuardViewModel, mutations: MediaMutationViewModel) {
    LaunchedEffect(model, mutations) {
        mutations.unpinRequest.filterNotNull().collect { changed ->
            model.removePins(PinRemoval.Items(changed.keys)) { mutations.unpinHandled(changed) }
        }
    }
}

@Composable
fun PinGuardDialog(model: PinGuardViewModel, snackbar: SnackbarHostState) {
    val failed = stringResource(R.string.browse_pin_guard_remove_failed)
    LaunchedEffect(model, snackbar, failed) { model.removalFailed.collect { snackbar.show(failed, MessageLength.MEDIUM) } }
    val ask by model.asking.collectAsState()
    val current = ask ?: return
    var remove by rememberSaveable(current) { mutableStateOf(false) }
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    AlertDialog(onDismissRequest = model::dismiss,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text(stringResource(R.string.browse_pin_guard_hide_title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(current.name?.let { BidiFormatter.getInstance().unicodeWrap(it) }
                ?: pluralStringResource(R.plurals.browse_mutation_review_count, current.total, numbers.format(current.total)))
            Text(if (current.total == 1) stringResource(R.string.browse_pin_guard_item)
                else pluralStringResource(R.plurals.browse_pin_guard_items, current.pinned, numbers.format(current.pinned)))
            CheckRow(pluralStringResource(R.plurals.browse_pin_guard_remove, current.pinned), remove, "pin-guard-remove") { remove = it }
        } },
        confirmButton = { TextButton(onClick = { model.hide(remove) }, modifier = Modifier.testTag("pin-guard-hide")) {
            Text(stringResource(R.string.browse_hide))
        } },
        dismissButton = { TextButton(onClick = model::dismiss, modifier = Modifier.testTag("pin-guard-cancel")) {
            Text(stringResource(R.string.browse_share_cancel))
        } })
}

@Composable
internal fun albumMarksText(marks: AlbumMarks): Pair<String, String> = when (marks) {
    AlbumMarks.PIN -> stringResource(R.string.browse_pin_guard_album) to pluralStringResource(R.plurals.browse_pin_guard_remove, 1)
    AlbumMarks.FOLDER_PIN -> stringResource(R.string.browse_pin_guard_album_folder) to pluralStringResource(R.plurals.browse_pin_guard_remove, 1)
    AlbumMarks.SHORTCUT -> stringResource(R.string.browse_pin_guard_album_shortcut) to stringResource(R.string.browse_pin_guard_remove_shortcut)
    AlbumMarks.PIN_AND_FOLDER -> stringResource(R.string.browse_pin_guard_album_and_folder) to stringResource(R.string.browse_pin_guard_remove_both)
    AlbumMarks.PIN_AND_SHORTCUT -> stringResource(R.string.browse_pin_guard_album_and_shortcut) to stringResource(R.string.browse_pin_guard_remove_both)
    AlbumMarks.FOLDER_AND_SHORTCUT -> stringResource(R.string.browse_pin_guard_folder_and_shortcut) to stringResource(R.string.browse_pin_guard_remove_both)
    AlbumMarks.PIN_AND_FOLDER_AND_SHORTCUT -> stringResource(R.string.browse_pin_guard_album_folder_and_shortcut) to
        stringResource(R.string.browse_pin_guard_remove_all_three)
}
