package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import com.mudlej.mjgallery.domain.media.AlbumId

internal fun AlbumId.ordinaryDisplayName(): String = relativePath
    .split('/')
    .lastOrNull(String::isNotEmpty)
    ?: volumeName

@Composable
internal fun AlbumId.isolatedDisplayName(): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(this, locale) {
        BidiFormatter.getInstance(locale).unicodeWrap(ordinaryDisplayName())
    }
}
