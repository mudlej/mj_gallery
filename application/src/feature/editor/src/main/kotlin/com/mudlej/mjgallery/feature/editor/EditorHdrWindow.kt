package com.mudlej.mjgallery.feature.editor

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun HdrWindowFor(original: Bitmap?) {
    if (Build.VERSION.SDK_INT < 34) return
    val hdr = remember(original) { original != null && !original.isRecycled && original.hasGainmap() }
    val activity = LocalContext.current.activity() ?: return
    DisposableEffect(activity, hdr) {
        val window = activity.window
        val previous = window.colorMode
        if (hdr) window.colorMode = ActivityInfo.COLOR_MODE_HDR
        onDispose { if (hdr) window.colorMode = previous }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
