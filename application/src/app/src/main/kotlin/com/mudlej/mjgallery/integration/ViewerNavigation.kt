package com.mudlej.mjgallery.integration

import android.app.Activity
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.ViewerActivity
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.feature.viewer.ViewerOpeningViewModel
import com.mudlej.mjgallery.feature.viewer.ViewerOpening
import com.mudlej.mjgallery.feature.viewer.ViewerLaunch
import com.mudlej.mjgallery.feature.viewer.viewerRequest

internal data class ViewerNavigation(
    val open: (MediaViewingRequest) -> Unit,
    val cancelPending: () -> Unit,
    val opening: @Composable () -> Unit,
    val returned: State<MediaViewingRequest?>,
    val returnPlaced: () -> Unit,
    val returnPlacement: Modifier,
)

@Composable
internal fun rememberViewerNavigation(activity: AppCompatActivity, factory: ViewModelProvider.Factory): ViewerNavigation {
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
    val returned = remember { mutableStateOf<MediaViewingRequest?>(null) }
    val drawGate = remember(activity) { ViewerReturnDrawGate(activity.window.decorView) }
    DisposableEffect(drawGate) { onDispose { drawGate.release() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            returned.value = it.data?.getBundleExtra(ViewerActivity.EXTRA_REQUEST)?.viewerRequest()
            if (returned.value != null) drawGate.block()
        }
        opening.cancel()
    }
    val launch: (ViewerLaunch) -> Unit = { launcher.launch(ViewerActivity.intent(activity, it.request, it.handoffId)) }
    return ViewerNavigation(
        open = { opening.open(it, activity.window.decorView.width, activity.window.decorView.height)?.let(launch) },
        cancelPending = opening::cancelPending,
        opening = { ViewerOpening(opening, launch) },
        returned = returned,
        returnPlaced = { drawGate.release(); returned.value = null },
        returnPlacement = drawGate,
    )
}

private class ViewerReturnDrawGate(private val view: View) : ViewTreeObserver.OnPreDrawListener, RemeasurementModifier {
    private var blocked = false
    private var measurement: Remeasurement? = null
    override fun onRemeasurementAvailable(remeasurement: Remeasurement) { measurement = remeasurement }
    fun block() {
        if (blocked) return
        blocked = true
        view.viewTreeObserver.addOnPreDrawListener(this)
    }
    fun release() {
        blocked = false
        view.viewTreeObserver.removeOnPreDrawListener(this)
        view.invalidate()
    }
    override fun onPreDraw(): Boolean {
        if (blocked) measurement?.forceRemeasure()
        return !blocked
    }
}
