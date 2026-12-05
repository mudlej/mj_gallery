package com.mudlej.mjgallery

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.integration.ExternalEditSources
import com.mudlej.mjgallery.integration.OutsideViewerScreen
import com.mudlej.mjgallery.integration.ViewTarget
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class OpenIntentActivity : AppCompatActivity() {
    @Inject lateinit var sources: ExternalEditSources
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore

    private var showing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (closedForShareLock(shareLock)) return
        val uri = intent.data ?: return finish()
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val secure = intent.action == MediaStore.ACTION_REVIEW_SECURE
        if (secure) setShowWhenLocked(true)
        open(uri, secure, savedInstanceState?.getBoolean(SHOWING) == true)
    }

    private fun open(uri: Uri, secure: Boolean, restored: Boolean) {
        lifecycleScope.launch {
            when (val target = if (restored || secure) ViewTarget.Outside else sources.view(uri)) {
                is ViewTarget.Library -> {
                    val membership = target.album?.let { MediaCollectionMembership.Album(it) } ?: MediaCollectionMembership.Timeline
                    val collection = MediaCollection(membership)
                    startActivity(ViewerActivity.intent(this@OpenIntentActivity, MediaViewingRequest(collection, target.tile)))
                    finish()
                }
                ViewTarget.Outside -> if (restored || readable(uri)) showOutside(uri, secure) else refuse()
                ViewTarget.Refused -> refuse()
            }
        }
    }

    private suspend fun readable(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)
    }

    private fun refuse() {
        Toast.makeText(this, R.string.mj_open_unsupported, Toast.LENGTH_LONG).show()
        finish()
    }

    private suspend fun showOutside(uri: Uri, secure: Boolean) {
        showing = true
        val (mime, name) = withContext(Dispatchers.IO) {
            val mime = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase())
            val name = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            mime to name
        }
        setContent {
            MjGalleryTheme {
                OutsideViewerScreen(uri, mime, name, canShare = !secure && uri.scheme == ContentResolver.SCHEME_CONTENT,
                    canEdit = !secure && mime != null,
                    onShare = { share(uri, mime) }, onEdit = { edit(uri, mime) }, onClose = ::finish)
            }
        }
    }

    private fun share(uri: Uri, mime: String?) {
        val send = Intent(Intent.ACTION_SEND).setType(mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(send, null))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun edit(uri: Uri, mime: String?) {
        startActivity(Intent(this, EditIntentActivity::class.java).setAction(Intent.ACTION_EDIT).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SHOWING, showing)
    }

    companion object {
        private const val SHOWING = "open.showing"
    }
}
