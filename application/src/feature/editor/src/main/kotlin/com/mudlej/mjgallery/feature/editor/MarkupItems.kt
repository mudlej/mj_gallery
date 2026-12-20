package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.MarkPictures
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.TextMark
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class MarkThumbKey(val mark: MarkItem, val warp: EditWarp, val orientation: EditOrientation, val source: PixelSize,
    val pixels: Int) {
    val recipe: EditRecipe get() = EditRecipe(EditCrop(0, 0, source.width, source.height), orientation, warp = warp)

    companion object {
        fun of(mark: MarkItem, recipe: EditRecipe, source: PixelSize, pixels: Int) =
            MarkThumbKey(mark, recipe.warp, recipe.orientation, source, pixels)
    }
}

internal fun markThumbPixels(density: Float): Int =
    (MARK_THUMB_DP * density).roundToInt().coerceIn(MarkPictures.MIN_SIZE, MARK_THUMB_MOST)

@Stable
internal class MarkThumbnails(private val pictures: MarkPictures) {
    private val kept = mutableStateMapOf<MarkThumbKey, ImageBitmap>()
    private val order = ArrayDeque<MarkThumbKey>()

    fun of(key: MarkThumbKey): ImageBitmap? = kept[key]

    suspend fun load(key: MarkThumbKey) {
        if (key in kept) return
        val image = try {
            val picture = withContext(Dispatchers.Default) { pictures.of(key.mark, key.recipe, key.source, key.pixels) } ?: return
            Bitmap.createBitmap(picture.pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        } catch (_: OutOfMemoryError) {
            return
        } catch (_: java.io.IOException) {
            return
        }
        kept[key] = image
        order.addLast(key)
        while (order.size > KEPT) kept.remove(order.removeFirst())
    }

    private companion object {
        const val KEPT = 96
    }
}

@Composable
internal fun ItemsDialog(markup: MarkupState, onDismiss: () -> Unit) {
    val thumbs = remember { MarkThumbnails(markup.pictures) }
    val pixels = markThumbPixels(LocalDensity.current.density)
    AlertDialog(onDismissRequest = onDismiss, confirmButton = {
        TextButton(onClick = onDismiss, modifier = Modifier.testTag("editor-mark-items-close")) { Text(stringResource(R.string.editor_mark_done)) }
    }, title = { Text(stringResource(R.string.editor_mark_items)) }, text = {
        val marks = markup.recipe.marks
        if (marks.isEmpty()) Text(stringResource(R.string.editor_mark_items_empty))
        else LazyColumn(Modifier.selectableGroup().testTag("editor-mark-item-list")) {
            itemsIndexed(marks.asReversed(), key = { _, mark -> mark.id }) { position, mark ->
                val name = itemName(markup, mark, marks.size - position)
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).selectable(mark.id == markup.selectedId, role = Role.RadioButton) {
                    markup.selectedId = mark.id
                    onDismiss()
                }.testTag("editor-mark-item-${mark.id}").padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ItemPicture(thumbs, MarkThumbKey.of(mark, markup.recipe, markup.picture, pixels))
                    Text(name, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    })
}

@Composable
private fun ItemPicture(thumbs: MarkThumbnails, key: MarkThumbKey) {
    val image = thumbs.of(key)
    LaunchedEffect(key) { thumbs.load(key) }
    Box(Modifier.size(MARK_THUMB_DP.dp).clip(RoundedCornerShape(8.dp)).drawBehind { checks() }, contentAlignment = Alignment.Center) {
        if (image != null) {
            Image(image, null, Modifier.fillMaxSize().testTag("editor-mark-item-thumb-${key.mark.id}"), contentScale = ContentScale.Fit)
        } else Icon(modeOf(key.mark)?.icon ?: Icons.Outlined.Image, null, Modifier.size(20.dp), tint = Color.White.copy(alpha = 0.6f))
    }
}

private fun DrawScope.checks() {
    drawRect(CHECK_DARK)
    val cell = size.width / CHECKS
    for (row in 0 until CHECKS) for (column in 0 until CHECKS) {
        if ((row + column) % 2 == 0) drawRect(CHECK_LIGHT, Offset(column * cell, row * cell), Size(cell, cell))
    }
}

@Composable
internal fun itemName(markup: MarkupState, mark: MarkItem, number: Int): String {
    val kind = stringResource(modeOf(mark)?.label ?: R.string.editor_mark_picture)
    if (mark is TextMark) {
        val excerpt = markup.texts.bodies[mark.body]?.text?.lineSequence()?.firstOrNull()?.take(24)
        if (!excerpt.isNullOrBlank()) return stringResource(R.string.editor_mark_item_text, kind, "\u2068$excerpt\u2069")
    }
    return stringResource(R.string.editor_mark_item, kind, integerFormat().format(number))
}

internal const val MARK_THUMB_DP = 56
internal const val MARK_THUMB_MOST = 160
private const val CHECKS = 8
private val CHECK_LIGHT = Color(0xFF8E8E8E)
private val CHECK_DARK = Color(0xFF767676)
