package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceFailureCode
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceReadFailure
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.VideoResume
import com.mudlej.mjgallery.preferences.VideoStart
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerSettingsLoadingTest {
    private val clip = MediaTile(MediaKey.create("external_primary", MediaKind.VIDEO, 1).getOrNull()!!,
        "clip.mp4", "video/mp4", 20, 30, 0, 1_700_000_000_000, 1_700_000_000_000, 1, 100)
    private val video = RecordingVideo()
    private var creations = 0
    private val chosen = AppPreferences(choices = mapOf(AppChoice.VIDEO_START to VideoStart.AUTOPLAY_MUTED.name,
        AppChoice.VIDEO_RESUME to VideoResume.RESTART.name))

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test fun `stored settings govern the first video of a session`() {
        val model = model(Tips(chosen))
        model.setForeground(true)
        model.open(request())
        assertEquals(VideoStart.AUTOPLAY_MUTED, model.settings.value.videoStart)
        assertEquals(listOf(VideoResumePolicy.RESTART), video.policies)
        assertTrue(video.state.value.muted)
        assertTrue(video.state.value.playWhenReady)
        model.toggleMute()
        assertFalse(video.state.value.muted)
        model.close()
    }

    @Test fun `no video is selected before the stored settings are known`() {
        val loading = MutableStateFlow<PreferenceLoadState>(PreferenceLoadState.Loading)
        val model = model(object : PreferenceStore by Tips() { override val state: Flow<PreferenceLoadState> = loading })
        model.setForeground(true)
        model.open(request())
        assertEquals(0, creations)
        assertFalse(model.state.value.confirmed)
        loading.value = PreferenceLoadState.Ready(chosen)
        assertEquals(1, creations)
        assertTrue(model.state.value.confirmed)
        assertEquals(listOf(VideoResumePolicy.RESTART), video.policies)
        assertTrue(video.state.value.playWhenReady)
        model.close()
    }

    @Test fun `unreadable settings fall back to the defaults instead of blocking the viewer`() {
        val failed = PreferenceLoadState.Failed(PreferenceReadFailure(PreferenceFailureCode.STORAGE_UNAVAILABLE, DiagnosticId.create("diagnostic_1").getOrNull()!!))
        val model = model(object : PreferenceStore by Tips() { override val state: Flow<PreferenceLoadState> = flowOf(failed) })
        model.setForeground(true)
        model.open(request())
        assertEquals(ViewerSettings(), model.settings.value)
        assertTrue(model.state.value.confirmed)
        assertEquals(listOf(VideoResumePolicy.UNTIL_EXIT), video.policies)
        assertFalse(video.state.value.playWhenReady)
        model.close()
    }

    @Test fun `a viewer without a preference store keeps the defaults`() {
        val model = model(null)
        model.setForeground(true)
        model.open(request())
        assertTrue(model.state.value.confirmed)
        assertEquals(0, video.playToggles)
        model.close()
    }

    private fun request() =
        MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline, TimelineDirection.NEWEST_FIRST), clip)

    private fun model(store: PreferenceStore?) = ViewerViewModel(SavedStateHandle(), Reader(), NoHidden,
        { creations++; video }, { error("No animation") }, Previews, { null }, store)

    private inner class Reader : ViewerReader {
        override fun observe(collection: MediaCollection, anchor: TimelinePosition): Flow<Either<TimelineReaderFailure, ViewerWindow>> =
            flowOf(ViewerWindow(emptyList(), clip, emptyList(), 0, 1, 1).right())
    }

    private class RecordingVideo : VideoSessionEngine {
        override val state = MutableStateFlow(ViewerVideoState())
        val policies = mutableListOf<VideoResumePolicy>()
        var playToggles = 0
        private var foreground = false
        override fun setResumePolicy(policy: VideoResumePolicy) { policies += policy }
        override fun select(source: MediaTile?) {
            if (source?.key != state.value.key) state.value = ViewerVideoState(key = source?.key, muted = state.value.muted)
        }
        override fun setForeground(active: Boolean) { foreground = active; if (!active) pause() }
        override fun pause() { state.value = state.value.copy(playing = false, playWhenReady = false) }
        override fun togglePlayback() {
            if (!foreground) return
            playToggles++
            val playing = !state.value.playWhenReady
            state.value = state.value.copy(playing = playing, playWhenReady = playing, playbackRequested = true)
        }
        override fun toggleMute() { state.value = state.value.copy(muted = !state.value.muted) }
        override fun close() = Unit
        override fun trimMemory() = Unit
        override fun seek(position: Long) = Unit
        override fun sample() = Unit
        @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
    }

    private object NoHidden : HiddenMedia {
        override suspend fun hide(keys: Collection<MediaKey>) = 0
        override suspend fun unhide(keys: Collection<MediaKey>) = 0
        override suspend fun hideAlbum(album: AlbumId) = 0
        override suspend fun unhideAlbum(album: AlbumId) = 0
        override suspend fun prune() = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = emptyFlow()
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> = flowOf()
    }

    private object Previews : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            awaitCancellation()
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser admission")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
