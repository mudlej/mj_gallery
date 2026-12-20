package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.library.MemoriesReader
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryNeighbourDays
import com.mudlej.mjgallery.library.MemoryProgressStore
import com.mudlej.mjgallery.library.MemoryStoryMembers
import com.mudlej.mjgallery.library.MemoryStoryWindow
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerMediaFailure
import com.mudlej.mjgallery.media.ViewerVideoState
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

internal class FakeStoryReader : MemoriesReader {
    val items = MutableStateFlow<List<MediaTile>>(emptyList())
    val failure = MutableStateFlow<TimelineReaderFailure?>(null)
    val requested = mutableListOf<MemoryStoryMembers?>()
    val cohorts = mutableListOf<MemoryCohort>()
    val neighbourRequests = mutableListOf<MemoryCohort>()
    val neighbours = ArrayDeque<Either<TimelineReaderFailure, MemoryNeighbourDays>>()

    override fun observeCards(today: LocalDate, zone: ZoneId): Flow<Either<TimelineReaderFailure, List<MemoryCard>>> = emptyFlow()

    override fun observeStory(
        cohort: MemoryCohort,
        anchor: TimelinePosition?,
        members: MemoryStoryMembers?,
    ): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>> {
        requested += members
        cohorts += cohort
        return kotlinx.coroutines.flow.combine(items, failure) { list, failed ->
            failed?.left() ?: window(list, anchor, members ?: MemoryStoryMembers(list.map { it.key })).right()
        }
    }

    override suspend fun neighbourDays(cohort: MemoryCohort): Either<TimelineReaderFailure, MemoryNeighbourDays> {
        neighbourRequests += cohort
        return neighbours.removeFirstOrNull() ?: MemoryNeighbourDays(null, null).right()
    }

    private fun window(active: List<MediaTile>, anchor: TimelinePosition?, members: MemoryStoryMembers): MemoryStoryWindow {
        val tiles = active.associateBy { it.key }
        val list = members.keys.mapNotNull(tiles::get)
        val index = if (anchor == null) 0 else list.indexOfFirst { it.key == anchor.key }
        if (list.isEmpty()) return MemoryStoryWindow(emptyList(), null, emptyList(), 0, 0, 1, members)
        if (index >= 0) return storyWindow(list, index).copy(members = members)
        val before = list.filter { it.timelineInstant < anchor!!.timelineInstant }
        return MemoryStoryWindow(before, null, list - before.toSet(), before.size, list.size, 1, members)
    }
}

internal class FakeStoryStore(private val cohort: MemoryCohort, private val today: LocalDate) : MemoryProgressStore {
    val calls = mutableListOf<String>()
    val seen = mutableListOf<MediaKey>()

    override suspend fun saveResume(cohort: MemoryCohort, today: LocalDate, key: MediaKey, positionMillis: Long): Either<TimelineReaderFailure, Unit> {
        expect(cohort, today)
        calls += "resume $key $positionMillis"
        return Unit.right()
    }
    override suspend fun markCompleted(cohort: MemoryCohort, today: LocalDate): Either<TimelineReaderFailure, Unit> {
        expect(cohort, today)
        calls += "completed"
        return Unit.right()
    }
    override suspend fun markSeen(cohort: MemoryCohort, today: LocalDate, keys: Collection<MediaKey>): Either<TimelineReaderFailure, Unit> {
        expect(cohort, today)
        seen += keys
        return Unit.right()
    }
    override suspend fun clearResume(cohort: MemoryCohort) = Unit.right()
    override suspend fun purgeObsolete(today: LocalDate) = Unit.right()

    private fun expect(cohort: MemoryCohort, today: LocalDate) {
        if (cohort != this.cohort || today != this.today) calls += "unexpected ${cohort.id}"
    }
}

internal class FakeStoryFrame(override val source: MediaTile, val width: Int, val height: Int) : ViewerFrame {
    override fun fits(width: Int, height: Int) = this.width == width && this.height == height
}

internal class FakeStoryImages : PreviewLoader {
    val prepared = mutableListOf<MediaKey>()
    val delays = mutableMapOf<MediaKey, Long>()
    val failing = mutableSetOf<MediaKey>()
    val discarded = mutableListOf<String?>()
    override fun offerOpening(frame: ViewerFrame): String = error("The story never offers")
    override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
    override fun discardOpening(id: String?) { discarded += id }
    override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
    override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
        prepared += source.key
        delays[source.key]?.let { delay(it) }
        return if (source.key in failing) ViewerMediaFailure.UNAVAILABLE.left() else FakeStoryFrame(source, width, height).right()
    }
    @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
}

internal class FakeStoryVideo : VideoSessionEngine {
    override val state = MutableStateFlow(ViewerVideoState())
    val policies = mutableListOf<VideoResumePolicy>()
    var selected: MediaTile? = null
    var remembered = 0L
    val seeks = mutableListOf<Long>()
    var closes = 0
    private var foreground = false
    override fun setResumePolicy(policy: VideoResumePolicy) { policies += policy }
    override fun select(source: MediaTile?) {
        if (source == selected) return
        selected = source
        state.value = ViewerVideoState(key = source?.key, muted = state.value.muted, positionMs = if (source == null) 0 else remembered)
    }
    override fun setForeground(active: Boolean) {
        foreground = active
        if (!active) pause()
    }
    override fun togglePlayback() {
        if (!foreground || selected == null) return
        state.value = state.value.copy(playWhenReady = !state.value.playWhenReady, playing = !state.value.playWhenReady)
    }
    override fun toggleMute() { state.value = state.value.copy(muted = !state.value.muted) }
    override fun seek(position: Long) {
        seeks += position
        state.value = state.value.copy(positionMs = position)
    }
    override fun sample() = Unit
    override fun pause() { state.value = state.value.copy(playWhenReady = false, playing = false) }
    override fun close() { closes++ }
    override fun trimMemory() = Unit
    @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
}

internal class FakeStoryAnimation : AnimatedMediaEngine {
    override val state = MutableStateFlow(ViewerGifState())
    var selected: MediaTile? = null
    var viewport: Pair<Int, Int>? = null
    var playIntent = false
    var closes = 0
    override fun select(source: MediaTile?) {
        if (source == selected) return
        selected = source
        playIntent = true
        state.value = ViewerGifState(key = source?.key)
    }
    override fun setViewport(width: Int, height: Int) { viewport = width to height }
    override fun setForeground(active: Boolean) = Unit
    override fun togglePlayback() { playIntent = !playIntent }
    override fun setPlaying(playing: Boolean) { playIntent = playing }
    override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun pause() { playIntent = false }
    override fun close(): Job {
        closes++
        return Job().apply { complete() }
    }
    override fun trimMemory() = Unit
    @Composable override fun Frame(
        source: MediaTile, width: Int, height: Int, onClickLabel: String, description: String, modifier: Modifier, onClick: () -> Unit,
    ) = Unit
}
