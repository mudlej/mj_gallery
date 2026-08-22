package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.mudlej.mjgallery.design.MjPermissionScope

enum class BrowseRoot { TIMELINE, ALBUMS, FOLDERS, TRASH }
enum class BrowseLayout { GRID, LIST }
enum class BrowseEmptyReason { NO_ACCESSIBLE_MEDIA, SELECTED_SET_EMPTY, NO_SEARCH_RESULTS, TRASH_EMPTY }

@Immutable
data class BrowseFocusAnchor(
    val stableId: String,
    val ordinal: Int,
) {
    init { require(ordinal >= 0) }
}

@Immutable
data class BrowseState<K : Any>(
    val root: BrowseRoot,
    val layout: BrowseLayout,
    val content: BrowseContent<K>,
    val focusAnchor: BrowseFocusAnchor? = null,
    val gridColumns: Int = 3,
    val favoritesOnly: Boolean = false,
    val searchActive: Boolean = false,
) {
    init { require(gridColumns >= 1) }
}

sealed interface BrowseContent<out K : Any> {
    data object AuthorityUnavailable : BrowseContent<Nothing>
    @Immutable
    data class Loading(
        val status: String,
        val progress: Float? = null,
        val cancellable: Boolean = false,
    ) : BrowseContent<Nothing>

    @Immutable
    data class Empty(val reason: BrowseEmptyReason) : BrowseContent<Nothing>

    @Immutable
    data class PermissionRequired(val scope: MjPermissionScope) : BrowseContent<Nothing>

    @Immutable
    data class Error(val message: String) : BrowseContent<Nothing>

    @Immutable
    data class Ready<K : Any>(val sections: List<BrowseSection<K>>) : BrowseContent<K>
}

@Immutable
data class BrowseSection<K : Any>(
    val stableId: String,
    val heading: String,
    val context: String? = null,
    val entries: List<BrowseEntry<K>>,
)

sealed interface BrowseEntry<out K : Any> {
    val stableId: String
    val title: String
    val subtitle: String?
    val preview: ImageBitmap?

    @Immutable
    data class Media<K : Any>(
        val mediaKey: K,
        override val stableId: String,
        override val title: String,
        override val subtitle: String?,
        override val preview: ImageBitmap?,
        val accessibilityDescription: String,
        val selected: Boolean = false,
        val favorite: Boolean = false,
    ) : BrowseEntry<K>

    @Immutable
    data class Collection(
        val collection: BrowseCollection,
        override val stableId: String,
        override val title: String,
        override val subtitle: String?,
        override val preview: ImageBitmap?,
        val itemCount: String,
        val marker: BrowseCollectionMarker? = null,
    ) : BrowseEntry<Nothing>
}

@Immutable
data class BrowseCollection(
    val volumeName: String,
    val exactRelativePath: String,
)

enum class BrowseCollectionMarker { PINNED, SMART }

@Immutable
data class BrowseCallbacks<K : Any>(
    val onSearch: () -> Unit,
    val onToggleLayout: () -> Unit,
    val onSortOrGroup: () -> Unit,
    val onToggleFavoritesFilter: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenMedia: (K) -> Unit,
    val onOpenCollection: (BrowseCollection) -> Unit,
    val onToggleMediaSelection: (K) -> Unit,
    val onFocusChanged: (BrowseFocusAnchor) -> Unit,
    val onRetry: () -> Unit,
    val onRequestPermission: () -> Unit,
    val onCancelLoading: () -> Unit,
)

internal fun <K : Any> resolveBrowseFocusAnchor(
    anchor: BrowseFocusAnchor?,
    sections: List<BrowseSection<K>>,
): BrowseFocusAnchor? {
    if (anchor == null) return null
    var ordinal = 0
    var ordinalStableId: String? = null
    var lastStableId: String? = null
    sections.forEach { section ->
        section.entries.forEach { entry ->
            if (entry.stableId == anchor.stableId) {
                return if (ordinal == anchor.ordinal) anchor else BrowseFocusAnchor(entry.stableId, ordinal)
            }
            if (ordinal == anchor.ordinal) ordinalStableId = entry.stableId
            lastStableId = entry.stableId
            ordinal += 1
        }
    }
    val stableId = ordinalStableId ?: lastStableId ?: return null
    return BrowseFocusAnchor(stableId, anchor.ordinal.coerceAtMost(ordinal - 1))
}
