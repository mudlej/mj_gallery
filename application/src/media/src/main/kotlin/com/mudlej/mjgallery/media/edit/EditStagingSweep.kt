package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.edit.gif.AndroidGifEditEngine
import com.mudlej.mjgallery.media.edit.webp.AndroidWebpEditEngine
import java.io.File

private val STAGING_FOLDERS = listOf(
    StillEditCore.STAGING,
    VideoEditCore.STAGING,
    VideoFrameExport.STAGING,
    AndroidGifEditEngine.STAGING,
    AndroidWebpEditEngine.STAGING,
)

fun sweepEditStaging(root: File, startedMillis: Long = System.currentTimeMillis()) {
    for (name in STAGING_FOLDERS) {
        File(root, name).listFiles()?.forEach { if (it.lastModified() < startedMillis) it.deleteRecursively() }
    }
}
