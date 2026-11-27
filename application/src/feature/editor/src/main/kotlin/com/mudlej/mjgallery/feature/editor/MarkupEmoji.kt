package com.mudlej.mjgallery.feature.editor

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.emoji2.emojipicker.EmojiPickerView
import com.mudlej.mjgallery.design.LocalMjSheetHost
import com.mudlej.mjgallery.media.edit.MarkTextBody
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MarkEmojiSheet(markup: MarkupState, onDismiss: () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val title = stringResource(R.string.editor_mark_emoji)
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val height = (LocalConfiguration.current.screenHeightDp.dp / 2).coerceAtLeast(260.dp)
    val picked by rememberUpdatedState { emoji: String ->
        onDismiss()
        addEmoji(markup, emoji, rtl, locale)
    }
    val host = LocalMjSheetHost.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = false, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = null) {
        host(onDismiss) {
            AndroidView(factory = { context ->
                val theme = if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light
                val themed = ContextThemeWrapper(context, theme)
                themed.applyOverrideConfiguration(Configuration().apply {
                    fontScale = min(context.resources.configuration.fontScale, PICKER_FONT_SCALE)
                })
                EmojiPickerView(themed).apply {
                    accessibilityPaneTitle = title
                    setOnEmojiPickedListener { picked(it.emoji) }
                }
            }, modifier = Modifier.fillMaxWidth().height(height).padding(top = 8.dp).testTag("editor-emoji-picker"))
        }
    }
}

internal fun addEmoji(markup: MarkupState, emoji: String, screenRightToLeft: Boolean, locale: String) {
    val body = MarkTextBody(emoji, typedRightToLeft(emoji, screenRightToLeft), locale)
    markup.model.keepContent(body.encode()) { hash ->
        if (hash == null) return@keepContent
        val recipe = markup.model.state.value.recipe ?: return@keepContent
        markup.add { id -> MarkupEdits.emoji(id, hash, recipe, markup.view, markup.colour.argb) }
    }
}

private const val PICKER_FONT_SCALE = 1.3f
