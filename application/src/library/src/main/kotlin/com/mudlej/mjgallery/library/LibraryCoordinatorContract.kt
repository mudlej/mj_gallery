package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaAccessScope

sealed interface LibraryState {
    data object Bootstrapping : LibraryState
    data class Denied(val scope: MediaAccessScope) : LibraryState
    data class Ready(
        val scope: MediaAccessScope,
        val itemCount: Int,
        val presentationRevision: Long,
        val refreshFailed: Boolean = false,
    ) : LibraryState {
        init {
            require(itemCount >= 0)
            require(presentationRevision >= 0L)
        }
    }

    data class Unavailable(val scope: MediaAccessScope?, val diagnosticId: String?) : LibraryState
}

enum class RefreshTrigger { PROCESS_START, RESUME, PERMISSION_RESULT, RETRY }
