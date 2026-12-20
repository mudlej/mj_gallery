package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.edit.gif.AndroidGifEditEngine
import com.mudlej.mjgallery.media.edit.webp.AndroidWebpEditEngine
import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EditStagingSweepTest {
    @TempDir lateinit var root: File

    @Test fun `the startup sweep deletes the contents of every engine staging folder`() {
        val names = listOf(StillEditCore.STAGING, VideoEditCore.STAGING, VideoFrameExport.STAGING,
            AndroidGifEditEngine.STAGING, AndroidWebpEditEngine.STAGING)
        names.forEach { name ->
            val folder = File(root, name).apply { mkdirs() }
            File(folder, "leftover.bin").writeText("x")
            File(folder, "nested/deep.bin").apply {
                parentFile.mkdirs()
                writeText("y")
            }
        }
        val kept = File(root, "edit-inbox").apply { mkdirs() }
        File(kept, "source.jpg").writeText("keep")
        sweepEditStaging(root, startedMillis = Long.MAX_VALUE)
        names.forEach { name ->
            val folder = File(root, name)
            assertTrue(folder.isDirectory, name)
            assertFalse(folder.listFiles()?.isNotEmpty() == true, "$name kept files")
        }
        assertTrue(File(kept, "source.jpg").exists())
    }

    @Test fun `the startup sweep keeps a file written after the process started`() {
        val folder = File(root, VideoEditCore.STAGING).apply { mkdirs() }
        val old = File(folder, "old.mp4").apply { writeText("x"); setLastModified(1_000L) }
        val running = File(folder, "running.mp4").apply { writeText("y"); setLastModified(3_000L) }
        sweepEditStaging(root, startedMillis = 2_000L)
        assertFalse(old.exists())
        assertTrue(running.exists())
    }
}
