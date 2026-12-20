package com.mudlej.mjgallery

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.feature.browse.LockedRoute
import com.mudlej.mjgallery.integration.ApplySystemBarAppearance
import com.mudlej.mjgallery.integration.DeviceUnlock
import com.mudlej.mjgallery.integration.UnlockResult
import com.mudlej.mjgallery.integration.rememberViewerNavigation
import com.mudlej.mjgallery.integration.toMjPalette
import com.mudlej.mjgallery.integration.toMjThemeMode
import com.mudlej.mjgallery.library.ShareLockStore
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class LockedActivity : AppCompatActivity() {
    @Inject lateinit var preferenceStore: PreferenceStore
    @Inject lateinit var previewRenderer: PreviewRenderer
    @Inject lateinit var shareLock: ShareLockStore
    @Inject lateinit var deviceUnlock: DeviceUnlock
    private var cancelPrompt: (() -> Unit)? = null
    private var prompting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!shareLock.active.value) return leave()
        enableEdgeToEdge()
        lifecycleScope.launch {
            shareLock.active.first { !it }
            leave()
        }
        lifecycleScope.launch { show(preferenceStore.state.first { it !is PreferenceLoadState.Loading }) }
    }

    private fun show(initial: PreferenceLoadState) {
        setContent {
            val loaded by preferenceStore.state.collectAsStateWithLifecycle(initial)
            val preferences = (loaded as? PreferenceLoadState.Ready)?.preferences
            MjGalleryTheme(preferences?.theme?.toMjThemeMode() ?: MjThemeMode.SYSTEM,
                preferences?.palette?.toMjPalette() ?: MjPalette.DYNAMIC) {
                ApplySystemBarAppearance(this)
                val viewer = rememberViewerNavigation(this, defaultViewModelProviderFactory)
                Surface(Modifier.fillMaxSize().then(viewer.returnPlacement).testTag("locked-sharing"),
                    color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing)
                            .background(MaterialTheme.colorScheme.surface))
                        LockedRoute(
                            hiltViewModelFactory = defaultViewModelProviderFactory,
                            previewRenderer = previewRenderer,
                            onUnlock = ::unlock,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                            onOpenMedia = viewer.open,
                            viewerReturn = viewer.returned.value,
                            onViewerReturnPlaced = viewer.returnPlaced,
                            preferenceStore = preferenceStore,
                        )
                    }
                }
                viewer.opening()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        dispatchEscapeAsBack(event) || super.dispatchKeyEvent(event)

    override fun onDestroy() {
        cancelPrompt?.invoke()
        super.onDestroy()
    }

    private fun unlock() {
        if (prompting) return
        if (!deviceUnlock.isDeviceSecure()) return release()
        prompting = true
        cancelPrompt = try {
            deviceUnlock.prompt(this).show { result ->
                prompting = false
                cancelPrompt = null
                if (result == UnlockResult.SUCCEEDED) release()
            }
        } catch (_: RuntimeException) {
            prompting = false
            null
        }
    }

    private fun release() {
        lifecycleScope.launch { shareLock.unlock() }
    }

    private fun leave() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }
}

internal fun Activity.openLocked() {
    startActivity(Intent(this, LockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
}

internal fun ComponentActivity.closedForShareLock(lock: ShareLockStore): Boolean {
    if (lock.active.value) {
        openLocked()
        finish()
        return true
    }
    lifecycleScope.launch {
        lock.active.first { it }
        finish()
    }
    return false
}
