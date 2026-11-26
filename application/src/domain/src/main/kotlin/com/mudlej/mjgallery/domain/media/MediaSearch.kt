package com.mudlej.mjgallery.domain.media

import java.text.Normalizer
import java.util.Locale

fun searchFold(text: String): String {
    var upper = false
    for (char in text) {
        if (char.code >= 0x80) return foldUnicode(text)
        if (char in 'A'..'Z') upper = true
    }
    if (!upper) return text
    val chars = CharArray(text.length) { index -> text[index].let { if (it in 'A'..'Z') it + 32 else it } }
    return String(chars)
}

internal fun foldUnicode(text: String): String {
    var folded = foldOnce(text)
    repeat(FOLD_ROUNDS - 1) {
        val next = foldOnce(folded)
        if (next == folded) return folded
        folded = next
    }
    return folded
}

private const val FOLD_ROUNDS = 4

private fun foldOnce(text: String): String {
    val cased = Normalizer.normalize(text, Normalizer.Form.NFKD).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
    val folded = StringBuilder(cased.length)
    var index = 0
    while (index < cased.length) {
        val point = cased.codePointAt(index)
        index += Character.charCount(point)
        when {
            dropped(point) -> Unit
            point == 0x0671 -> folded.append('ا')
            point == 0x0649 -> folded.append('ي')
            point == 0x0629 -> folded.append('ه')
            point == 0x03C2 -> folded.append('σ')
            point == 0x0131 -> folded.append('i')
            Character.isDigit(point) -> folded.append('0' + Character.digit(point, 10))
            else -> folded.appendCodePoint(point)
        }
    }
    return folded.toString()
}

private fun dropped(point: Int) = point in 0x0300..0x036F || point in 0x0591..0x05C7 || point in 0x064B..0x065F ||
    point == 0x0670 || point in 0x06D6..0x06ED || point == 0x0640
