package com.mudlej.mjgallery.feature.editor

import androidx.compose.runtime.staticCompositionLocalOf

fun interface PicturePicker {
    fun pick()
}

val LocalPicturePicker = staticCompositionLocalOf<PicturePicker?> { null }
