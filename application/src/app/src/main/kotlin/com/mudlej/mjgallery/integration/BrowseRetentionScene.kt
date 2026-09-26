package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey

@Composable
internal fun rememberBrowseRetentionStrategy(current: AppNavKey?, contentKey: Any): SceneStrategy<AppNavKey> {
    val context = LocalContext.current.applicationContext
    var release by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { release++ }
            override fun onTrimMemory(level: Int) { if (releasesRetention(level)) release++ }
        }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
    var retained by remember { mutableStateOf(RetainedBrowseSelection()) }
    val selection = retained.next(current?.let { it to contentKey }, release)
    SideEffect { retained = selection }
    val kept = selection.retainedKeys
    return remember(current, contentKey, kept) {
        SceneStrategy { stack ->
            val selected = stack.last()
            val back = if (stack.size > RootDestination.entries.size) stack.dropLast(1) else emptyList()
            val hidden = if (current?.isBrowse() == true || current == RootKey(RootDestination.MEMORIES)) {
                stack.filter { it.contentKey in kept && it.contentKey != selected.contentKey }
            } else emptyList()
            BrowseRetentionScene((hidden + selected).distinctBy { it.contentKey }, back, selected.contentKey)
        }
    }
}

@Suppress("DEPRECATION")
internal fun releasesRetention(level: Int) = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE

internal data class RetainedBrowseSelection(
    val release: Int = 0,
    val current: Pair<AppNavKey, Any>? = null,
    val roots: Map<AppNavKey, Any> = emptyMap(),
    val previous: Pair<AppNavKey, Any>? = null,
) {
    val retainedKeys: Set<Any> get() = roots.values.toSet() + listOfNotNull(previous?.second)

    fun next(selected: Pair<AppNavKey, Any>?, release: Int): RetainedBrowseSelection {
        if (this.release != release) return RetainedBrowseSelection(release, selected)
        if (selected == current) return this
        val left = current?.takeIf { it.first.isBrowse() }
        val visited = if (left != null && left.first is RootKey) roots + left else roots
        return RetainedBrowseSelection(release, selected, selected?.let { visited - it.first } ?: visited,
            left?.takeIf { it.first !is RootKey } ?: previous?.takeIf { it != selected })
    }
}

private fun AppNavKey.isBrowse() = this is AlbumKey || this is FolderKey ||
    this is RootKey && destination in setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)

private data class BrowseRetentionScene(
    override val entries: List<NavEntry<AppNavKey>>,
    override val previousEntries: List<NavEntry<AppNavKey>>,
    val selected: Any,
) : Scene<AppNavKey> {
    override val key: Any = "browse-presentation"
    override val content: @Composable () -> Unit = {
        entries.forEach { entry -> key(entry.contentKey) {
            val visible = entry.contentKey == selected
            CompositionLocalProvider(LocalPreviewDemandActive provides visible) {
                Layout(content = { entry.Content() }) { measurables, constraints ->
                    val children = measurables.map { it.measure(constraints) }
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        if (visible) children.forEach { it.place(0, 0) }
                    }
                }
            }
        } }
    }
}
