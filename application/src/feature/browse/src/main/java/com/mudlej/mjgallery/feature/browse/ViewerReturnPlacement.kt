package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalView
import com.mudlej.mjgallery.domain.media.MediaKey

@Composable
internal fun viewerReturnPlacement(key: MediaKey, target: MediaKey?, onPlaced: () -> Unit): Modifier {
    if (key != target) return Modifier
    val view = LocalView.current
    return Modifier.onPlaced {
        val bounds = it.boundsInWindow()
        if (bounds.width > 0 && bounds.height > 0 && bounds.bottom > 0 && bounds.top < view.height &&
            bounds.right > 0 && bounds.left < view.width) onPlaced()
    }
}
