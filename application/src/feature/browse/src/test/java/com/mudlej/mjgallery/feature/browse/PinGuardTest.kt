package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.Pins
import com.mudlej.mjgallery.library.TimelineReaderFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PinGuardTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val a = key(1)
    private val b = key(2)
    private val album = AlbumId("external_primary", "Pictures/Trips/")
    private val folder = FolderId(album.volumeName, album.relativePath)

    @Test
    fun `unpinned items go ahead without asking or removing anything`() {
        val pins = FakePins()
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b)) { runs += it }
        assertEquals(listOf<PinRemoval?>(null), runs)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `keep runs the action with the pins in place`() {
        val pins = FakePins(pinned = setOf(b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b)) { runs += it }
        assertEquals(PinGuardAsk.Items(1), model.asking.value)
        assertTrue(runs.isEmpty())
        model.keep()
        assertEquals(listOf<PinRemoval?>(null), runs)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `remove hands the pinned items to the action and removes nothing before the action reports success`() {
        val pins = FakePins(pinned = setOf(a, b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b, key(3))) { runs += it }
        assertEquals(PinGuardAsk.Items(2), model.asking.value)
        model.remove()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Items(listOf(a, b))), runs)
        assertTrue(pins.writes.isEmpty())
        model.removePins(runs.single()!!)
        assertEquals(listOf<Any>(listOf(a, b)), pins.writes)
    }

    @Test
    fun `cancel neither runs the action nor touches the pins, and a second press stays harmless`() {
        val pins = FakePins(pinned = setOf(a))
        val model = PinGuardViewModel(pins)
        var ran = 0
        model.items(listOf(a)) { ran++ }
        model.dismiss()
        model.keep()
        model.remove()
        assertEquals(0, ran)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `the pending choice outlives the screen that asked and runs exactly once`() {
        val pins = FakePins(pinned = setOf(a))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a)) { runs += it }
        model.items(listOf(a)) { runs += PinRemoval.Items(emptyList()) }
        assertEquals(PinGuardAsk.Items(1), model.asking.value)
        model.remove()
        model.remove()
        model.keep()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Items(listOf(a))), runs)
    }

    @Test
    fun `an album pin asks about the album and remove clears the directory`() {
        val pins = FakePins(directory = true, albumPin = true)
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.album(album) { runs += it }
        assertEquals(PinGuardAsk.Album(AlbumMarks.PIN), model.asking.value)
        model.remove()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Directory(album, AlbumMarks.PIN)), runs)
        model.removePins(runs.single()!!)
        assertEquals(listOf(album), pins.albumUnpins)
    }

    @Test
    fun `a folder pin on the album's folder says so`() {
        val model = PinGuardViewModel(FakePins(directory = true, folderPin = true))
        model.album(album) { }
        assertEquals(PinGuardAsk.Album(AlbumMarks.FOLDER_PIN), model.asking.value)
    }

    @Test
    fun `a pin plus a shortcut asks about both`() {
        val model = PinGuardViewModel(FakePins(directory = true, albumPin = true, shortcut = true))
        val runs = mutableListOf<PinRemoval?>()
        model.album(album) { runs += it }
        assertEquals(PinGuardAsk.Album(AlbumMarks.PIN_AND_SHORTCUT), model.asking.value)
        model.remove()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Directory(album, AlbumMarks.PIN_AND_SHORTCUT)), runs)
    }

    @Test
    fun `a shortcut alone is called a shortcut and remove takes only the shortcut`() {
        val pins = FakePins(directory = true, shortcut = true)
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.album(album) { runs += it }
        assertEquals(PinGuardAsk.Album(AlbumMarks.SHORTCUT), model.asking.value)
        model.remove()
        assertEquals(listOf<PinRemoval?>(PinRemoval.Shortcut(folder)), runs)
        model.removePins(runs.single()!!)
        assertEquals(listOf(folder), pins.shortcutRemovals)
    }

    @Test
    fun `a default pinned album without a manual pin goes ahead without asking`() {
        val pins = FakePins(directory = true)
        val model = PinGuardViewModel(pins)
        var ran = 0
        model.album(album) { ran++ }
        assertEquals(1, ran)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `a default pinned album pinned by hand asks`() {
        val model = PinGuardViewModel(FakePins(directory = true, albumPin = true))
        model.album(album) { }
        assertEquals(PinGuardAsk.Album(AlbumMarks.PIN), model.asking.value)
    }

    @Test
    fun `every mark combination asks for those marks and remove clears exactly them`() {
        for (marks in AlbumMarks.entries) {
            val pins = FakePins(directory = true, albumPin = marks.albumPin, folderPin = marks.folderPin, shortcut = marks.shortcut)
            val model = PinGuardViewModel(pins)
            val runs = mutableListOf<PinRemoval?>()
            model.album(album) { runs += it }
            assertEquals(PinGuardAsk.Album(marks), model.asking.value, "$marks")
            model.remove()
            val expected = if (marks == AlbumMarks.SHORTCUT) PinRemoval.Shortcut(folder) else PinRemoval.Directory(album, marks)
            assertEquals(listOf<PinRemoval?>(expected), runs, "$marks")
            model.removePins(runs.single()!!)
            assertEquals(if (marks.albumPin) listOf(album) else emptyList(), pins.albumUnpins, "$marks")
            assertEquals(if (marks.folderPin) listOf(folder) else emptyList(), pins.folderUnpins, "$marks")
            assertEquals(if (marks.shortcut) listOf(folder) else emptyList(), pins.shortcutRemovals, "$marks")
        }
    }

    @Test
    fun `a failed pin lookup never blocks the action and removes nothing`() {
        val pins = FakePins(pinned = setOf(a), failing = true)
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a)) { runs += it }
        model.album(album) { runs += it }
        assertEquals(listOf<PinRemoval?>(null, null), runs)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `a hide removes only the pins of the items it hid`() {
        val pins = FakePins(pinned = setOf(a, b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b)) { runs += it }
        model.remove()
        val removal = runs.single() as PinRemoval.Items
        var finished = 0
        model.removePins(removal.limitedTo(emptyList())) { finished++ }
        model.removePins(removal.limitedTo(listOf(b)))
        assertEquals(listOf<Any>(listOf(b)), pins.writes)
        assertEquals(1, finished)
    }

    @Test
    fun `a failed removal is reported`() {
        val model = PinGuardViewModel(FakePins(failingWrites = true))
        val reported = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Main).launch { reported += model.removalFailed.first() }
        model.removePins(PinRemoval.Items(listOf(a)))
        assertEquals(listOf(Unit), reported)
        collector.cancel()
    }

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private class FakePins(
        private val pinned: Set<MediaKey> = emptySet(),
        private val directory: Boolean = false,
        private val albumPin: Boolean = false,
        private val folderPin: Boolean = false,
        private val shortcut: Boolean = false,
        private val failing: Boolean = false,
        private val failingWrites: Boolean = false,
    ) : Pins {
        val writes = mutableListOf<Any>()
        val albumUnpins = mutableListOf<AlbumId>()
        val folderUnpins = mutableListOf<FolderId>()
        val shortcutRemovals = mutableListOf<FolderId>()

        private fun read() { if (failing) throw SQLiteException("busy") }
        private fun write(what: Any) { if (failingWrites) throw SQLiteException("busy"); writes += what }

        override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> {
            read()
            return keys.filterTo(HashSet()) { it in pinned }
        }
        override suspend fun directoryPinned(album: AlbumId): Boolean { read(); return directory }
        override suspend fun albumPinned(album: AlbumId): Boolean { read(); return albumPin }
        override suspend fun manualAlbumPinned(album: AlbumId): Boolean { read(); return albumPin }
        override suspend fun folderPinned(folder: FolderId): Boolean { read(); return folderPin }
        override suspend fun hasShortcut(folder: FolderId): Boolean { read(); return shortcut }
        override suspend fun removeAllPins(keys: Collection<MediaKey>): Int { write(keys.toList()); return keys.size }
        override suspend fun removeDirectoryPins(album: AlbumId) = write(album)
        override suspend fun removeShortcut(folder: FolderId) { write(folder); shortcutRemovals += folder }
        override suspend fun pinAlbum(album: AlbumId) = Unit
        override suspend fun unpinAlbum(album: AlbumId) { write(album); albumUnpins += album }
        override suspend fun pinFolder(folder: FolderId) = Unit
        override suspend fun unpinFolder(folder: FolderId) { write(folder); folderUnpins += folder }
        override suspend fun addShortcut(folder: FolderId) = Unit
        override suspend fun pin(scope: PinScope, keys: List<MediaKey>) = 0
        override suspend fun unpin(scope: PinScope, keys: Collection<MediaKey>) = 0
        override suspend fun pinnedIn(scope: PinScope, keys: Collection<MediaKey>) = emptySet<MediaKey>()
        override suspend fun prune() = 0
        override fun observeStrip(scope: PinScope): Flow<Either<TimelineReaderFailure, List<MediaTile>>> = emptyFlow()
        override fun observePinnedFolders(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> = emptyFlow()
        override fun observeShortcuts(): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> = emptyFlow()
        override fun observeFolderPinIdentities(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderId>>> = emptyFlow()
        override fun observeShortcutIdentities(): Flow<Either<TimelineReaderFailure, List<FolderId>>> = emptyFlow()
        override fun albumPinChanges(): Flow<Unit> = emptyFlow()
        override fun folderPinChanges(): Flow<Unit> = emptyFlow()
        override fun folderTreePinChanges(): Flow<Unit> = emptyFlow()
        override fun mediaPinChanges(): Flow<Unit> = emptyFlow()
    }
}
