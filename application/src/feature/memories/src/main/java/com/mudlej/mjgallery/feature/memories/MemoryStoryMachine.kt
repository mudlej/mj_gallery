package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.MemoryStoryWindow

enum class StoryMediaKind { STILL, GIF, VIDEO }

internal const val STORY_STILL_MILLIS = 5_000L
private const val NEIGHBOUR_LIMIT = 12

internal data class StoryStart(val position: TimelinePosition, val positionMillis: Long)

internal sealed interface StoryEffect {
    data class SaveResume(val item: MediaTile, val positionMillis: Long) : StoryEffect
    data object MarkCompleted : StoryEffect
    data class Ended(val item: MediaTile) : StoryEffect
    data object Close : StoryEffect
}

internal data class StorySnapshot(
    val item: MediaTile?,
    val next: MediaTile?,
    val kind: StoryMediaKind,
    val ordinal: Int,
    val count: Int,
    val available: Boolean,
    val removed: Boolean,
    val displayed: Boolean,
    val playing: Boolean,
    val advancing: Boolean,
    val hostActive: Boolean,
    val muted: Boolean,
    val startMillis: Long,
    val visit: Long,
    val closing: Boolean,
    val ended: Boolean = false,
)

internal fun MediaTile.storyKind(): StoryMediaKind = when {
    key.kind == MediaKind.VIDEO -> StoryMediaKind.VIDEO
    mimeType.equals("image/gif", ignoreCase = true) -> StoryMediaKind.GIF
    else -> StoryMediaKind.STILL
}

internal fun MediaTile.storyPosition() = TimelinePosition(timelineInstant, dateAdded, key)

