package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumLastVisited
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumJumpBackPromptTest {
    @get:Rule val compose = createComposeRule()
    private val fixture = TimelineScreenFixture(compose)
    private val album = AlbumId("external_primary", "Pictures/Trip/")
    private val values = (0 until 90).map { fixture.item(it + 1L, it) }
    private val state = mutableStateOf(fixture.content(itemCount = 90))
    private var jumped: TimelinePosition? = null

    @Test fun yesJumpsToTheItemAndCentresIt() {
        val store = Store(values[79].position)
        show(store)
        compose.waitUntil(5_000) { exists(ENGLISH_MESSAGE) }
        compose.onNodeWithContentDescription("80, item 80 of 90", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Yes").performClick()
        compose.waitUntil(5_000) { !exists(ENGLISH_MESSAGE) && state.value.settledPlacement == null }
        assertEquals(values[79].position, jumped)
        compose.onNodeWithContentDescription("80, item 80 of 90", substring = true).assertIsDisplayed()
    }

    @Test fun theCloseButtonDismissesWithoutJumping() {
        show(Store(values[79].position))
        compose.waitUntil(5_000) { exists(ENGLISH_MESSAGE) }
        compose.onNodeWithContentDescription("Dismiss").performClick()
        compose.waitUntil(5_000) { !exists(ENGLISH_MESSAGE) }
        assertNull(jumped)
        compose.onNodeWithContentDescription("1, item 1 of 90", substring = true).assertIsDisplayed()
    }

    @Test fun itLeavesByItselfAfterFiveSeconds() {
        show(Store(values[79].position))
        compose.waitUntil(5_000) { exists(ENGLISH_MESSAGE) }
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(4_500)
        compose.onNodeWithText(ENGLISH_MESSAGE).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_500)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(2_000) { !exists(ENGLISH_MESSAGE) }
        assertNull(jumped)
    }

    @Test fun anItemAlreadyOnScreenIsNotOffered() {
        val store = Store(values[1].position)
        show(store)
        compose.waitUntil(5_000) { store.finds == 1 }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(ENGLISH_MESSAGE).assertDoesNotExist()
    }

    @Test fun recreationDoesNotOfferAgain() {
        val store = Store(values[79].position)
        val restoration = show(store)
        compose.waitUntil(5_000) { exists(ENGLISH_MESSAGE) }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(ENGLISH_MESSAGE).assertDoesNotExist()
        assertEquals(1, store.finds)
    }

    @Test fun arabicOffersInArabicRightToLeftAndYesJumps() {
        val arabic = Locale.forLanguageTag("ar")
        val resources = localized(arabic)
        val message = resources.getString(R.string.browse_jump_back_message)
        show(Store(values[79].position), arabic, LayoutDirection.Rtl)
        compose.waitUntil(5_000) { exists(message) }
        compose.onNodeWithText(resources.getString(R.string.browse_jump_back_yes)).performClick()
        compose.waitUntil(5_000) { !exists(message) && state.value.settledPlacement == null }
        assertEquals(values[79].position, jumped)
        compose.onNodeWithContentDescription(resources.getString(R.string.browse_timeline_item_position, "80", 80, 90),
            substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun show(store: Store, locale: Locale = Locale.US, direction: LayoutDirection = LayoutDirection.Ltr): StateRestorationTester {
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        val visible = TimelineVisibleMedia()
        val callbacks = fixture.callbacks(acknowledged = { state.value = state.value.copy(settledPlacement = null) })
            .copy(visibleMedia = visible)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val current = state.value
            val items = remember(current.generationIdentity) {
                flowOf(PagingData.from(values.map { TimelinePagingItem(current.generationIdentity, it) }))
            }.collectAsLazyPagingItems()
            val snackbar = remember { SnackbarHostState() }
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(locale) }
            val context = LocalContext.current.createConfigurationContext(configuration)
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalConfiguration provides configuration,
                LocalContext provides context, LocalResources provides context.resources, LocalLayoutDirection provides direction) {
                MjGalleryTheme {
                    Box(Modifier.size(360.dp, 500.dp)) {
                        TimelineScreen(current, items, current.generationIdentity, GRID, callbacks, EMPTY_PREVIEW, EMPTY_PREFETCH,
                            Modifier.fillMaxSize())
                        MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                        AlbumJumpBackPrompt(model, album, visible, snackbar, null) { position ->
                            jumped = position
                            val ordinal = values.indexOfFirst { it.position == position }
                            state.value = state.value.copy(settledPlacement = TimelineSettledPlacement(2,
                                TimelinePlacementTarget(position, ordinal, REVISION), 0, viewerReturn = true))
                        }
                    }
                }
            }
        }
        return restoration
    }

    private fun exists(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun localized(locale: Locale) = InstrumentationRegistry.getInstrumentation().targetContext.let { context ->
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) }).resources
    }

    private class Store(private val stored: TimelinePosition?) : AlbumLastVisited {
        @Volatile var finds = 0
        override suspend fun record(album: AlbumId, position: TimelinePosition) = Unit
        override suspend fun find(album: AlbumId): TimelinePosition? { finds++; return stored }
    }

    private companion object {
        const val ENGLISH_MESSAGE = "Jump back to the last visited item?"
    }
}
