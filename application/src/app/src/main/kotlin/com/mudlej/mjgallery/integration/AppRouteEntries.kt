package com.mudlej.mjgallery.integration

import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import com.mudlej.mjgallery.BuildConfig
import com.mudlej.mjgallery.R
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.feature.browse.AlbumsRoute
import com.mudlej.mjgallery.feature.browse.FoldersRoute
import com.mudlej.mjgallery.feature.browse.TimelineRoute
import com.mudlej.mjgallery.feature.memories.MemoriesRoute
import com.mudlej.mjgallery.feature.settings.AboutRoute
import com.mudlej.mjgallery.feature.settings.SettingsPageRoute
import com.mudlej.mjgallery.feature.settings.DiagnosticExportRoute
import com.mudlej.mjgallery.feature.settings.DiagnosticsRoute
import com.mudlej.mjgallery.feature.settings.LicenseDetailsRoute
import com.mudlej.mjgallery.feature.settings.LicensesRoute
import com.mudlej.mjgallery.feature.settings.SettingsBackNavigation
import com.mudlej.mjgallery.feature.settings.SettingsHubDestination
import com.mudlej.mjgallery.feature.settings.SettingsHubRoute
import com.mudlej.mjgallery.feature.settings.SettingsNavigationResult
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.SettingsPageKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.FavoritesKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SearchKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceStore

internal class AppRouteInputs(
    val activity: AppCompatActivity,
    val factory: ViewModelProvider.Factory,
    val initialPreferences: AppPreferences,
    val preferences: PreferenceStore,
    val preview: PreviewRenderer,
    val prefetch: PreviewPrefetchLifecycle,
    val viewer: ViewerNavigation,
    val hiddenUnlocked: Boolean,
    val rootRegions: List<MjRootLayoutRegion>,
    val folderRegions: List<MjRootLayoutRegion>,
    val deferredMediaAccessAvailable: Boolean,
    val requestDeferredMediaAccess: () -> Unit,
    val navigate: (AppNavKey) -> Unit,
    val pop: (((Boolean) -> Unit)?) -> Unit,
    val resolveFolder: (FolderId?, (Boolean) -> Unit) -> Unit,
    val visible: (AppNavKey) -> Boolean = { true },
    val onSelectionChanged: (AppNavKey, Boolean) -> Unit = { _, _ -> },
    val onSearchActiveChanged: (AppNavKey, Boolean) -> Unit = { _, _ -> },
    val onShare: (List<com.mudlej.mjgallery.domain.media.MediaTile>) -> Unit = {},
    val onMutation: (com.mudlej.mjgallery.library.MutationAction, List<com.mudlej.mjgallery.domain.media.MediaTile>) -> Unit = { _, _ -> },
    val onTransfer: com.mudlej.mjgallery.feature.browse.MediaTransferAction? = null,
    val onHide: com.mudlej.mjgallery.feature.browse.MediaHideAction? = null,
    val onHideAlbum: com.mudlej.mjgallery.feature.browse.AlbumHideAction? = null,
    val onDetails: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    val onLock: com.mudlej.mjgallery.feature.browse.MediaLockAction? = null,
    val onFavorite: com.mudlej.mjgallery.feature.browse.MediaFavoriteAction? = null,
    val proposedFolder: FolderId? = null,
    val newFolderAction: @Composable (FolderId) -> Unit = {},
)

