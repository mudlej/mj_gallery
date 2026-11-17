package com.mudlej.mjgallery.feature.memories

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewRenderer
import java.time.LocalDate

@Composable
fun MemoriesRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    previewRenderer: PreviewRenderer,
    onOpenMemory: (MemoryCard, LocalDate) -> Unit,
    onOpenSettings: () -> Unit,
    layoutRegions: List<MjRootLayoutRegion>,
    modifier: Modifier = Modifier,
) {
    val model: MemoriesViewModel = viewModel(factory = hiltViewModelFactory)
    MemoriesDayEffect(LocalContext.current.applicationContext, LocalLifecycleOwner.current.lifecycle, model::updateDay)
    val state by model.state.collectAsStateWithLifecycle()
    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { model.permissionResult() }
    MemoriesScreen(
        state = state,
        previewRenderer = previewRenderer,
        onOpenMemory = onOpenMemory,
        onRequestAccess = {
            val permissions = permissionsForMediaAccessRequest(
                Build.VERSION.SDK_INT,
                setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO),
            )
            if (permissions.isNotEmpty()) accessLauncher.launch(permissions)
        },
        onRetry = model::retry,
        onOpenSettings = onOpenSettings,
        modifier = modifier,
        layoutRegions = layoutRegions,
    )
}
