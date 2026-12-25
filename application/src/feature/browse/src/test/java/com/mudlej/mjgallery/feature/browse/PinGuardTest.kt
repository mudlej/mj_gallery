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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
    fun `hiding with the box unticked runs the action with the pins in place`() {
        val pins = FakePins(pinned = setOf(b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b)) { runs += it }
        assertEquals(PinGuardAsk(pinned = 1, total = 2), model.asking.value)
        assertTrue(runs.isEmpty())
        model.hide(removePins = false)
        assertEquals(listOf<PinRemoval?>(null), runs)
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
    }

    @Test
    fun `the guard is busy from the lookup until the choice`() {
        val gate = CompletableDeferred<Unit>()
        val model = PinGuardViewModel(FakePins(pinned = setOf(a), gate = gate))
        assertFalse(model.busy)
        model.items(listOf(a)) { }
        assertNull(model.asking.value)
        assertTrue(model.busy)
        gate.complete(Unit)
        assertEquals(PinGuardAsk(pinned = 1, total = 1), model.asking.value)
        assertTrue(model.busy)
        model.dismiss()
        assertFalse(model.busy)
    }

    @Test
    fun `a single item carries its name for the dialog`() {
        val model = PinGuardViewModel(FakePins(pinned = setOf(a)))
        model.items(listOf(a), "IMG_1.jpg") { }
        assertEquals(PinGuardAsk(pinned = 1, total = 1, name = "IMG_1.jpg"), model.asking.value)
    }

    @Test
    fun `hiding with the box ticked hands the pinned items to the action and removes nothing before it reports success`() {
        val pins = FakePins(pinned = setOf(a, b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b, key(3))) { runs += it }
        assertEquals(PinGuardAsk(pinned = 2, total = 3), model.asking.value)
        model.hide(removePins = true)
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
        model.hide(removePins = false)
        model.hide(removePins = true)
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
        assertEquals(PinGuardAsk(pinned = 1, total = 1), model.asking.value)
        model.hide(removePins = true)
        model.hide(removePins = true)
        model.hide(removePins = false)
        assertEquals(listOf<PinRemoval?>(PinRemoval.Items(listOf(a))), runs)
    }

    @Test
    fun `an album pin is reported and removing clears the album pin`() {
        val pins = FakePins(directory = true, albumPin = true)
        val model = PinGuardViewModel(pins)
        assertEquals(AlbumMarks.PIN, runBlocking { model.albumMarks(album) })
        model.removePins(PinRemoval.Directory(album, AlbumMarks.PIN))
        assertEquals(listOf(album), pins.albumUnpins)
    }

    @Test
    fun `a shortcut alone is reported as a shortcut and removing takes only the shortcut`() {
        val pins = FakePins(directory = true, shortcut = true)
        val model = PinGuardViewModel(pins)
        assertEquals(AlbumMarks.SHORTCUT, runBlocking { model.albumMarks(album) })
        model.removePins(PinRemoval.Directory(album, AlbumMarks.SHORTCUT))
        assertEquals(listOf(folder), pins.shortcutRemovals)
        assertTrue(pins.albumUnpins.isEmpty())
    }

    @Test
    fun `a default pinned album without a manual pin has no marks`() {
        val pins = FakePins(directory = true)
        val model = PinGuardViewModel(pins)
        assertNull(runBlocking { model.albumMarks(album) })
    }

    @Test
    fun `every mark combination is reported and removing clears exactly those marks`() {
        for (marks in AlbumMarks.entries) {
            val pins = FakePins(directory = true, albumPin = marks.albumPin, folderPin = marks.folderPin, shortcut = marks.shortcut)
            val model = PinGuardViewModel(pins)
            assertEquals(marks, runBlocking { model.albumMarks(album) }, "$marks")
            model.removePins(PinRemoval.Directory(album, marks))
            assertEquals(if (marks.albumPin) listOf(album) else emptyList(), pins.albumUnpins, "$marks")
            assertEquals(if (marks.folderPin) listOf(folder) else emptyList(), pins.folderUnpins, "$marks")
            assertEquals(if (marks.shortcut) listOf(folder) else emptyList(), pins.shortcutRemovals, "$marks")
        }
    }

    @Test
    fun `a failed pin lookup never blocks the action and removes nothing`() {
        val pins = FakePins(pinned = setOf(a), directory = true, albumPin = true, failing = true)
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a)) { runs += it }
        assertEquals(listOf<PinRemoval?>(null), runs)
        assertNull(runBlocking { model.albumMarks(album) })
        assertNull(model.asking.value)
        assertTrue(pins.writes.isEmpty())
        assertTrue(pins.albumUnpins.isEmpty())
    }

    @Test
    fun `a hide removes only the pins of the items it hid`() {
        val pins = FakePins(pinned = setOf(a, b))
        val model = PinGuardViewModel(pins)
        val runs = mutableListOf<PinRemoval?>()
        model.items(listOf(a, b)) { runs += it }
        model.hide(removePins = true)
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
        private val gate: CompletableDeferred<Unit>? = null,
    ) : Pins {
        val writes = mutableListOf<Any>()
        val albumUnpins = mutableListOf<AlbumId>()
        val folderUnpins = mutableListOf<FolderId>()
        val shortcutRemovals = mutableListOf<FolderId>()

        private fun read() { if (failing) throw SQLiteException("busy") }
        private fun write(what: Any) { if (failingWrites) throw SQLiteException("busy"); writes += what }

        override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> {
            gate?.await()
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
