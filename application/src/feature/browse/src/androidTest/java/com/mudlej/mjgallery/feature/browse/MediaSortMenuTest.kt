package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.preferences.MediaSortSurface
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaSortMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun menuMarksTheShownOrderAndAChoiceClosesItAndReportsTheNewOrder() {
        val chosen = mutableListOf<Pair<MediaSortField, TimelineDirection>>()
        var field by mutableStateOf(MediaSortField.DATE_TAKEN)
        var direction by mutableStateOf(TimelineDirection.NEWEST_FIRST)
        compose.setContent {
            MjGalleryTheme {
                MediaSortMenu(MediaSortControl(field, direction, MediaSortSurface.ALBUM_CONTENT.fields()) { f, d ->
                    chosen += f to d
                    field = f
                    direction = d
                })
            }
        }
        compose.onNodeWithText("Newest first").assertDoesNotExist()

        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Sort by").assertExists()
        compose.onNodeWithText("Order").assertExists()
        compose.onNodeWithText("Date taken").assertIsSelected()
        listOf("Date added", "Name", "Size").forEach { compose.onNodeWithText(it).assertIsNotSelected() }
        compose.onNodeWithText("Newest first").assertIsSelected()
        compose.onNodeWithText("Oldest first").assertIsNotSelected().performClick()
        compose.onNodeWithText("Oldest first").assertDoesNotExist()

        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Name").performClick()
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Name").assertIsSelected()
        compose.onNodeWithText("A to Z").assertIsSelected()
        compose.onNodeWithText("Z to A").assertIsNotSelected().performClick()

        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Size").performClick()
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Largest first").assertIsSelected()
        compose.onNodeWithText("Smallest first").assertIsNotSelected()
        compose.onNodeWithText("Date added").performClick()
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.onNodeWithText("Newest first").assertIsSelected()
        compose.onNodeWithText("Date added").assertIsSelected().performClick()

        assertEquals(listOf(
            MediaSortField.DATE_TAKEN to TimelineDirection.OLDEST_FIRST,
            MediaSortField.NAME to TimelineDirection.NEWEST_FIRST,
            MediaSortField.NAME to TimelineDirection.OLDEST_FIRST,
            MediaSortField.SIZE to TimelineDirection.NEWEST_FIRST,
            MediaSortField.DATE_ADDED to TimelineDirection.NEWEST_FIRST,
        ), chosen)
    }

    @Test
    fun timelineOffersOnlyTheDateOrdersAndArabicLabelsFollowTheField() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arabic = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) })
        var field by mutableStateOf(MediaSortField.NAME)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides arabic, LocalLayoutDirection provides LayoutDirection.Rtl) {
                MjGalleryTheme {
                    MediaSortMenu(MediaSortControl(field, TimelineDirection.OLDEST_FIRST,
                        if (field == MediaSortField.DATE_TAKEN) MediaSortSurface.TIMELINE.fields()
                        else MediaSortSurface.ALBUM_CONTENT.fields()) { _, _ -> })
                }
            }
        }
        compose.onNodeWithContentDescription("ترتيب").performClick()
        compose.onNodeWithText("الاسم").assertIsSelected()
        compose.onNodeWithText("من ي إلى أ").assertIsSelected()
        compose.onNodeWithText("من أ إلى ي").assertIsNotSelected()
        compose.onNodeWithText("الحجم").assertIsNotSelected()
        compose.onNodeWithText("تاريخ الإضافة").assertIsNotSelected().performClick()

        field = MediaSortField.DATE_TAKEN
        compose.onNodeWithContentDescription("ترتيب").performClick()
        compose.onNodeWithText("تاريخ الالتقاط").assertIsSelected()
        compose.onNodeWithText("تاريخ الإضافة").assertIsNotSelected()
        compose.onNodeWithText("الاسم").assertDoesNotExist()
        compose.onNodeWithText("الحجم").assertDoesNotExist()
        compose.onNodeWithText("الأقدم أولًا").assertIsSelected()
    }

    @Test
    fun dateCorrectionCountsUseEveryArabicPluralForm() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun text(locale: Locale, count: Int): String {
            val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
            return localized.resources.getQuantityString(R.plurals.browse_dates_found, count,
                java.text.NumberFormat.getIntegerInstance(locale).format(count))
        }
        val arabic = Locale.forLanguageTag("ar-u-nu-arab")
        assertEquals("يمكن ترتيب عنصر واحد حسب تاريخ التقاطه", text(arabic, 1))
        assertEquals("يمكن ترتيب عنصرين حسب تاريخ التقاطهما", text(arabic, 2))
        assertEquals("يمكن ترتيب ٣ عناصر حسب تاريخ التقاطها", text(arabic, 3))
        assertEquals("يمكن ترتيب ١١ عنصرًا حسب تاريخ التقاطها", text(arabic, 11))
        assertEquals("يمكن ترتيب ١٠٠ عنصر حسب تاريخ التقاطها", text(arabic, 100))
        assertEquals("1 item can be sorted by the date it was taken", text(Locale.US, 1))
        assertEquals("1,200 items can be sorted by the date they were taken", text(Locale.US, 1_200))
    }
}
