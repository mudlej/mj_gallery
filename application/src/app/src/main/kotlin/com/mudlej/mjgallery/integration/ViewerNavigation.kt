package com.mudlej.mjgallery.integration

import android.app.Activity
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.createSavedStateHandle
import com.mudlej.mjgallery.ViewerActivity
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SearchKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.feature.viewer.ViewerOpeningViewModel
import com.mudlej.mjgallery.feature.viewer.ViewerOpening
import com.mudlej.mjgallery.feature.viewer.ViewerLaunch
import com.mudlej.mjgallery.feature.viewer.viewerRequest

internal data class ViewerNavigation(
    val open: (MediaViewingRequest) -> Unit,
    val cancelPending: () -> Unit,
    val opening: @Composable () -> Unit,
    val returned: State<ViewerReturnRequest?>,
    val returnPlaced: (ViewerReturnReceipt) -> Unit,
    val routeChanged: (AppNavKey?) -> Unit,
    val returnPlacement: Modifier,
)

@Composable
internal fun rememberViewerNavigation(
    activity: ComponentActivity,
    factory: ViewModelProvider.Factory,
    onViewed: (MediaKey) -> Unit = {},
): ViewerNavigation {
    val opening: ViewerOpeningViewModel = viewModel(viewModelStoreOwner = activity, factory = factory)
    DisposableEffect(activity, opening) {
        val lifecycle = activity.lifecycle
        val view = activity.window.decorView
        val observer = LifecycleEventObserver { _, _ ->
            opening.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        val layout = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) opening.cancelPending()
        }
        lifecycle.addObserver(observer)
        view.addOnLayoutChangeListener(layout)
        opening.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        onDispose {
            lifecycle.removeObserver(observer)
            view.removeOnLayoutChangeListener(layout)
            opening.setForeground(false)
        }
    }
    val returns: ViewerReturnViewModel = viewModel(viewModelStoreOwner = activity) {
        ViewerReturnViewModel(createSavedStateHandle())
    }
    val returnState = returns.state.collectAsState()
    val returned = remember(returnState) { derivedStateOf { returnState.value?.pending } }
    val drawGate = remember(activity) { ViewerReturnDrawGate(activity.window.decorView) }
    SideEffect { if (returned.value != null) drawGate.block() else drawGate.release() }
    DisposableEffect(drawGate) { onDispose { drawGate.release() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            it.data?.getBundleExtra(ViewerActivity.EXTRA_REQUEST)?.viewerRequest()?.let { result ->
                if (result.collection.membership !is MediaCollectionMembership.Hidden) onViewed(result.item.key)
                returns.delivered(result)
                drawGate.block(fresh = true)
            }
        }
        opening.cancel()
    }
    val launch: (ViewerLaunch) -> Unit = { launcher.launch(ViewerActivity.intent(activity, it.request, it.handoffId)) }
    return ViewerNavigation(
        open = { returns.cancel(); drawGate.release()
            opening.open(it, activity.window.decorView.width, activity.window.decorView.height)?.let(launch) },
        cancelPending = opening::cancelPending,
        opening = { ViewerOpening(opening, launch) },
        returned = returned,
        returnPlaced = { if (returns.acknowledge(it)) drawGate.release() },
        routeChanged = { route ->
            returns.state.value?.pending?.let {
                if (!it.matches(route)) { returns.cancel(); drawGate.release() }
            }
        },
        returnPlacement = drawGate,
    )
}

internal class ViewerReturnDrawGate(private val view: View) : ViewTreeObserver.OnPreDrawListener, RemeasurementModifier {
    private var blocked = false
    private var expired = false
    private var measurement: Remeasurement? = null
    private val limit = Runnable { open(); expired = true }
    override fun onRemeasurementAvailable(remeasurement: Remeasurement) { measurement = remeasurement }
    fun block(fresh: Boolean = false) {
        if (fresh) expired = false
        if (blocked || expired) return
        blocked = true
        view.viewTreeObserver.addOnPreDrawListener(this)
        view.postDelayed(limit, DRAW_GATE_LIMIT_MS)
    }
    fun release() {
        expired = false
        open()
    }
    private fun open() {
        view.removeCallbacks(limit)
        if (!blocked) return
        blocked = false
        view.viewTreeObserver.removeOnPreDrawListener(this)
        view.invalidate()
    }
    override fun onPreDraw(): Boolean {
        if (blocked) measurement?.forceRemeasure()
        return !blocked
    }
}

internal fun ViewerReturnRequest.matches(route: AppNavKey?): Boolean = when (val membership = collection.membership) {
    is MediaCollectionMembership.Trash -> route == RootKey(RootDestination.TRASH)
    MediaCollectionMembership.Timeline -> route == RootKey(RootDestination.TIMELINE)
    is MediaCollectionMembership.Hidden -> route == HiddenKey
    MediaCollectionMembership.Locked -> route == null
    is MediaCollectionMembership.Search -> route == SearchKey
    is MediaCollectionMembership.Album -> route is AlbumKey && route.album == membership.album
    is MediaCollectionMembership.Folder -> when (route) {
        is FolderKey -> membership.folder == route.folder
        is RootKey -> route.destination == RootDestination.FOLDERS && membership.folder.isRoot
        else -> false
    }
}

internal const val DRAW_GATE_LIMIT_MS = 1_000L
