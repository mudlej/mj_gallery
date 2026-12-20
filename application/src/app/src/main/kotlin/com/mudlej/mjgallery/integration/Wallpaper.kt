package com.mudlej.mjgallery.integration

import android.app.Activity
import android.content.ActivityNotFoundException
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.MediaTile

internal fun setAsWallpaper(activity: Activity, item: MediaTile) {
    val uri = MediaStore.Images.Media.getContentUri(item.key.volumeName, item.key.mediaStoreId)
    val title = activity.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_wallpaper)
    try {
        activity.startActivity(wallpaperIntent(activity, uri, item.mimeType, title))
    } catch (_: ActivityNotFoundException) {
    }
}
