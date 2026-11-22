package com.mudlej.mjgallery.media.edit

import android.media.MediaExtractor
import java.io.File

internal class TrackSpan(val firstUs: Long, val lastUs: Long, val stepUs: Long, val samples: Int) {
    val endUs: Long get() = lastUs + stepUs
    val lengthUs: Long get() = endUs - firstUs
}

internal object VideoTimeline {
    fun read(file: File): Map<String, TrackSpan> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val kinds = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).mime().substringBefore('/') }
            (0 until extractor.trackCount).forEach(extractor::selectTrack)
            val times = List(extractor.trackCount) { ArrayList<Long>() }
            while (extractor.sampleTrackIndex >= 0) {
                times[extractor.sampleTrackIndex] += extractor.sampleTime
                extractor.advance()
            }
            return kinds.indices.filter { times[it].isNotEmpty() }.associate { track ->
                val sorted = times[track].sorted()
                val steps = sorted.zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
                kinds[track] to TrackSpan(sorted.first(), sorted.last(), steps.getOrNull(steps.size / 2) ?: 0, sorted.size)
            }
        } finally {
            extractor.release()
        }
    }
}
