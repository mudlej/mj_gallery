package com.mudlej.mjgallery.integration

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.MemoryStoryActivity
import com.mudlej.mjgallery.feature.memories.MemoryStoryOpeningViewModel
import com.mudlej.mjgallery.library.MemoryCard
import java.time.LocalDate

@Composable
internal fun rememberMemoryStoryNavigation(
    activity: ComponentActivity,
    factory: ViewModelProvider.Factory,
): (MemoryCard, LocalDate) -> Unit {
    val opening: MemoryStoryOpeningViewModel = viewModel(viewModelStoreOwner = activity, factory = factory)
    val bars = remember(activity) { WindowCompat.getInsetsController(activity.window, activity.window.decorView) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        opening.finished()
        bars.show(WindowInsetsCompat.Type.statusBars())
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
        { card, today ->
            if (opening.open(card, today, activity.window.decorView.width, activity.window.decorView.height)) {
                bars.hide(WindowInsetsCompat.Type.statusBars())
            }
        }
    }
}
