package com.mudlej.mjgallery.media.edit

internal class CutSample(val timeUs: Long, val sync: Boolean)

internal data class VideoCut(
    val firstKeptUs: Long,
    val firstKeptKey: Boolean,
    val firstKeptClean: Boolean,
    val firstKeptLands: Boolean,
    val nextKeyUs: Long?,
    val nextKeySafe: Boolean,
    val timesUs: List<Long>,
    val completeUs: Long,
    val media3NextKeyUs: Long? = null,
    val media3Snaps: Boolean = false,
) {
    val firstKeptSafe: Boolean get() = firstKeptClean && firstKeptLands
}

internal object VideoCuts {
    const val LOOKAHEAD = 16

    fun complete(samples: List<CutSample>, startUs: Long): Boolean {
        val next = samples.indexOfFirst { it.sync && it.timeUs > startUs }
        return next >= 0 && samples.size - next > LOOKAHEAD
    }

    fun analyse(samples: List<CutSample>, startUs: Long, ended: Boolean, landsOnFirst: Boolean): VideoCut? {
        val first = samples.indices.filter { samples[it].timeUs >= startUs }.minByOrNull { samples[it].timeUs } ?: return null
        val firstUs = samples[first].timeUs
        val next = samples.indices.firstOrNull { samples[it].sync && samples[it].timeUs > firstUs }
        val tail = samples.takeLast(8).minOfOrNull { it.timeUs } ?: firstUs
        val completeUs = if (ended) Long.MAX_VALUE else maxOf(firstUs, tail)
        val times = samples.map { it.timeUs }.filter { it in firstUs until completeUs || (ended && it >= firstUs) }.sorted()
        return VideoCut(
            firstKeptUs = firstUs,
            firstKeptKey = samples[first].sync,
            firstKeptClean = samples[first].sync && safe(samples, first, ended),
            firstKeptLands = landsOnFirst,
            nextKeyUs = next?.let { samples[it].timeUs },
            nextKeySafe = next != null && safe(samples, next, ended),
            timesUs = times,
            completeUs = completeUs,
        )
    }

    private fun safe(samples: List<CutSample>, index: Int, ended: Boolean): Boolean {
        val timeUs = samples[index].timeUs
        val after = samples.subList(index + 1, samples.size)
        if (!ended && after.size < LOOKAHEAD) return false
        return samples.subList(0, index).all { it.timeUs < timeUs } && after.all { it.timeUs > timeUs }
    }
}