@Composable
internal fun appRouteEntries(backStack: List<AppNavKey>, inputs: AppRouteInputs): List<NavEntry<AppNavKey>> {
    val provider = entryProvider<AppNavKey> {
        entry<RootKey> { root ->
            RootFeatureRoute(
                destination = root.destination,
                deferredMediaAccessAvailable = inputs.deferredMediaAccessAvailable,
                timelineContent = {
                    TimelineRoute(
                        hiltViewModelFactory = inputs.factory,
                        legacyViewModelStoreOwner = inputs.activity,
                        initialPreferences = inputs.initialPreferences,
                        preferenceStore = inputs.preferences,
                        previewRenderer = inputs.preview,
                        previewPrefetchLifecycle = inputs.prefetch,
                        onOpenSettings = { inputs.navigate(SettingsKey) },
                        layoutRegions = inputs.rootRegions,
                        renderIdentityMarkers = BuildConfig.BUILD_TYPE == "benchmark",
                        onOpenMedia = inputs.viewer.open,
                        visible = inputs.visible(root),
                        onSelectionChanged = { inputs.onSelectionChanged(root, it) },
                        onShare = inputs.onShare,
                        onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onFavorite = inputs.onFavorite,
                        viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(root) },
                        onViewerReturnPlaced = inputs.viewer.returnPlaced,
                        onOpenSearch = { inputs.navigate(SearchKey) },
                    )
                },
                albumsContent = {
                    AlbumsRoute(
                        hiltViewModelFactory = inputs.factory,
                        initialPreferences = inputs.initialPreferences,
                        preferenceStore = inputs.preferences,
                        previewRenderer = inputs.preview,
                        previewPrefetchLifecycle = inputs.prefetch,
                        onOpenAlbum = { inputs.navigate(AlbumKey(it)) },
                        onOpenSettings = { inputs.navigate(SettingsKey) },
                        layoutRegions = inputs.rootRegions,
                        onHideAlbum = inputs.onHideAlbum,
                        onLock = inputs.onLock,
                        onOpenSearch = { inputs.navigate(SearchKey) },
                    )
                },
                foldersContent = {
                    FoldersRoute(
                        folder = null,
                        hiltViewModelFactory = inputs.factory,
                        initialPreferences = inputs.initialPreferences,
                        preferenceStore = inputs.preferences,
                        previewRenderer = inputs.preview,
                        previewPrefetchLifecycle = inputs.prefetch,
                        onOpenFolder = { inputs.navigate(FolderKey(it)) },
                        onOpenShortcut = { inputs.navigate(FolderKey(it, fromShortcut = true)) },
                        onBack = { inputs.pop(null) },
                        onOpenSettings = { inputs.navigate(SettingsKey) },
                        onResolveFolder = inputs.resolveFolder,
                        layoutRegions = inputs.rootRegions,
                        onOpenMedia = inputs.viewer.open,
                        visible = inputs.visible(root),
                        onSelectionChanged = { inputs.onSelectionChanged(root, it) },
                        onShare = inputs.onShare,
                        onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onFavorite = inputs.onFavorite,
                        viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(root) },
                        onViewerReturnPlaced = inputs.viewer.returnPlaced,
                        onOpenSearch = { inputs.navigate(SearchKey) },
                    )
                },
                trashContent = {
                    com.mudlej.mjgallery.feature.browse.TrashRoute(
                        hiltViewModelFactory = inputs.factory,
                        layoutRegions = inputs.rootRegions,
                        previewRenderer = inputs.preview,
                        onOpenSettings = { inputs.navigate(SettingsKey) },
                        onOpenMedia = inputs.viewer.open,
                        visible = inputs.visible(root),
                        onSelectionChanged = { inputs.onSelectionChanged(root, it) },
                        onMutation = inputs.onMutation,
                        onSearchActiveChanged = { inputs.onSearchActiveChanged(root, it) },
                        viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(root) },
                        onViewerReturnPlaced = inputs.viewer.returnPlaced,
                    )
                },
                memoriesContent = {
                    val focus: AlbumFocusViewModel = viewModel(viewModelStoreOwner = inputs.activity, factory = inputs.factory)
                    val stories = rememberMemoryStoryNavigation(inputs.activity, inputs.factory,
                        onOpenFavorites = { inputs.navigate(FavoritesKey) }) { focus.request(it.album, it.position) }
                    MemoriesRoute(
                        hiltViewModelFactory = inputs.factory,
                        previewRenderer = inputs.preview,
                        onOpenMemory = stories.openMemory,
                        onOpenFavorites = { inputs.navigate(FavoritesKey) },
                        onPlayFavorites = stories.playFavorites,
                        onOpenSettings = { inputs.navigate(SettingsKey) },
                        layoutRegions = inputs.rootRegions,
                    )
                },
                onRequestDeferredMediaAccess = inputs.requestDeferredMediaAccess,
                onOpenSettings = { inputs.navigate(SettingsKey) },
                layoutRegions = inputs.rootRegions,
            )
        }
        entry<AlbumKey> { key ->
            val focus: AlbumFocusViewModel = viewModel(viewModelStoreOwner = inputs.activity, factory = inputs.factory)
            val target = rememberSaveable { mutableStateOf(focus.take(key.album)) }.value
            TimelineRoute(
                hiltViewModelFactory = inputs.factory,
                legacyViewModelStoreOwner = null,
                initialPreferences = inputs.initialPreferences,
                preferenceStore = inputs.preferences,
                previewRenderer = inputs.preview,
                previewPrefetchLifecycle = inputs.prefetch,
                onOpenSettings = { inputs.navigate(SettingsKey) },
                renderIdentityMarkers = BuildConfig.BUILD_TYPE == "benchmark",
                onOpenMedia = inputs.viewer.open,
                visible = inputs.visible(key),
                onSelectionChanged = { inputs.onSelectionChanged(key, it) },
                onShare = inputs.onShare,
                onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onFavorite = inputs.onFavorite,
                viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(key) },
                onViewerReturnPlaced = inputs.viewer.returnPlaced,
                album = key.album,
                onBack = { inputs.pop(null) },
                onHideAlbum = inputs.onHideAlbum?.let { hide -> { album, removal -> inputs.pop { hide(album, removal) } } },
                focus = remember(target) { target?.let(::decodeAlbumOpen)?.position },
            )
        }
        entry<FolderKey> { key ->
            FoldersRoute(
                folder = key.folder,
                retainEmpty = inputs.proposedFolder == key.folder,
                additionalActions = { inputs.newFolderAction(key.folder) },
                hiltViewModelFactory = inputs.factory,
                initialPreferences = inputs.initialPreferences,
                preferenceStore = inputs.preferences,
                previewRenderer = inputs.preview,
                previewPrefetchLifecycle = inputs.prefetch,
                onOpenFolder = { inputs.navigate(FolderKey(it)) },
                onBack = { inputs.pop(null) },
                onOpenSettings = { inputs.navigate(SettingsKey) },
                onResolveFolder = inputs.resolveFolder,
                onOpenMedia = inputs.viewer.open,
                visible = inputs.visible(key),
                onSelectionChanged = { inputs.onSelectionChanged(key, it) },
                onShare = inputs.onShare,
                onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onFavorite = inputs.onFavorite,
                viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(key) },
                onViewerReturnPlaced = inputs.viewer.returnPlaced,
                layoutRegions = inputs.folderRegions,
            )
        }
        entry<SearchKey> { key ->
            com.mudlej.mjgallery.feature.browse.SearchRoute(
                hiltViewModelFactory = inputs.factory,
                initialPreferences = inputs.initialPreferences,
                preferenceStore = inputs.preferences,
                previewRenderer = inputs.preview,
                onBack = { inputs.pop(null) },
                onOpenAlbum = { inputs.navigate(AlbumKey(it)) },
                onOpenFolder = { inputs.navigate(FolderKey(it)) },
                onOpenMedia = inputs.viewer.open,
                viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(key) },
                onViewerReturnPlaced = inputs.viewer.returnPlaced,
                visible = inputs.visible(key),
                onSelectionChanged = { inputs.onSelectionChanged(key, it) },
                onShare = inputs.onShare,
                onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onOpenFavorites = { inputs.navigate(FavoritesKey) },
                onFavorite = inputs.onFavorite,
            )
        }
        entry<FavoritesKey> { key ->
            com.mudlej.mjgallery.feature.browse.FavoritesRoute(
                hiltViewModelFactory = inputs.factory,
                initialPreferences = inputs.initialPreferences,
                preferenceStore = inputs.preferences,
                previewRenderer = inputs.preview,
                onBack = { inputs.pop(null) },
                onOpenMedia = inputs.viewer.open,
                viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(key) },
                onViewerReturnPlaced = inputs.viewer.returnPlaced,
                visible = inputs.visible(key),
                onSelectionChanged = { inputs.onSelectionChanged(key, it) },
                onShare = inputs.onShare,
                onTrash = { inputs.onMutation(com.mudlej.mjgallery.library.MutationAction.TRASH, it) },
                onTransfer = inputs.onTransfer,
                onHide = inputs.onHide,
                onDetails = inputs.onDetails,
                onLock = inputs.onLock,
                onFavorite = inputs.onFavorite,
            )
        }
        entry<HiddenKey> { key ->
            if (!inputs.hiddenUnlocked) return@entry
            com.mudlej.mjgallery.feature.browse.HiddenRoute(
                hiltViewModelFactory = inputs.factory,
                previewRenderer = inputs.preview,
                onBack = { inputs.pop(null) },
                onOpenMedia = inputs.viewer.open,
                viewerReturn = inputs.viewer.returned.value.takeIf { inputs.visible(key) },
                onViewerReturnPlaced = inputs.viewer.returnPlaced,
                visible = inputs.visible(key),
                onSelectionChanged = { inputs.onSelectionChanged(key, it) },
                onShare = inputs.onShare,
                preferenceStore = inputs.preferences,
            )
        }
        entry<SettingsKey> {
            SettingsHubRoute(
                hiltViewModelFactory = inputs.factory,
                onBack = { inputs.pop(null) },
                onOpenDestination = { destination ->
                    when (destination) {
                        is SettingsHubDestination.Page ->
                            inputs.navigate(SettingsPageKey(destination.target, destination.page))
                        SettingsHubDestination.About -> inputs.navigate(AboutKey)
                        SettingsHubDestination.Diagnostics -> inputs.navigate(DiagnosticsKey)
                    }
                },
            )
        }
        entry<SettingsPageKey> { key ->
            SettingsPageRoute(inputs.factory, key.page, key.target, onBack = { inputs.pop(null) })
        }
        entry<AboutKey> {
            AboutRoute(
                appName = stringResource(R.string.mj_app_name),
                versionName = BuildConfig.VERSION_NAME,
                buildIdentifier = "${BuildConfig.BUILD_TYPE}:${BuildConfig.APPLICATION_ID}",
                onBack = { inputs.pop(null) },
                onOpenLicenses = { inputs.navigate(LicensesKey) },
                onOpenDiagnostics = { inputs.navigate(DiagnosticsKey) },
            )
        }
        entry<LicensesKey> {
            LicensesRoute(inputs.factory, onBack = { inputs.pop(null) }, onOpenLicense = { inputs.navigate(LicenseDetailsKey(it)) })
        }
        entry<LicenseDetailsKey> {
            LicenseDetailsRoute(inputs.factory, stableId = it.stableId, onBack = { inputs.pop(null) })
        }
        entry<DiagnosticsKey> {
            DiagnosticsRoute(inputs.factory, onBack = { inputs.pop(null) },
                onReviewExport = { inputs.navigate(DiagnosticExportReviewKey) })
        }
        entry<DiagnosticExportReviewKey> {
            DiagnosticExportRoute(
                hiltViewModelFactory = inputs.factory,
                backNavigation = SettingsBackNavigation { completed ->
                    inputs.pop { succeeded ->
                        completed(if (succeeded) SettingsNavigationResult.SUCCEEDED else SettingsNavigationResult.FAILED)
                    }
                },
            )
        }
    }
    return rememberRetainedAppNavEntries(backStack, provider, retainBrowseRoots = true)
}
