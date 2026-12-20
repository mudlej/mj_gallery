package com.mudlej.mjgallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile

class PickImage : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent = Intent(context, PickImageActivity::class.java)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = pickedImage(resultCode, intent?.data)
}

internal fun <T> pickedImage(resultCode: Int, data: T?): T? = data.takeIf { resultCode == Activity.RESULT_OK }

internal fun MediaTile.pickableImage(): Boolean = key.kind == MediaKind.IMAGE

data class PickRequest(val external: Boolean, val images: Boolean, val videos: Boolean, val multiple: Boolean, val mimes: List<String>) {
    fun accepts(tile: MediaTile): Boolean {
        val kindOk = if (tile.key.kind == MediaKind.IMAGE) images else videos
        return kindOk && (mimes.isEmpty() || mimes.any { mimeMatches(it, tile.mimeType) })
    }
    companion object {
        val INTERNAL = PickRequest(external = false, images = true, videos = false, multiple = false, mimes = emptyList())
        fun of(action: String?, type: String?, extraMimes: Array<out String?>?, allowMultiple: Boolean): PickRequest {
            if (action != Intent.ACTION_GET_CONTENT && action != Intent.ACTION_PICK) return INTERNAL
            val requested = extraMimes?.mapNotNull { it?.lowercase()?.trim()?.takeIf { mime -> mime.isNotEmpty() } }.orEmpty()
            val wanted = (if (requested.isNotEmpty()) requested else listOfNotNull(type?.lowercase()?.trim()?.takeIf { mime -> mime.isNotEmpty() }))
                .map { when (it) { "vnd.android.cursor.dir/image" -> "image/*"; "vnd.android.cursor.dir/video" -> "video/*"; else -> it } }
            val any = wanted.isEmpty() || wanted.any { it == "*/*" }
            val images = any || wanted.any { it.startsWith("image/") }
            val videos = any || wanted.any { it.startsWith("video/") }
            val exact = if (any) emptyList() else wanted.filter { it.startsWith("image/") || it.startsWith("video/") }
            return PickRequest(true, images, videos, allowMultiple, exact)
        }
    }
}

internal fun mimeMatches(pattern: String, mime: String): Boolean {
    val p = pattern.lowercase()
    val m = mime.lowercase()
    return p == "*/*" || p == m || (p.endsWith("/*") && m.startsWith(p.dropLast(1)))
}
