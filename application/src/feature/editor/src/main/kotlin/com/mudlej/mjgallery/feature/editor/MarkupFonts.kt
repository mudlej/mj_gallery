package com.mudlej.mjgallery.feature.editor

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.FontRes
import androidx.annotation.StringRes
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.mudlej.mjgallery.media.edit.MarkFonts
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

internal enum class MarkFont(val key: String, @StringRes val label: Int, @FontRes val resource: Int? = null) {
    SANS(MarkFonts.SANS, R.string.editor_font_sans),
    SERIF(MarkFonts.SERIF, R.string.editor_font_serif),
    MONOSPACE(MarkFonts.MONOSPACE, R.string.editor_font_monospace),
    RUBIK("rubik", R.string.editor_font_rubik, com.mudlej.mjgallery.design.R.font.rubik),
    HANDWRITING("homemade_apple", R.string.editor_font_handwriting, R.font.editor_homemade_apple),
    SLAB("roboto_slab", R.string.editor_font_slab, R.font.editor_roboto_slab),
    NASKH("noto_naskh_arabic", R.string.editor_font_naskh, R.font.editor_noto_naskh_arabic);

    val family: FontFamily get() = when (this) {
        SANS -> FontFamily.SansSerif
        SERIF -> FontFamily.Serif
        MONOSPACE -> FontFamily.Monospace
        else -> resource?.let { FontFamily(Font(it)) } ?: FontFamily.Default
    }

    companion object {
        fun of(key: String): MarkFont = entries.firstOrNull { it.key == key } ?: SANS
    }
}

@Singleton
internal class EditorMarkFonts @Inject constructor(@ApplicationContext private val context: Context) : MarkFonts {
    private val loaded = HashMap<String, Typeface?>()

    @Synchronized
    override fun typeface(name: String): Typeface? = loaded.getOrPut(name) {
        MarkFont.entries.firstOrNull { it.key == name }?.resource?.let { runCatching { context.resources.getFont(it) }.getOrNull() }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class MarkFontsModule {
    @Binds abstract fun markFonts(fonts: EditorMarkFonts): MarkFonts
}
