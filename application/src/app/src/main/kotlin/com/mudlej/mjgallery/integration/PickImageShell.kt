package com.mudlej.mjgallery.integration

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.mudlej.mjgallery.PickRequest
import com.mudlej.mjgallery.R
import com.mudlej.mjgallery.design.MjConnectedChoice
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.feature.browse.AlbumsRoute
import com.mudlej.mjgallery.feature.browse.MediaPick
import com.mudlej.mjgallery.feature.browse.TimelineRoute
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceStore

@Composable
internal fun PickImageShell(
    hiltViewModelFactory: ViewModelProvider.Factory,
    preferences: AppPreferences,
    preferenceStore: PreferenceStore,
    previewRenderer: PreviewRenderer,
    previewPrefetchLifecycle: PreviewPrefetchLifecycle,
    request: PickRequest,
    chosen: List<MediaTile>,
    onToggle: (MediaTile) -> Unit,
    onDone: () -> Unit,
    onPick: (MediaTile) -> Unit,
    onClose: () -> Unit,
) {
    val backStack = rememberNavBackStack(RootKey(RootDestination.TIMELINE))
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = rememberSaveableStateHolder()
    val title = stringResource(when {
        !request.external -> R.string.mj_pick_image_title
        request.multiple -> R.string.mj_pick_items_title
        request.images && !request.videos -> R.string.mj_pick_image_title
        request.videos && !request.images -> R.string.mj_pick_video_title
        else -> R.string.mj_pick_item_title
    })
    val pick = MediaPick(title, onClose, { tile -> if (request.accepts(tile)) { if (request.multiple) onToggle(tile) else onPick(tile) } },
        accepts = request::accepts, selected = chosen.map { it.key }.toSet())
    val labels = listOf(
        stringResource(com.mudlej.mjgallery.design.R.string.design_nav_timeline),
        stringResource(com.mudlej.mjgallery.design.R.string.design_nav_albums),
    )
    val motion = if (preferences.navigationAnimations) fadeIn(tween(PICK_FADE_MILLIS)) togetherWith fadeOut(tween(PICK_FADE_MILLIS))
        else ContentTransform(EnterTransition.None, ExitTransition.None)
    Surface(Modifier.fillMaxSize().testTag("pick-image"), color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.safeDrawing).background(MaterialTheme.colorScheme.surface))
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            NavDisplay(
                backStack = backStack,
                onBack = { backStack.removeLastOrNull() },
                entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<NavKey>(), rememberViewModelStoreNavEntryDecorator<NavKey>()),
                transitionSpec = { motion },
                popTransitionSpec = { motion },
                predictivePopTransitionSpec = { motion },
                entryProvider = entryProvider<NavKey> {
                    entry<RootKey> {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) {
                                tabs.SaveableStateProvider(tab) {
                                    if (tab == 0) TimelineRoute(
                                        hiltViewModelFactory = hiltViewModelFactory,
                                        legacyViewModelStoreOwner = null,
                                        initialPreferences = preferences,
                                        preferenceStore = preferenceStore,
                                        previewRenderer = previewRenderer,
                                        previewPrefetchLifecycle = previewPrefetchLifecycle,
                                        onOpenSettings = {},
                                        pick = pick,
                                    ) else AlbumsRoute(
                                        hiltViewModelFactory = hiltViewModelFactory,
                                        initialPreferences = preferences,
                                        preferenceStore = preferenceStore,
                                        previewRenderer = previewRenderer,
                                        previewPrefetchLifecycle = previewPrefetchLifecycle,
                                        onOpenAlbum = { if (backStack.size == 1) backStack.add(AlbumKey(it)) },
                                        onOpenSettings = {},
                                        layoutRegions = emptyList(),
                                        pick = pick,
                                    )
                                }
                            }
                            MjConnectedChoice(labels, tab, { tab = it },
                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("pick-image-tabs"))
                            if (request.multiple) {
                                Button(
                                    onClick = onDone,
                                    enabled = chosen.isNotEmpty(),
                                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp).testTag("pick-done"),
                                ) {
                                    Text(pluralStringResource(R.plurals.mj_pick_done, chosen.size, chosen.size))
                                }
                            }
                        }
                    }
                    entry<AlbumKey> { key ->
                        TimelineRoute(
                            hiltViewModelFactory = hiltViewModelFactory,
                            legacyViewModelStoreOwner = null,
                            initialPreferences = preferences,
                            preferenceStore = preferenceStore,
                            previewRenderer = previewRenderer,
                            previewPrefetchLifecycle = previewPrefetchLifecycle,
                            onOpenSettings = {},
                            album = key.album,
                            onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
                            pick = pick,
                        )
                    }
                },
            )
        }
        }
    }
}

private const val PICK_FADE_MILLIS = 150
