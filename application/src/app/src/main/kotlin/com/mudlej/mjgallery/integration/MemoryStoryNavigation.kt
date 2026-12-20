package com.mudlej.mjgallery.integration

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.MemoryStoryActivity
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.feature.memories.MemoryStoryOpeningViewModel
import com.mudlej.mjgallery.library.MemoryCard
import java.time.LocalDate

internal class MemoryStoryNavigation(
    val openMemory: (MemoryCard, LocalDate) -> Unit,
    val playFavorites: () -> Unit,
)

@Composable
internal fun rememberMemoryStoryNavigation(
    activity: ComponentActivity,
    factory: ViewModelProvider.Factory,
    onOpenAlbum: (AlbumId, TimelinePosition) -> Unit,
): MemoryStoryNavigation {
    val opening: MemoryStoryOpeningViewModel = viewModel(viewModelStoreOwner = activity, factory = factory)
    val bars = remember(activity) { WindowCompat.getInsetsController(activity.window, activity.window.decorView) }
    val openAlbum by rememberUpdatedState(onOpenAlbum)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        opening.finished()
        bars.show(WindowInsetsCompat.Type.statusBars())
        if (it.resultCode == Activity.RESULT_OK) {
            it.data?.getStringArrayListExtra(ALBUM_OPEN_EXTRA)?.let(::decodeAlbumOpen)?.let { place ->
                openAlbum(place.album, place.position)
            }
        }
    }
    DisposableEffect(opening, bars) {
        onDispose { if (opening.abandoned()) bars.show(WindowInsetsCompat.Type.statusBars()) }
    }
    val pending by opening.launch.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        val launch = pending ?: return@LaunchedEffect
        opening.launched()
        launcher.launch(MemoryStoryActivity.intent(activity, launch))
    }
    return remember(activity, opening, bars) {
        MemoryStoryNavigation(
            openMemory = { card, today ->
                if (opening.open(card, today, activity.window.decorView.width, activity.window.decorView.height)) {
                    bars.hide(WindowInsetsCompat.Type.statusBars())
                }
            },
            playFavorites = {
                val view = activity.window.decorView
                if (opening.openFavorites(LocalDate.now(), view.width, view.height)) bars.hide(WindowInsetsCompat.Type.statusBars())
            },
        )
    }
}
