package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.onDay
import com.mudlej.mjgallery.library.MemoriesReader
import com.mudlej.mjgallery.library.MemoryNeighbourDays
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class MemoryStoryDays(
    private val scope: CoroutineScope,
    private val reader: MemoriesReader,
    private val changed: () -> Unit,
    private val failed: () -> Unit,
) {
    var days: MemoryNeighbourDays? = null
        private set
    var lookedUp = false
        private set
    private var work: Job? = null

    fun lookUp(cohort: MemoryCohort) {
        if (days != null || work?.isActive == true) return
        work = scope.launch {
            var result = reader.neighbourDays(cohort)
            var attempts = 1
            while (result.leftOrNull()?.isTransient() == true && attempts < ATTEMPTS) {
                delay(RETRY_MILLIS)
                result = reader.neighbourDays(cohort)
                attempts++
            }
            lookedUp = true
            val found = result.getOrNull()
            if (found != null) {
                days = found
                changed()
            } else {
                failed()
            }
        }
    }

    fun launch(cohort: MemoryCohort, today: LocalDate, later: Boolean): MemoryStoryLaunch? {
        val day = days?.let { if (later) it.later else it.earlier } ?: return null
        return MemoryStoryLaunch(cohort.onDay(day.toEpochDay()), today, null, 0L, null, plainDay = true)
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_MILLIS = 250L
    }
}
