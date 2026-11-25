package com.mudlej.mjgallery.media.edit.session

import com.mudlej.mjgallery.media.edit.ContentHash
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FileEditSessionStoreTest {
    private val root: File = Files.createTempDirectory("edit-session").toFile()
    private var clock = 10L * EDIT_SESSION_MAX_AGE_MS

    private fun store(sizeCap: Long = EDIT_SESSION_SIZE_CAP, limit: Int = EDIT_SESSION_HISTORY_LIMIT) =
        FileEditSessionStore({ root }, now = { clock }, limit = limit, sizeCap = sizeCap)

    @AfterEach fun tearDown() {
        root.deleteRecursively()
    }

    private fun EditSessionStore.texts(id: String): EditSessionRead<String> = runBlocking { read(id) { String(it) } }

    private fun EditSessionRead<String>.entries() = (this as EditSessionRead.Restored<String>).entries

    private fun log(id: String) = File(root, "$id/history.log")

    @Test fun `appended entries read back after a new store opens the folder, as the history last saw them`() = runBlocking {
        val first = store()
        val id = first.start()
        first.append(id, 0, { "a".toByteArray() })
        first.append(id, 1, { "b".toByteArray() })
        first.append(id, 2, { "c".toByteArray() })
        first.append(id, 2, { "c2".toByteArray() })
        first.append(id, 1, { "b2".toByteArray() })
        first.idle()
        val read = store().texts(id)
        assertEquals(listOf(0 to "a", 1 to "b2"), read.entries())
        assertFalse((read as EditSessionRead.Restored).torn)
    }

    @Test fun `only the last hundred steps before the newest entry stay reachable`() = runBlocking {
        val first = store()
        val id = first.start()
        (0..150).forEach { position -> first.append(id, position, { "$position".toByteArray() }) }
        first.idle()
        val entries = store().texts(id).entries()
        assertEquals((50..150).map { it to "$it" }, entries)
    }

    @Test fun `a torn last entry is dropped and cut off, and later appends continue the log`() = runBlocking {
        val first = store()
        val id = first.start()
        (0..2).forEach { position -> first.append(id, position, { "entry $position".toByteArray() }) }
        first.idle()
        val file = log(id)
        RandomAccessFile(file, "rw").use { it.setLength(file.length() - 3) }
        val second = store()
        val read = second.texts(id)
        assertTrue((read as EditSessionRead.Restored).torn)
        assertEquals(listOf(0 to "entry 0", 1 to "entry 1"), read.entries())
        second.append(id, 2, { "again".toByteArray() })
        second.idle()
        assertEquals(listOf(0 to "entry 0", 1 to "entry 1", 2 to "again"), store().texts(id).entries())
    }

    @Test fun `a checksum failure inside the log, a gap or a failed decode is reported, never a shorter history`() = runBlocking {
        val first = store()
        val id = first.start()
        (0..2).forEach { position -> first.append(id, position, { "entry $position".toByteArray() }) }
        first.idle()
        val bytes = log(id).readBytes()
        log(id).writeBytes(bytes.copyOf().also { it[6 + 8 + 4] = 'X'.code.toByte() })
        assertSame(EditSessionRead.Corrupt, store().texts(id))
        log(id).writeBytes(bytes)
        assertSame(EditSessionRead.Corrupt, runBlocking { store().read(id) { text -> String(text).takeUnless { it == "entry 1" } } })
        val other = store().start()
        log(other).apply { checkNotNull(parentFile).mkdirs() }.writeBytes(EditHistoryLog.header() +
            EditHistoryLog.frame(0, "x".toByteArray()) + EditHistoryLog.frame(2, "z".toByteArray()))
        assertSame(EditSessionRead.Corrupt, store().texts(other))
        val refused = store()
        val third = refused.start()
        refused.append(third, 0, { "x".toByteArray() })
        refused.append(third, 2, { "z".toByteArray() })
        refused.append(third, 1, { "y".toByteArray() })
        refused.idle()
        assertSame(EditSessionRead.Missing, store().texts(third))
        assertSame(EditSessionRead.Missing, store().texts(store().start()))
        assertSame(EditSessionRead.Missing, store().texts("../escape"))
    }

    @Test fun `the log is rewritten to its reachable entries when it grows and still reads back the same`() = runBlocking {
        val first = store(limit = 5)
        val id = first.start()
        val big = ByteArray(20_000) { it.toByte() }
        (0..6).forEach { position -> first.append(id, position, { big + byteArrayOf(0, position.toByte()) }) }
        (1 until 60).forEach { round -> (4..6).forEach { position -> first.append(id, position, { big + byteArrayOf(round.toByte(), position.toByte()) }) } }
        first.idle()
        assertTrue(log(id).length() < 3 * 6 * 20_100 + 256 * 1024, "${log(id).length()}")
        val entries = runBlocking { store().read(id) { it } }.let { (it as EditSessionRead.Restored).entries }
        assertEquals((1..6).toList(), entries.map { it.first })
        entries.forEach { (position, bytes) -> assertArrayEquals(big + byteArrayOf(if (position < 4) 0 else 59, position.toByte()), bytes) }
        assertFalse(File(root, "$id/history.log.tmp").exists())
    }

    @Test fun `the same content is stored once, under its hash, and is on disk when the hash is returned`() = runBlocking {
        val store = store()
        val id = store.start()
        val bytes = "stroke points".toByteArray()
        val hash = checkNotNull(store.put(id, bytes))
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(ContentHash(expected), hash)
        val items = File(root, "$id/items")
        assertArrayEquals(bytes, File(items, hash.hex).readBytes())
        assertEquals(hash, store.put(id, bytes.copyOf()))
        assertEquals(listOf(hash.hex), items.list()?.toList())
        assertArrayEquals(bytes, store.content(id, hash))
        assertEquals(setOf(ContentHash("0".repeat(64))), store.missing(id, listOf(hash, ContentHash("0".repeat(64)))))
        File(items, hash.hex).writeBytes("changed".toByteArray())
        assertNull(store.content(id, hash))
    }

    @Test fun `content that cannot be written gives no hash and leaves no temporary file`() = runBlocking {
        val store = store()
        val id = store.start()
        File(root, id).mkdirs()
        File(root, "$id/items").writeText("not a folder")
        assertNull(store.put(id, "x".toByteArray()))
        assertEquals(listOf("items"), File(root, id).list()?.toList())
    }

    @Test fun `sessions not in use are swept after a day, the oldest first over the size cap, and one in use never`() = runBlocking {
        val store = store(sizeCap = 2_500)
        val old = session(1_000, clock - EDIT_SESSION_MAX_AGE_MS - 1)
        val inUse = session(1_000, clock - 3 * EDIT_SESSION_MAX_AGE_MS).also(store::resume)
        val older = session(1_000, clock - 1_000)
        val newer = session(1_000, clock - 10)
        store.sweep()
        store.idle()
        assertFalse(File(root, old).exists())
        assertTrue(File(root, inUse).exists())
        assertFalse(File(root, older).exists())
        assertTrue(File(root, newer).exists())
        store.end(inUse, discard = false)
        store.idle()
        assertFalse(File(root, inUse).exists())
        assertTrue(File(root, newer).exists())
    }

    @Test fun `even over the cap a session in use stays, and ending one with discard removes it at once`() = runBlocking {
        val store = store(sizeCap = 10)
        val active = session(5_000, clock).also(store::resume)
        store.sweep()
        store.idle()
        assertTrue(File(root, active).exists())
        store.end(active, discard = true)
        store.idle()
        assertFalse(File(root, active).exists())
    }

    private fun session(bytes: Int, touched: Long): String {
        val id = java.util.UUID.randomUUID().toString()
        File(root, "$id/items").mkdirs()
        File(root, "$id/items/${"a".repeat(64)}").writeBytes(ByteArray(bytes))
        File(root, id).walkTopDown().forEach { it.setLastModified(touched) }
        return id
    }
}
