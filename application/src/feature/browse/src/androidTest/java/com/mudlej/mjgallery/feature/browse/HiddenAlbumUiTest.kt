package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.HiddenAlbum
import com.mudlej.mjgallery.library.HiddenMediaItem
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HiddenAlbumUiTest {
    @get:Rule val compose = createComposeRule()

    private val trips = AlbumId("external_primary", "Pictures/Trips/")
    private val empty = AlbumId("external_primary", "Pictures/Empty/")
    private val camera = AlbumId("external_primary", "DCIM/Camera/")

    @Test
    fun hiddenAlbumsComeFirstAndOpenWhileItemsKeepTheirGroups() {
        val opened = mutableListOf<AlbumId>()
        val content = HiddenState.Ready(
            listOf(HiddenAlbum(trips, 3, tile(1)), HiddenAlbum(empty, 0, null)),
            listOf(HiddenMediaItem(tile(2), camera)),
        )
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.fillMaxSize()) {
                    HiddenGrid(content, emptyMap(), PreviewRenderer { _, _ -> }, { _, _, _, _, _ -> }, 4f, null, { _, _ -> },
                        onOpenAlbum = opened::add, Modifier.fillMaxSize())
                }
            }
        }
        compose.onNodeWithText("Albums").assertIsDisplayed()
        compose.onNodeWithText("3 items").assertIsDisplayed()
        compose.onNodeWithText("Moved or renamed").assertIsDisplayed()
        compose.onNodeWithContentDescription(", Moved or renamed,", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Items").assertIsDisplayed()
        compose.onNodeWithText("Camera").assertIsDisplayed()
        compose.onNodeWithTag(empty.hiddenTag()).performClick()
        compose.runOnIdle { assertEquals(listOf(empty), opened) }
    }

    @Test
    fun hideAndUnhideAlbumAskWithTheNameAndCount() {
        var confirmed = 0
        var dismissed = 0
        compose.setContent {
            MjGalleryTheme {
                HideAlbumConfirmation(AlbumChangeRequest(trips, "Trips", 4), null, onDismiss = { dismissed++ }) { confirmed++ }
            }
        }
        compose.onNodeWithText("Hide Trips?").assertIsDisplayed()
        compose.onNodeWithText("Its 4 items, and anything added to it later, will only be visible in Hidden.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("hide-album-confirm").performClick()
        compose.runOnIdle { assertEquals(1 to 1, confirmed to dismissed) }
    }

    @Test
    fun hidingAPinnedAlbumSaysSoAndTheBoxRemovesThePin() {
        val choices = mutableListOf<Boolean>()
        compose.setContent {
            MjGalleryTheme { HideAlbumConfirmation(AlbumChangeRequest(trips, "Trips", 4), AlbumMarks.SHORTCUT, onDismiss = {}) { choices += it } }
        }
        compose.onNodeWithText("This album's folder has a shortcut in Folders.").assertIsDisplayed()
        compose.onNodeWithText("Remove shortcut").assertIsDisplayed()
        compose.onNodeWithTag("hide-album-confirm").performClick()
        compose.onNodeWithTag("pin-guard-remove").performClick()
        compose.onNodeWithTag("hide-album-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf(false, true), choices) }
    }

    @Test
    fun aLongAlbumNameInLargeTextStillLeavesTheBoxReachable() {
        val choices = mutableListOf<Boolean>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density * 1.5f, 2f)) {
                MjGalleryTheme {
                    HideAlbumConfirmation(AlbumChangeRequest(trips, "a".repeat(255), 4), AlbumMarks.PIN, onDismiss = {}) { choices += it }
                }
            }
        }
        compose.onNodeWithTag("pin-guard-remove").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("hide-album-confirm").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(true), choices) }
    }

    @Test
    fun unhideAlbumAsksWithTheNameAndCount() {
        var confirmed = 0
        compose.setContent {
            MjGalleryTheme { UnhideAlbumConfirmation(AlbumChangeRequest(trips, "Trips", 1), onDismiss = {}) { confirmed++ } }
        }
        compose.onNodeWithText("Unhide Trips?").assertIsDisplayed()
        compose.onNodeWithText("Its 1 item shows again in the Timeline and Albums.").assertIsDisplayed()
        compose.onNodeWithTag("unhide-album-confirm").performClick()
        compose.runOnIdle { assertEquals(1, confirmed) }
    }

    @Test
    fun unhidingAnAlbumWhoseItemsStayHiddenSaysOnlyTheAlbumReturns() {
        compose.setContent {
            MjGalleryTheme { UnhideAlbumConfirmation(AlbumChangeRequest(trips, "Trips", 0), onDismiss = {}) {} }
        }
        compose.onNodeWithText("Unhide Trips?").assertIsDisplayed()
        compose.onNodeWithText("It shows again in Albums, with anything added to it later.").assertIsDisplayed()
    }

    @Test
    fun anOpenedHiddenAlbumHasDayHeadersAndTheScrollHandleOfAnAlbumPage() {
        val zone = ZoneId.systemDefault()
        val newest = LocalDate.now(zone).minusDays(10)
        val items = (0 until 240).map { index ->
            dated(index + 1L, newest.minusDays(index / 8L).atTime(12, 0).atZone(zone).toInstant().toEpochMilli())
        }
        val oldest = newest.minusDays(29).toEpochDay()
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.fillMaxSize()) {
                    HiddenAlbumGrid(items, { _, _, _, _, modifier -> Box(modifier) }, { TimelineGridColumnChoice.FOUR }, null, { _, _ -> }, Modifier.fillMaxSize())
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-day:${newest.toEpochDay()}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        compose.onAllNodesWithTag("timeline-day:$oldest").assertCountEquals(0)

        compose.onNodeWithTag("timeline-scroll-handle").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }

        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-day:$oldest").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("240.jpg", substring = true).assertIsDisplayed()
    }

    @Test
    fun aHiddenAlbumOpensWithMoreThanFiveColumns() {
        val items = (0 until 240).map { dated(it + 1L, 1_700_000_000_000L) }
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(411.dp).fillMaxHeight()) {
                    HiddenAlbumGrid(items, { _, _, _, _, modifier -> Box(modifier) }, { TimelineGridColumnChoice.SIX }, null, { _, _ -> }, Modifier.fillMaxSize())
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-row:6").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aViewerReturnInsideAHiddenAlbumPlacesTheItemAndNewContentKeepsTheView() {
        val day = 86_400_000L
        val base = LocalDate.now(ZoneId.systemDefault()).minusDays(400).toEpochDay() * day
        val items = mutableStateOf((0 until 300).map { dated(it + 1L, base + (300 - it) * day / 3) })
        val placed = mutableListOf<Pair<String, Boolean>>()
        val target = items.value[250]
        var request by mutableStateOf<ViewerReturnRequest?>(null)
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.fillMaxSize()) {
                    HiddenAlbumGrid(items.value, { _, _, _, _, modifier -> Box(modifier) }, { TimelineGridColumnChoice.FOUR }, request, { r, exact -> placed += r.id to exact }, Modifier.fillMaxSize())
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
        request = ViewerReturnRequest("r1", MediaCollection(MediaCollectionMembership.Hidden(trips)),
            TimelinePosition(target.timelineInstant, target.dateAdded, target.key))
        compose.waitUntil(5_000) { placed.isNotEmpty() }
        assertEquals(listOf("r1" to true), placed)
        compose.onNodeWithContentDescription(target.displayName, substring = true).assertIsDisplayed()
        val before = compose.onNodeWithContentDescription(target.displayName, substring = true).fetchSemanticsNode().boundsInRoot

        items.value = listOf(dated(1_000, base + 400 * day)) + items.value.filterNot { it.key.mediaStoreId in setOf(3L, 4L) }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("${target.displayName}, item 250 of 299", substring = true)
            .fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before.top, compose.onNodeWithContentDescription(target.displayName, substring = true)
            .fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun aHiddenAlbumWithNoItemsSaysItMovedInArabicToo() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) })
        assertEquals("نُقل أو أُعيدت تسميته", arabic.getString(R.string.browse_hidden_album_moved))
        assertTrue(arabic.getString(R.string.browse_hidden_album_moved_message).contains("المخفية"))
    }

    @Test
    fun arabicAlbumMessagesHaveEveryPluralForm() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) })
        listOf(R.plurals.browse_confirm_hide_album_message, R.plurals.browse_confirm_unhide_album_message).forEach { plural ->
            val forms = listOf(0, 1, 2, 3, 11, 100).map { arabic.resources.getQuantityString(plural, it, it.toString(), "المخفية") }
            assertEquals(6, forms.toSet().size)
        }
    }

    private fun dated(id: Long, instant: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id)
        .getOrNull()), "$id.jpg", "image/jpeg", 10, 10, 0, instant, id, 1, 1)

    private fun tile(id: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 10, 10, 0, id, id, 1, 1)
}