internal class MemoryStoryMachine(
    private val clock: () -> Long,
    start: StoryStart? = null,
    startPaused: Boolean = false,
    ended: Boolean = false,
) {
    private var ended = ended
    private var pendingStart = start
    private var item: MediaTile? = null
    private var kind = StoryMediaKind.STILL
    private var before = emptyList<MediaTile>()
    private var after = emptyList<MediaTile>()
    private var ordinal = 0
    private var count = 0
    private var present = false
    private var failed = false
    private var displayed = false
    private var playRequested = !startPaused
    private var pausedByUnavailable = false
    private var held = false
    private var coveredFlag = false
    private var dragging = false
    private var zoomed = false
    private var hostActive = false
    private var stillMillis = STORY_STILL_MILLIS
    private var configured = false
    private var muted = true
    private var muteChosen = false
    private var startMillis = 0L
    private var visit = 0L
    private var closing = false
    private var advancePending = false
    private var stillElapsed = 0L
    private var stillSince: Long? = null
    private var mediaMillis = 0L
    private var lastSaved: Pair<MediaKey, Long>? = null

    val anchor: TimelinePosition? get() = item?.storyPosition() ?: pendingStart?.position

    private val available get() = item != null && present && !failed

    private val advancing
        get() = available && displayed && playRequested && !held && !coveredFlag && !dragging && !zoomed && hostActive && !closing && !ended

    val state: StorySnapshot
        get() = StorySnapshot(
            item = item,
            next = after.firstOrNull(),
            kind = kind,
            ordinal = ordinal,
            count = count + if (item != null && !present) 1 else 0,
            available = available,
            removed = item != null && !present,
            displayed = displayed,
            playing = playRequested,
            advancing = advancing,
            hostActive = hostActive,
            muted = muted,
            startMillis = startMillis,
            visit = visit,
            closing = closing,
            ended = ended,
        )

    fun configure(stillMillis: Long, videosMuted: Boolean) {
        if (configured || stillMillis <= 0L) return
        configured = true
        this.stillMillis = stillMillis
        if (!muteChosen) muted = videosMuted
    }

    fun positionMillis(): Long = when (kind) {
        StoryMediaKind.STILL -> (stillElapsed + (stillSince?.let { clock() - it } ?: 0L)).coerceIn(0L, stillMillis)
        else -> mediaMillis
    }

    fun stillFraction(): Float = positionMillis().toFloat() / stillMillis

    fun stillRemainingMillis(): Long? =
        if (advancing && kind == StoryMediaKind.STILL && !advancePending) stillMillis - positionMillis() else null

    fun window(anchorKey: MediaKey?, window: MemoryStoryWindow): List<StoryEffect> {
        if (closing || anchorKey != anchor?.key) return emptyList()
        val current = item
        val read = window.current
        if (read == null && window.count == 0) {
            closing = true
            sync()
            return listOf(StoryEffect.Close)
        }
        if (current == null) {
            val start = pendingStart
            pendingStart = null
            if (read == null) return emptyList()
            enter(read, start?.takeIf { it.position.key == read.key }?.positionMillis ?: 0L)
        } else if (read == null) {
            present = false
            pauseForUnavailable()
        } else {
            if (read.generationModified != current.generationModified || read.size != current.size) {
                failed = false
                displayed = false
            }
            if (!present) failed = false
            item = read
            present = true
        }
        before = window.before
        after = window.after
        ordinal = window.ordinal
        count = window.count
        if (advancePending) {
            advancePending = false
            return ended()
        }
        sync()
        return emptyList()
    }

    fun next(): List<StoryEffect> {
        val current = item ?: return emptyList()
        if (closing || ended) return emptyList()
        val target = after.firstOrNull()
        if (target == null) return if (atEnd()) complete() else emptyList()
        before = (if (present) before + current else before).takeLast(NEIGHBOUR_LIMIT)
        after = after.drop(1)
        if (present) ordinal++
        enter(target, 0L)
        return emptyList()
    }

    fun previous() {
        val current = item ?: return
        if (closing || ended) return
        val target = before.lastOrNull()
        if (target == null) {
            if (ordinal <= 0 && present) restart()
            return
        }
        after = (if (present) listOf(current) + after else after).take(NEIGHBOUR_LIMIT)
        before = before.dropLast(1)
        ordinal--
        enter(target, 0L)
    }

    fun togglePlay() {
        if (closing || ended || !available) return
        playRequested = !playRequested
        pausedByUnavailable = false
        sync()
    }

    fun pause() {
        playRequested = false
        pausedByUnavailable = false
        sync()
    }

    fun holdStarted() { held = true; sync() }
    fun holdEnded() { held = false; sync() }
    fun covered(value: Boolean) { coveredFlag = value; sync() }
    fun dragStarted() { dragging = true; sync() }
    fun dragEnded() { dragging = false; sync() }
    fun zoomChanged(key: MediaKey, zoomed: Boolean) {
        if (key != item?.key) return
        if (zoomed && kind != StoryMediaKind.STILL) return
        this.zoomed = zoomed
        sync()
    }
    fun toggleMute() { muted = !muted; muteChosen = true }

    fun displayed(key: MediaKey) {
        if (key != item?.key || displayed) return
        displayed = true
        sync()
    }

    fun failed(key: MediaKey) {
        if (key != item?.key || failed) return
        failed = true
        pauseForUnavailable()
        sync()
    }

    fun staticAnimation(key: MediaKey) {
        if (key != item?.key || kind != StoryMediaKind.GIF) return
        kind = StoryMediaKind.STILL
        stillElapsed = 0L
        sync()
    }

    fun mediaPosition(key: MediaKey, positionMillis: Long) {
        if (key == item?.key && kind != StoryMediaKind.STILL) mediaMillis = positionMillis.coerceAtLeast(0L)
    }

    fun mediaEnded(key: MediaKey): List<StoryEffect> =
        if (closing || ended || key != item?.key || kind == StoryMediaKind.STILL || !available) emptyList() else ended()

    fun tick(): List<StoryEffect> =
        if (advancing && kind == StoryMediaKind.STILL && positionMillis() >= stillMillis) ended() else emptyList()

    fun hostStarted() {
        hostActive = true
        sync()
    }

    fun hostStopped(changingConfigurations: Boolean): List<StoryEffect> {
        if (changingConfigurations || closing) return emptyList()
        hostActive = false
        held = false
        dragging = false
        return interrupted()
    }

    fun interrupted(): List<StoryEffect> {
        if (closing) return emptyList()
        playRequested = false
        pausedByUnavailable = false
        sync()
        return if (ended) emptyList() else save()
    }

    fun close(): List<StoryEffect> {
        if (closing) return emptyList()
        val effects = (if (ended) emptyList() else save()) + StoryEffect.Close
        closing = true
        sync()
        return effects
    }

    private fun save(): List<StoryEffect> {
        val current = item ?: return emptyList()
        val position = positionMillis()
        if (lastSaved == current.key to position) return emptyList()
        lastSaved = current.key to position
        return listOf(StoryEffect.SaveResume(current, position))
    }

    private fun atEnd() = ordinal + (if (present) 1 else 0) >= count

    private fun ended(): List<StoryEffect> {
        if (after.isNotEmpty()) return next()
        if (atEnd()) return complete()
        advancePending = true
        return emptyList()
    }

    private fun complete(): List<StoryEffect> {
        val last = item ?: return emptyList()
        ended = true
        sync()
        return listOf(StoryEffect.MarkCompleted, StoryEffect.Ended(last))
    }

    private fun enter(tile: MediaTile, startAt: Long) {
        item = tile
        kind = tile.storyKind()
        present = true
        failed = false
        displayed = false
        zoomed = false
        advancePending = false
        startMillis = if (kind == StoryMediaKind.STILL) startAt.coerceIn(0L, stillMillis) else startAt.coerceAtLeast(0L)
        stillElapsed = if (kind == StoryMediaKind.STILL) startAt.coerceAtLeast(0L) else 0L
        stillSince = null
        mediaMillis = startMillis
        visit++
        if (pausedByUnavailable) {
            playRequested = true
            pausedByUnavailable = false
        }
        sync()
    }

    private fun restart() {
        startMillis = 0L
        stillElapsed = 0L
        stillSince = null
        mediaMillis = 0L
        advancePending = false
        visit++
        sync()
    }

    private fun pauseForUnavailable() {
        if (!playRequested) return
        playRequested = false
        pausedByUnavailable = true
    }

    private fun sync() {
        val run = advancing && kind == StoryMediaKind.STILL
        val since = stillSince
        if (run && since == null) {
            stillSince = clock()
        } else if (!run && since != null) {
            stillElapsed = (stillElapsed + clock() - since).coerceAtLeast(0L)
            stillSince = null
        }
    }
}
