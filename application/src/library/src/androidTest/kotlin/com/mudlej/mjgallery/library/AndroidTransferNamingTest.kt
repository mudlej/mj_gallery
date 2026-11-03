package com.mudlej.mjgallery.library

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.FolderId
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidTransferNamingTest {
    @Test fun collisionsUseOneProviderQueryAndSkipAnUnindexedFile() {
        val provider = NamesProvider()
        val context = ApplicationProvider.getApplicationContext<Context>()
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        val resolver = ContentResolver.wrap(provider)
        val directory = File(context.cacheDir, "transfer-naming-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            File(directory, "photo (3001).jpg").writeText("existing")
            val folder = FolderId("external_primary", "Pictures/Target/")
            assertEquals("photo (3002).jpg", uniqueTransferName(resolver, folder, "photo.jpg", 42, directory))
            assertEquals(1, provider.queries)
            assertArrayEquals(arrayOf(folder.relativePath, "photo%", "42"), provider.arguments)
            assertEquals("existing", File(directory, "photo (3001).jpg").readText())
        } finally { directory.deleteRecursively() }
    }

    private class NamesProvider : ContentProvider() {
        var queries = 0
        var arguments: Array<String>? = null
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, queryArgs: Bundle?, cancellationSignal: CancellationSignal?): Cursor {
            queries++
            arguments = queryArgs!!.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)
            assertTrue(queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)!!.contains("LIKE ?"))
            assertEquals(MediaStore.MATCH_INCLUDE, queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_PENDING))
            assertEquals(MediaStore.MATCH_INCLUDE, queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED))
            return MatrixCursor(arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)).apply {
                for (number in 0..3000) addRow(arrayOf(numberedTransferName("PHOTO.JPG", number)))
            }
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            error("Expected a query with pending and trashed rows included")
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected insert")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected delete")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected update")
    }
}
