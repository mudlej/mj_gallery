package com.mudlej.mjgallery.feature.memories

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.library.FavoritesStoryReader
import com.mudlej.mjgallery.library.MemoriesReader
import com.mudlej.mjgallery.library.MemoryProgressStore
import com.mudlej.mjgallery.library.MemoryStoryMembers
import com.mudlej.mjgallery.library.MemoryStoryWindow
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerFrame
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
data class MemoryStoryState(
    val cohort: MemoryCohort? = null,
    val item: MediaTile? = null,
    val kind: StoryMediaKind = StoryMediaKind.STILL,
    val ordinal: Int = 0,
    val count: Int = 0,
    val frame: ViewerFrame? = null,
    val loading: Boolean = false,
    val unavailable: Boolean = false,
    val removed: Boolean = false,
    val playing: Boolean = true,
    val advancing: Boolean = false,
    val muted: Boolean = true,
    val visit: Long = 0,
    val closed: Boolean = false,
    val plainDay: Boolean = false,
    val ended: Boolean = false,
    val earlierDay: LocalDate? = null,
    val laterDay: LocalDate? = null,
    val favorites: Boolean = false,
)

@Immutable
data class StoryEngines(val video: VideoSessionEngine? = null, val gif: AnimatedMediaEngine? = null)

