package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.Looks
import com.mudlej.mjgallery.media.edit.StillEditSession
import com.mudlej.mjgallery.media.edit.stillPreviewKey
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class LookStrip(val key: Any, val thumbnails: List<Bitmap>)

internal class LookThumbnails(private val scope: CoroutineScope, private val session: () -> StillEditSession?) {
    private val mutable = MutableStateFlow<LookStrip?>(null)
    val strip: StateFlow<LookStrip?> = mutable.asStateFlow()
    private var wanted: Any? = null
    private var job: Job? = null

    fun key(recipe: EditRecipe, side: Int): Any? = session()?.let { stripKey(it, Looks.base(recipe), side) }

    fun request(recipe: EditRecipe, side: Int) {
        val current = session() ?: return
        val base = Looks.base(recipe)
        val key = stripKey(current, base, side)
        if (key == wanted) return
        wanted = key
        job?.cancel()
        job = scope.launch {
            val looks = Looks.all.map { Looks.apply(base, it, Looks.FULL) { THUMBNAIL_SEED } }
            val drawn = try {
                current.renderLooks(base, looks, side)
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                failed(key)
                return@launch
            } catch (failure: Throwable) {
                failed(key)
                return@launch
            }
            if (wanted == key && drawn.size == looks.size) mutable.value = LookStrip(key, drawn)
            else failed(key)
        }
    }

    private fun stripKey(current: StillEditSession, base: EditRecipe, side: Int): Any =
        listOf(current.original, stillPreviewKey(base, true), base.crop, base.orientation, side)

    private fun failed(key: Any) {
        if (wanted == key) {
            wanted = null
            mutable.value = null
        }
    }

    private companion object {
        const val THUMBNAIL_SEED = 0x4c4f4f4bL
    }
}
