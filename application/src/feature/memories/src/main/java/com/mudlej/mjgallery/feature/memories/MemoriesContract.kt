package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.mudlej.mjgallery.design.MjPermissionScope

@Immutable
data class MemoriesState<K : Any>(val content: MemoriesContent<K>)

sealed interface MemoriesContent<out K : Any> {
    data object AuthorityUnavailable : MemoriesContent<Nothing>
    @Immutable
    data class Loading(val status: String, val progress: Float? = null) : MemoriesContent<Nothing>

    data object Empty : MemoriesContent<Nothing>

    @Immutable
    data class PermissionRequired(val scope: MjPermissionScope) : MemoriesContent<Nothing>

    @Immutable
    data class Error(val message: String) : MemoriesContent<Nothing>

    @Immutable
    data class Ready<K : Any>(val cards: List<MemoryCard<K>>) : MemoriesContent<K>
}

@Immutable
data class MemoryCard<K : Any>(
    val cohortId: String,
    val milestone: String,
    val exactDate: String,
    val localizedItemCount: String,
    val orderedMediaKeys: List<K>,
    val mosaicPreviews: List<ImageBitmap>,
    val seen: Boolean,
) {
    init {
        require(orderedMediaKeys.isNotEmpty())
        require(mosaicPreviews.size <= 4)
    }
}

@Immutable
data class MemoriesCallbacks<K : Any>(
    val onOpenMemory: (cohortId: String, firstMediaKey: K) -> Unit,
    val onRetry: () -> Unit,
    val onRequestPermission: () -> Unit,
    val onOpenSettings: () -> Unit,
)