@HiltViewModel
class MemoryStoryViewModel internal constructor(
    private val saved: SavedStateHandle,
    private val reader: MemoriesReader,
    private val progressStore: MemoryProgressStore,
    private val videoFactory: VideoSessionEngineFactory,
    private val gifFactory: AnimatedMediaEngineFactory,
    private val images: PreviewLoader,
    private val favorites: FavoritesStoryReader = NoFavoritesStory,
    private val clock: () -> Long,
) : ViewModel() {
    @Inject constructor(
        saved: SavedStateHandle,
        reader: MemoriesReader,
        progressStore: MemoryProgressStore,
        videoFactory: VideoSessionEngineFactory,
        gifFactory: AnimatedMediaEngineFactory,
        images: PreviewLoader,
        favorites: FavoritesStoryReader,
    ) : this(saved, reader, progressStore, videoFactory, gifFactory, images, favorites, SystemClock::elapsedRealtime)

    private val source: MemoryStorySource? = saved.storySource()
    private val cohort: MemoryCohort? = (source as? MemoryStorySource.Cohort)?.cohort
    private val favoritesStory = source == MemoryStorySource.Favorites
    private val today: LocalDate = LocalDate.ofEpochDay(saved.get<Long>(STORY_TODAY) ?: 0L)
    private val plain = saved.get<Boolean>(STORY_PLAIN_DAY) == true
    private val restored = saved.storyStart(SAVED)
    private val machine = MemoryStoryMachine(
        clock, restored ?: saved.storyStart(RESUME), startPaused = restored != null, ended = saved.get<Boolean>(ENDED) == true,
    )
    private val mutableState = MutableStateFlow(
        MemoryStoryState(cohort, closed = source == null, plainDay = plain, favorites = favoritesStory),
    )
    val state = mutableState.asStateFlow()
    private val days = MemoryStoryDays(viewModelScope, reader, { reconcile() }, { publish(machine.state) })
    private val mutableDayLaunch = MutableStateFlow<MemoryStoryLaunch?>(null)

    val dayLaunch = mutableDayLaunch.asStateFlow()
    private var switching = false

    private val mutableEngines = MutableStateFlow(StoryEngines())
    val engines = mutableEngines.asStateFlow()
    val video: VideoSessionEngine? get() = mutableEngines.value.video
    val gif: AnimatedMediaEngine? get() = mutableEngines.value.gif

    private var viewport: Pair<Int, Int>? = null
    private var observation: Job? = null
    private var observed: MediaKey? = null
    private var members: MemoryStoryMembers? = null
    private var observing = false
    private var frame: ViewerFrame? = null
    private var frameWork: Job? = null
    private var frameRequest: Any? = null
    private var preloaded: ViewerFrame? = null
    private var preloadWork: Job? = null
    private var preloadRequest: Any? = null
    private var handoff = saved.get<String>(STORY_HANDOFF)
    private var timer: Job? = null
    private var videoVisit = -1L
    private var videoDetachedVisit = -1L
    private var videoDetachedMillis = 0L
    private var videoPlayingVisit = -1L
    private var gifVisit = -1L
    private var gifLoopBase = 0L
    private var gifViewport: Any? = null
    private var closed = source == null
    private var entered = false
    private var menuOpen = false
    private var overlayOpen = false
    private var surfaceKey: MediaKey? = null
    private val seenKeys = mutableSetOf<MediaKey>()
    private var reconciling = false
    private var dirty = false
    private val writes = Mutex()

    fun settings(photoSeconds: Int, videosMuted: Boolean) {
        machine.configure(photoSeconds * 1_000L, videosMuted)
        reconcile()
    }

    fun startPaused() {
        if (restored == null && machine.state.item == null) machine.pause()
        reconcile()
    }

    fun hostStarted(width: Int, height: Int) {
        viewport = width.coerceAtLeast(1) to height.coerceAtLeast(1)
        machine.hostStarted()
        reconcile()
    }

    fun viewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || viewport == width to height) return
        viewport = width to height
        reconcile()
    }

    fun hostStopped(changingConfigurations: Boolean) {
        refreshPosition()
        apply(machine.hostStopped(changingConfigurations))
    }

    fun next() = apply(machine.next())
    fun previous() { machine.previous(); reconcile() }
    fun togglePlay() { machine.togglePlay(); reconcile() }
    fun holdStarted() { machine.holdStarted(); reconcile() }
    fun holdEnded() { machine.holdEnded(); reconcile() }
    fun menuShown(open: Boolean) { menuOpen = open; machine.covered(menuOpen || overlayOpen); reconcile() }
    fun overlayShown(open: Boolean) { overlayOpen = open; machine.covered(menuOpen || overlayOpen); reconcile() }
    fun leave(key: MediaKey) { if (machine.state.item?.key == key) next() }
    fun zoomChanged(key: MediaKey, zoomed: Boolean) { machine.zoomChanged(key, zoomed); reconcile() }
    fun dragStarted() { machine.dragStarted(); reconcile() }
    fun dragEnded() { machine.dragEnded(); reconcile() }
    fun toggleMute() { machine.toggleMute(); reconcile() }
    fun displayed(key: MediaKey) { machine.displayed(key); reconcile() }

    fun windowEntered() {
        if (entered) return
        entered = true
        reconcile()
    }

    // Some decoders draw black after switching surfaces.
    fun videoSurface(key: MediaKey, ready: Boolean) {
        val next = if (ready) key else surfaceKey.takeIf { it != key }
        if (next == surfaceKey) return
        surfaceKey = next
        reconcile()
    }

    // A paused player draws nothing on a new surface until it seeks.
    fun videoFrameNeeded(key: MediaKey) {
        val snapshot = machine.state
        val engine = video ?: return
        if (snapshot.item?.key != key || snapshot.kind != StoryMediaKind.VIDEO || !snapshot.available) return
        engine.sample()
        val playback = engine.state.value
        if (playback.key == key && !playback.playing && !playback.playWhenReady) engine.seek(machine.positionMillis())
    }

    fun interrupted() {
        refreshPosition()
        apply(machine.interrupted())
    }

    fun close() {
        refreshPosition()
        apply(machine.close())
    }

    fun previousDay() = openDay(later = false)
    fun nextDay() = openDay(later = true)
    fun dayLaunched() { mutableDayLaunch.value = null }

    private fun openDay(later: Boolean) {
        val story = cohort ?: return
        if (closed || switching || !mutableState.value.ended) return
        val launch = days.launch(story, today, later) ?: return
        switching = true
        mutableDayLaunch.value = launch
    }

    fun progress(): Float {
        val snapshot = machine.state
        val key = snapshot.item?.key
        if (key == null || !snapshot.available) return 0f
        val fraction = when (snapshot.kind) {
            StoryMediaKind.STILL -> machine.stillFraction()
            StoryMediaKind.VIDEO -> video?.let { engine ->
                engine.sample()
                engine.state.value.takeIf { it.key == key && it.durationMs > 0 }?.let { it.positionMs.toFloat() / it.durationMs }
            }
            StoryMediaKind.GIF -> gif?.state?.value?.takeIf { it.key == key && it.durationMs > 0 }?.let {
                if (it.ended || it.completedLoops > gifLoopBase) 1f else it.positionMs.toFloat() / it.durationMs
            }
        }
        return (fraction ?: 0f).coerceIn(0f, 1f)
    }

    private fun refreshPosition() {
        val snapshot = machine.state
        val key = snapshot.item?.key ?: return
        when (snapshot.kind) {
            StoryMediaKind.VIDEO -> video?.let { engine ->
                engine.sample()
                engine.state.value.takeIf { it.key == key }?.let { machine.mediaPosition(key, it.positionMs) }
            }
            StoryMediaKind.GIF -> gif?.state?.value?.takeIf { it.key == key }?.let { machine.mediaPosition(key, it.positionMs) }
            StoryMediaKind.STILL -> Unit
        }
    }

    private fun apply(effects: List<StoryEffect>) {
        if (source == null) return
        val story = cohort?.takeUnless { plain }
        effects.forEach { effect ->
            when (effect) {
                is StoryEffect.SaveResume -> {
                    saved.setStoryStart(SAVED, effect.item, effect.positionMillis)
                    if (story != null) persist { progressStore.saveResume(story, today, effect.item.key, effect.positionMillis) }
                }
                StoryEffect.MarkCompleted -> if (story != null) {
                    val unseen = members?.keys.orEmpty().filterNot { it in seenKeys }
                    seenKeys += unseen
                    persist {
                        if (unseen.isNotEmpty()) progressStore.markSeen(story, today, unseen)
                        progressStore.markCompleted(story, today)
                    }
                }
                is StoryEffect.Ended -> {
                    saved.setStoryStart(SAVED, effect.item, 0L)
                    saved[ENDED] = true
                }
                StoryEffect.Close -> closed = true
            }
        }
        reconcile()
    }

    private fun persist(write: suspend () -> Either<TimelineReaderFailure, Unit>) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { writes.withLock { write() } }
        }
    }

    private fun reconcile() {
        if (reconciling) {
            dirty = true
            return
        }
        reconciling = true
        try {
            do {
                dirty = false
                val snapshot = machine.state
                observe()
                frames(snapshot)
                engines(snapshot)
                schedule()
                recordSeen(machine.state)
                if (machine.state.ended) cohort?.let(days::lookUp)
                publish(machine.state)
            } while (dirty)
        } finally {
            reconciling = false
        }
    }

    private fun recordSeen(snapshot: StorySnapshot) {
        val story = cohort?.takeUnless { plain } ?: return
        val key = snapshot.item?.key ?: return
        if (key in seenKeys || (snapshot.available && !snapshot.displayed)) return
        seenKeys += key
        persist { progressStore.markSeen(story, today, listOf(key)) }
    }

    private fun observe() {
        val story = source ?: return
        val anchor = machine.anchor
        if (closed) {
            observation?.cancel()
            return
        }
        if (observing && observed == anchor?.key) return
        observation?.cancel()
        observing = true
        observed = anchor?.key
        observation = viewModelScope.launch {
            val windows = when (story) {
                is MemoryStorySource.Cohort -> reader.observeStory(story.cohort, anchor, members)
                MemoryStorySource.Favorites -> favorites.observeStory(anchor, members)
            }
            windows.collect { result ->
                when (result) {
                    is Either.Right -> {
                        if (members == null) members = result.value.members
                        apply(machine.window(anchor?.key, result.value))
                    }
                    is Either.Left -> if (!result.value.isTransient()) {
                        val key = machine.state.item?.key
                        if (key == null) close() else {
                            machine.failed(key)
                            reconcile()
                        }
                    }
                }
            }
        }
    }

    private fun frames(snapshot: StorySnapshot) {
        val (width, height) = viewport ?: return
        val item = snapshot.item
        if (item == null || !snapshot.available || closed) {
            frameWork?.cancel()
            frameRequest = null
            if (item == null || !snapshot.available) frame = null
            return
        }
        if (frame?.source?.key != item.key) frame = null
        val request = FrameRequest(item, width, height)
        if (frame?.let { it.matches(item) && it.fits(width, height) } != true) {
            val ready = preloaded?.takeIf { it.matches(item) && it.fits(width, height) }
                ?: images.takeOpening(handoff, item)?.takeIf { it.fits(width, height) }
                ?: images.cached(item, width, height)?.takeIf { it.matches(item) }
            handoff = null
            if (ready != null) {
                frameWork?.cancel()
                frameRequest = null
                frame = ready
            } else if (frameRequest != request) {
                frameWork?.cancel()
                frameRequest = request
                frameWork = viewModelScope.launch {
                    val prepared = withTimeoutOrNull(PREPARE_LIMIT_MILLIS) { images.prepare(item, width, height).getOrNull() }
                    if (frameRequest != request) return@launch
                    frameRequest = null
                    if (prepared != null && prepared.matches(item)) {
                        frame = prepared
                    } else {
                        if (frame?.matches(item) != true) frame = null
                        if (frame == null && item.storyKind() != StoryMediaKind.VIDEO) machine.failed(item.key)
                    }
                    reconcile()
                }
            }
        }
        val next = snapshot.next
        if (frame == null || next == null) return
        val nextRequest = FrameRequest(next, width, height)
        if (preloaded?.let { it.matches(next) && it.fits(width, height) } == true || preloadRequest == nextRequest) return
        preloadWork?.cancel()
        preloaded = images.cached(next, width, height)?.takeIf { it.matches(next) }
        preloadRequest = nextRequest
        if (preloaded != null) return
        preloadWork = viewModelScope.launch {
            val prepared = images.prepare(next, width, height).getOrNull()
            if (preloadRequest == nextRequest) preloaded = prepared
        }
    }

    private fun engines(snapshot: StorySnapshot) {
        val active = snapshot.item?.takeIf { snapshot.available && !closed && entered }
        val videoItem = active?.takeIf { snapshot.kind == StoryMediaKind.VIDEO }
        val videoSource = videoItem?.takeIf { it.key == surfaceKey }
        val gifSource = active?.takeIf { snapshot.kind == StoryMediaKind.GIF }
        if (videoItem != null && video == null) {
            mutableEngines.update {
                it.copy(video = videoFactory.create().also { engine ->
                    engine.setResumePolicy(VideoResumePolicy.DISABLED)
                    follow(engine)
                })
            }
        }
        if (gifSource != null && gif == null) {
            mutableEngines.update { it.copy(gif = gifFactory.create().also(::follow)) }
        }
        video?.let { engine ->
            engine.setForeground(snapshot.hostActive)
            if (engine.state.value.muted != snapshot.muted) engine.toggleMute()
            if (videoSource == null) {
                val item = snapshot.item
                if (item != null && videoVisit == snapshot.visit && snapshot.kind == StoryMediaKind.VIDEO) {
                    engine.sample()
                    val playback = engine.state.value
                    if (playback.key == item.key) {
                        machine.mediaPosition(item.key, playback.positionMs)
                        videoDetachedVisit = snapshot.visit
                        videoDetachedMillis = playback.positionMs.coerceAtLeast(0L)
                    }
                }
                videoPlayingVisit = -1L
                videoVisit = -1L
                engine.select(null)
                return@let
            }
            engine.select(videoSource)
            if (videoVisit != snapshot.visit) {
                videoVisit = snapshot.visit
                videoPlayingVisit = -1L
                val position = if (videoDetachedVisit == snapshot.visit) videoDetachedMillis else snapshot.startMillis
                videoDetachedVisit = -1L
                engine.seek(position)
            }
            engine.sample()
            val playback = engine.state.value
            val requested = playback.playing || playback.playWhenReady
            if (snapshot.advancing && !requested && !playback.failed && !playback.ended) engine.togglePlayback()
            else if (!snapshot.advancing && requested) engine.pause()
        }
        gif?.let { engine ->
            engine.setForeground(snapshot.hostActive)
            engine.select(gifSource)
            if (gifSource == null) {
                gifVisit = -1L
                gifViewport = null
                return@let
            }
            val bounds = viewport
            if (bounds != null && gifViewport != FrameRequest(gifSource, bounds.first, bounds.second)) {
                gifViewport = FrameRequest(gifSource, bounds.first, bounds.second)
                engine.setViewport(bounds.first, bounds.second)
            }
            if (gifVisit != snapshot.visit) {
                gifVisit = snapshot.visit
                val playback = engine.state.value
                gifLoopBase = playback.completedLoops
                if (snapshot.startMillis > 0 || playback.positionMs > 0 || playback.ended) engine.seek(snapshot.startMillis)
            }
            engine.setPlaying(snapshot.advancing)
        }
    }

    private fun follow(engine: VideoSessionEngine) {
        viewModelScope.launch {
            engine.state.collect { playback ->
                val snapshot = machine.state
                val key = snapshot.item?.key
                if (key == null || playback.key != key || snapshot.kind != StoryMediaKind.VIDEO || videoVisit != snapshot.visit) return@collect
                machine.mediaPosition(key, playback.positionMs)
                when {
                    playback.failed -> { machine.failed(key); reconcile() }
                    playback.ended -> apply(machine.mediaEnded(key))
                    else -> {
                        val requested = playback.playing || playback.playWhenReady
                        if (requested) videoPlayingVisit = snapshot.visit
                        else if (videoPlayingVisit == snapshot.visit && snapshot.advancing) {
                            videoPlayingVisit = -1L
                            machine.pause()
                            reconcile()
                        }
                    }
                }
            }
        }
    }

    private fun follow(engine: AnimatedMediaEngine) {
        viewModelScope.launch {
            engine.state.collect { playback ->
                val snapshot = machine.state
                val key = snapshot.item?.key
                if (key == null || playback.key != key || snapshot.kind != StoryMediaKind.GIF || gifVisit != snapshot.visit) return@collect
                if (playback.animated == false || playback.failure != null) {
                    machine.staticAnimation(key)
                    reconcile()
                    return@collect
                }
                machine.mediaPosition(key, playback.positionMs)
                if (playback.ended || playback.completedLoops > gifLoopBase) apply(machine.mediaEnded(key))
            }
        }
    }

    private fun schedule() {
        timer?.cancel()
        timer = null
        val remaining = machine.stillRemainingMillis() ?: return
        timer = viewModelScope.launch {
            delay(remaining.coerceAtLeast(0L))
            timer = null
            apply(machine.tick())
        }
    }

    private fun publish(snapshot: StorySnapshot) {
        val shown = frame?.takeIf { snapshot.available }
        mutableState.value = MemoryStoryState(
            cohort = cohort,
            item = snapshot.item,
            kind = snapshot.kind,
            ordinal = snapshot.ordinal,
            count = snapshot.count,
            frame = shown,
            loading = snapshot.item != null && snapshot.available && shown == null && !snapshot.displayed,
            unavailable = snapshot.item != null && !snapshot.available,
            removed = snapshot.removed,
            playing = snapshot.playing,
            advancing = snapshot.advancing,
            muted = snapshot.muted,
            visit = snapshot.visit,
            closed = closed,
            plainDay = plain,
            ended = snapshot.ended && (favoritesStory || days.lookedUp),
            earlierDay = days.days?.earlier,
            laterDay = days.days?.later,
            favorites = favoritesStory,
        )
    }

    override fun onCleared() {
        handoff?.let { images.discardOpening(it) }
        handoff = null
        video?.close()
        gif?.close()
    }

    private data class FrameRequest(val key: MediaKey, val generation: Long, val size: Long, val width: Int, val height: Int) {
        constructor(item: MediaTile, width: Int, height: Int) : this(item.key, item.generationModified, item.size, width, height)
    }

    private companion object {
        const val SAVED = "memories.story.saved"
        const val RESUME = "memories.story.resume"
        const val ENDED = "memories.story.ended"
        const val PREPARE_LIMIT_MILLIS = 10_000L
    }
}

internal object NoFavoritesStory : FavoritesStoryReader {
    override fun observeStory(anchor: TimelinePosition?, members: MemoryStoryMembers?) =
        emptyFlow<Either<TimelineReaderFailure, MemoryStoryWindow>>()

    override suspend fun first() = null.right()
}
