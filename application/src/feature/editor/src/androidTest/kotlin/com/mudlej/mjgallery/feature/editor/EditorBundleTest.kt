package com.mudlej.mjgallery.feature.editor

import android.os.Bundle
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.EditCommitMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorBundleTest {
    @Test fun theItemBundleRoundTripsAndRefusesMalformedValues() {
        val item = deviceTile()
        assertEquals(EditSubject.Library(item), item.toEditorBundle().toEditorItem())
        assertNull(Bundle().toEditorItem())
        assertNull(item.toEditorBundle().apply { putInt("width", -1) }.toEditorItem())
        assertNull(item.toEditorBundle().apply { putInt("size", 4) }.toEditorItem())
        assertNull(item.toEditorBundle().apply { putByteArray("key", byteArrayOf(1)) }.toEditorItem())
    }

    @Test fun anImportedSubjectRoundTripsAndRefusesMalformedValues() {
        val imported = EditSubject.Imported("/data/inbox/a/source.jpg", "holiday.jpg", MediaKind.IMAGE, "image/jpeg", 12, 34, 56)
        assertEquals(imported, imported.toEditorBundle().toEditorItem())
        assertEquals(imported.copy(capturedAtMillis = null), imported.copy(capturedAtMillis = null).toEditorBundle().toEditorItem())
        assertNull(imported.toEditorBundle().apply { putString("kind", "AUDIO") }.toEditorItem())
        assertNull(imported.toEditorBundle().apply { putLong("size", -1) }.toEditorItem())
        assertNull(imported.toEditorBundle().apply { remove("path") }.toEditorItem())
    }

    @Test fun theResultBundleRoundTripsWithAndWithoutAKey() {
        val copy = EditorResult(EditCommitMode.SAVE_COPY, deviceTile().key)
        assertEquals(copy, copy.toBundle().toEditorResult())
        val replaced = EditorResult(EditCommitMode.REPLACE, null)
        assertEquals(replaced, replaced.toBundle().toEditorResult())
        val converted = EditorResult(EditCommitMode.CONVERT, deviceTile().key, originalRemoved = true)
        assertEquals(converted, converted.toBundle().toEditorResult())
        val kept = converted.copy(originalRemoved = false)
        assertEquals(kept, kept.toBundle().toEditorResult())
        assertNull(Bundle().apply { putString("mode", "MERGE") }.toEditorResult())
        assertNull(copy.toBundle().apply { putByteArray("key", byteArrayOf(1)) }.toEditorResult())
    }
}
