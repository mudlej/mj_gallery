package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryResume
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal fun memoryTestTile(id: Long) = MediaTile(
    requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
    "$id.jpg", "image/jpeg", 4000, 3000, 0, 0, 0, 1, 1,
)

class MemoryPresentationTest {
    @Test
    fun `a phone shows two portrait cards per row`() {
        val spec = memoryGridSpec(360f)

        assertEquals(2, spec.columns)
        assertEquals(158f, spec.cardWidthDp, 0.01f)
        assertEquals(158f * 4f / 3f, spec.cardHeightDp, 0.01f)
        assertEquals(2, memoryGridSpec(412f).columns)
        assertEquals(2, memoryGridSpec(280f).columns)
    }

    @Test
    fun `wider regions fit as many cards as stay within the maximum width`() {
        val medium = memoryGridSpec(600f)
        assertEquals(3, medium.columns)
        assertEquals(181.33f, medium.cardWidthDp, 0.01f)

        val expanded = memoryGridSpec(840f)
        assertEquals(4, expanded.columns)
        assertEquals(193f, expanded.cardWidthDp, 0.01f)
        assertEquals(193f * 4f / 3f, expanded.cardHeightDp, 0.01f)
    }

    @Test
    fun `cards stay between about 140 and 220 dp wide`() {
        for (width in 360..2400 step 8) {
            val card = memoryGridSpec(width.toFloat()).cardWidthDp
            assertTrue(card in 140f..220f, "width $width gave $card")
        }
    }

    @Test
    fun `an album path is isolated left to right and a root has none`() {
        assertEquals("\u2066\u2068DCIM\u2069/\u2068Camera\u2069\u2069", memoryAlbumPath(AlbumId("external_primary", "DCIM/Camera/")))
        assertEquals(
            "\u2066\u2068Pictures\u2069/\u2068رحلة\u2069/\u2068صور\u2069\u2069",
            memoryAlbumPath(AlbumId("external_primary", "Pictures/رحلة/صور/")),
        )
        assertNull(memoryAlbumPath(AlbumId("external_primary", "")))
    }

    @Test
    fun `an unfinished memory wins over a seen one`() {
        assertEquals(MemoryMark.NONE, card().mark())
        assertEquals(MemoryMark.SEEN, card(seen = true).mark())
        assertEquals(MemoryMark.CONTINUE, card(seen = true, resumeOrdinal = 3).mark())
    }

    @Test
    fun `progress counts the item being resumed`() {
        assertNull(card().progressFraction())
        assertNull(card().resumeItemNumber())
        assertEquals(4, card(resumeOrdinal = 3).resumeItemNumber())
        assertEquals(4f / 9f, card(resumeOrdinal = 3).progressFraction())
        assertEquals(9, card(resumeOrdinal = 20).resumeItemNumber())
        assertEquals(1f, card(resumeOrdinal = 20).progressFraction())
    }

    @Test
    fun `unfilled progress tracks reach three to one against their scrims on bright media`() {
        assertTrue(progressContrast(MEMORY_CARD_SCRIM_ALPHA, MEMORY_CARD_PROGRESS_TRACK_ALPHA) >= 3.0)
        assertTrue(progressContrast(MEMORY_STORY_TOP_SCRIM_ALPHA, MEMORY_STORY_PROGRESS_TRACK_ALPHA) >= 3.0)
    }

    @Test
    fun `a half year milestone has its own plural in both languages`() {
        assertEquals(MemoryMilestoneUnit.entries.size, MemoryMilestoneUnit.entries.map { it.agoPlural() }.toSet().size)
        assertEquals(R.plurals.memories_half_years_ago, MemoryMilestoneUnit.HALF_YEARS.agoPlural())
        assertEquals(
            mapOf("one" to "1.5 years ago", "other" to "%1\$s.5 years ago"),
            plurals("values", "memories_half_years_ago"),
        )
        assertEquals(
            mapOf(
                "zero" to "قبل %1\$s سنة ونصف",
                "one" to "قبل سنة ونصف",
                "two" to "قبل سنتين ونصف",
                "few" to "قبل %1\$s سنوات ونصف",
                "many" to "قبل %1\$s سنة ونصف",
                "other" to "قبل %1\$s سنة ونصف",
            ),
            plurals("values-ar", "memories_half_years_ago"),
        )
    }

    private fun plurals(folder: String, name: String): Map<String, String> {
        val document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(java.io.File("src/main/res/$folder/strings.xml"))
        val nodes = document.getElementsByTagName("plurals")
        val plural = (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.single { it.getAttribute("name") == name }
        val items = plural.getElementsByTagName("item")
        return (0 until items.length).map { items.item(it) as org.w3c.dom.Element }.associate { it.getAttribute("quantity") to it.textContent }
    }

    private fun progressContrast(scrimAlpha: Float, trackAlpha: Float): Double {
        val backdrop = 1.0 - scrimAlpha.toDouble()
        val track = trackAlpha.toDouble() + (1.0 - trackAlpha.toDouble()) * backdrop
        val dark = relativeLuminance(backdrop)
        val light = relativeLuminance(track)
        return (maxOf(dark, light) + 0.05) / (minOf(dark, light) + 0.05)
    }

    private fun relativeLuminance(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun card(seen: Boolean = false, resumeOrdinal: Int? = null) = MemoryCard(
        cohort = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.YEARS, 1), 20_000, "UTC"),
        count = 9,
        cover = memoryTestTile(1),
        start = memoryTestTile(1),
        seen = seen,
        resume = resumeOrdinal?.let { MemoryResume(memoryTestTile(1).key, it, 0, memoryTestTile(1)) },
    )
}
