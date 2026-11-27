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
