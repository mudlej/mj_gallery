package com.mudlej.mjgallery.domain.media

import java.util.Locale
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class MediaSearchTest {
    @Test
    fun `names fold to one locale independent key`() {
        VECTORS.forEach { (name, folded) -> assertEquals(folded, searchFold(name), name) }
    }

    @Test
    fun `folding a folded name changes nothing`() {
        VECTORS.forEach { (name, folded) -> assertEquals(folded, searchFold(searchFold(name)), name) }
    }

    @Test
    fun `capital sharp s folds to the same key as its stored name`() {
        assertEquals("gross", searchFold("GROẞ"))
        assertEquals("gross.jpg", searchFold("GROẞ.jpg"))
        assertEquals("gross", searchFold("groß"))
    }

    @Test
    fun `every code point folds to a fixpoint alone and between letters`() {
        val failures = mutableListOf<String>()
        var point = 0
        while (point <= Character.MAX_CODE_POINT) {
            if (point !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code) {
                val alone = String(Character.toChars(point))
                for (text in listOf(alone, "a${alone}b")) {
                    val once = searchFold(text)
                    if (searchFold(once) != once && failures.size < 20) failures += "U+%04X".format(point)
                }
            }
            point++
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun `the device locale never changes a key`() {
        val previous = Locale.getDefault()
        try {
            listOf("tr", "az", "ar", "el", "de").forEach { tag ->
                Locale.setDefault(Locale.forLanguageTag(tag))
                VECTORS.forEach { (name, folded) -> assertEquals(folded, searchFold(name), "$tag $name") }
            }
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `the ascii fast path agrees with the full fold`() {
        (0 until 0x80).map { it.toChar().toString() }.forEach { assertEquals(foldUnicode(it), searchFold(it), "U+${it[0].code}") }
        val random = Random(22)
        repeat(2_000) {
            val text = String(CharArray(random.nextInt(0, 40)) { random.nextInt(0, 0x80).toChar() })
            assertEquals(foldUnicode(text), searchFold(text), text)
        }
    }

    @Test
    fun `a lowercase ascii name is returned as it is`() {
        val name = "img_2023.jpg"
        assertSame(name, searchFold(name))
    }

    @Test
    fun `lone surrogates fold without failing`() {
        listOf("\uD83D", "a\uDE00b", "\uDE00\uD83D", "IMG\uD83D").forEach { searchFold(it) }
        assertEquals("img\uD83D", searchFold("IMG\uD83D"))
    }

    private companion object {
        val VECTORS = listOf(
            "IMG_2023.JPG" to "img_2023.jpg",
            "Été" to "ete",
            "ÉTÉ_100%.jpg" to "ete_100%.jpg",
            "Straße" to "strasse",
            "GROẞ" to "gross",
            "STRASSE" to "strasse",
            "İstanbul" to "istanbul",
            "ISTANBUL" to "istanbul",
            "ıstanbul" to "istanbul",
            "أحمد" to "احمد",
            "ٱحمد" to "احمد",
            "إيمان" to "ايمان",
            "آمنة" to "امنه",
            "مؤمن" to "مومن",
            "رائد" to "رايد",
            "مَكَّة" to "مكه",
            "مستشفى" to "مستشفي",
            "صـــورة" to "صوره",
            "٢٠٢٣" to "2023",
            "ﬁle" to "file",
            "ΟΔΟΣ" to "οδοσ",
            "οδός" to "οδοσ",
            "ПрИвЕт" to "привет",
            "ＩＭＧ" to "img",
            "कु" to "कु",
            "" to "",
        )
    }
}
