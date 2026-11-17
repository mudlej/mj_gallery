package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Immutable
import com.mudlej.mjgallery.library.MemoryCard
import java.time.LocalDate
import java.time.ZoneId

data class MemoryDay(val today: LocalDate, val zone: ZoneId)

sealed interface MemoriesScreenState {
    data object Opening : MemoriesScreenState

    data object Loading : MemoriesScreenState

    data object PermissionRequired : MemoriesScreenState

    data object Empty : MemoriesScreenState

    data object Unavailable : MemoriesScreenState

    @Immutable
    data class Ready(val day: MemoryDay, val cards: List<MemoryCard>) : MemoriesScreenState {
        init {
            require(cards.isNotEmpty())
        }
    }
}
