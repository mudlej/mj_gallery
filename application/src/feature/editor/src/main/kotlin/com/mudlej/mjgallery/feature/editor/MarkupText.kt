package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.MarkTextAlign
import com.mudlej.mjgallery.media.edit.MarkTextBody
import com.mudlej.mjgallery.media.edit.TextLook
import com.mudlej.mjgallery.media.edit.TextMark
import java.text.Bidi

@Stable
internal class MarkTextDraft(
    private val editing: MutableState<Long?>,
    val text: MutableState<String>,
    val font: MutableState<MarkFont>,
    val look: MutableState<TextLook>,
    val align: MutableState<MarkTextAlign>,
    private val place: MutableState<FloatArray?>,
) {
    val open: Boolean get() = editing.value != null
    val id: Long? get() = editing.value?.takeIf { it != NEW }

    val at: ImagePoint? get() = place.value?.let { ImagePoint(it[0], it[1]) }

    fun open(mark: TextMark?, body: String = "", at: ImagePoint? = null) {
        editing.value = mark?.id ?: NEW
        text.value = body
        place.value = at?.let { floatArrayOf(it.x, it.y) }
        if (mark != null) {
            font.value = MarkFont.of(mark.font)
            look.value = mark.look
            align.value = mark.align
        }
    }

    fun close() {
        editing.value = null
    }

    private companion object {
        const val NEW = -1L
    }
}

@Composable
internal fun rememberMarkTextDraft() = MarkTextDraft(
    rememberSaveable { mutableStateOf<Long?>(null) },
    rememberSaveable { mutableStateOf("") },
    rememberSaveable { mutableStateOf(MarkFont.SANS) },
    rememberSaveable { mutableStateOf(TextLook.PLAIN) },
    rememberSaveable { mutableStateOf(MarkTextAlign.CENTER) },
    rememberSaveable { mutableStateOf<FloatArray?>(null) },
)

internal fun typedRightToLeft(text: String, screenRightToLeft: Boolean): Boolean =
    !Bidi(text, if (screenRightToLeft) Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT else Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight()

private fun limited(text: String): String {
    if (text.length <= MarkTextBody.MAX_CHARS) return text
    val cut = text.take(MarkTextBody.MAX_CHARS)
    return if (Character.isHighSurrogate(cut.last())) cut.dropLast(1) else cut
}

@Composable
internal fun MarkTextDialog(markup: MarkupState) {
    val draft = markup.text
    if (!draft.open) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(onDismissRequest = draft::close, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        dismissButton = { TextButton(onClick = draft::close, modifier = Modifier.testTag("editor-text-cancel")) {
            Text(stringResource(R.string.editor_text_cancel))
        } },
        confirmButton = {
            TextButton(enabled = draft.text.value.isNotBlank(), modifier = Modifier.testTag("editor-text-ok"), onClick = {
                val typed = limited(draft.text.value)
                val body = MarkTextBody(typed, typedRightToLeft(typed, rtl), locale)
                val editing = draft.id
                val font = draft.font.value.key
                val look = draft.look.value
                val align = draft.align.value
                val at = draft.at
                draft.close()
                markup.model.keepContent(body.encode()) { hash ->
                    if (hash == null) return@keepContent
                    val recipe = markup.model.state.value.recipe ?: return@keepContent
                    val existing = editing?.let { id -> recipe.marks.firstOrNull { it.id == id } as? TextMark }
                    if (existing != null) {
                        markup.commit { MarkupEdits.replaced(it, existing.copy(body = hash, font = font, look = look, align = align)) }
                    } else markup.add { id ->
                        val crop = recipe.crop
                        val centre = markup.view.fromPicture((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
                        TextMark(id, hash, at ?: ImagePoint(centre.x.toFloat(), centre.y.toFloat()), TEXT_SIZE,
                            markup.colour.argb, font, look, align, recipe.orientation)
                    }
                }
            }) { Text(stringResource(R.string.editor_text_ok)) }
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                var field by remember { mutableStateOf(TextFieldValue(draft.text.value, TextRange(draft.text.value.length))) }
                val family = remember(draft.font.value) { draft.font.value.family }
                OutlinedTextField(field, {
                    field = it.copy(text = limited(it.text))
                    draft.text.value = field.text
                }, Modifier.fillMaxWidth().focusRequester(focus).testTag("editor-text-field"),
                    textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = family),
                    label = { Text(stringResource(R.string.editor_text_field)) }, minLines = 1, maxLines = 4)
                FontGrid(draft.font.value) { draft.font.value = it }
                val looks = listOf(TextLook.PLAIN to R.string.editor_text_plain, TextLook.PLATE to R.string.editor_text_plate,
                    TextLook.OUTLINE to R.string.editor_text_outline)
                Choices(looks, draft.look.value, "editor-text-look", stringResource(R.string.editor_text_look)) { draft.look.value = it }
                val aligns = listOf(MarkTextAlign.START to R.string.editor_text_start, MarkTextAlign.CENTER to R.string.editor_text_center,
                    MarkTextAlign.END to R.string.editor_text_end)
                val icons = listOf(Icons.AutoMirrored.Outlined.FormatAlignLeft, Icons.Outlined.FormatAlignCenter, Icons.AutoMirrored.Outlined.FormatAlignRight)
                CompositionLocalProvider(LocalLayoutDirection provides if (typedRightToLeft(draft.text.value, rtl)) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    Choices(aligns, draft.align.value, "editor-text-align", stringResource(R.string.editor_text_align), icons) { draft.align.value = it }
                }
            }
        })
}

@Composable
private fun FontGrid(chosen: MarkFont, onChoose: (MarkFont) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val fonts = stringResource(R.string.editor_text_font)
    Column(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = fonts }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MarkFont.entries.chunked(FONTS_PER_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { font ->
                    val selected = font == chosen
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (selected) scheme.primary else scheme.surfaceContainerHighest)
                        .selectable(selected, role = Role.RadioButton) { onChoose(font) }.testTag("editor-text-font-${font.name}"),
                        contentAlignment = Alignment.Center) {
                        Text(stringResource(font.label), maxLines = 1, softWrap = false, fontFamily = remember(font) { font.family },
                            style = MaterialTheme.typography.titleMedium, color = if (selected) scheme.onPrimary else scheme.onSurface,
                            autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = MaterialTheme.typography.titleMedium.fontSize))
                    }
                }
                repeat(FONTS_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun <T> Choices(options: List<Pair<T, Int>>, chosen: T, tag: String, group: String, icons: List<ImageVector>? = null,
    onChoose: (T) -> Unit) {
    val names = options.map { stringResource(it.second) }
    SegmentRow(options.mapIndexed { index, (value, _) ->
        Segment(names[index], "", "$tag-$value") {
            if (icons == null) Text(names[index], maxLines = 1) else Icon(icons[index], null, Modifier.size(20.dp))
        }
    }, options.indexOfFirst { it.first == chosen }, { onChoose(options[it].first) },
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = group })
}

private const val FONTS_PER_ROW = 4
private const val TEXT_SIZE = 0.06f
