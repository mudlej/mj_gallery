package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.MutationKeyClaimEntity
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingPlacementDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val placement = PendingPlacement(context)
    private val owned = mutableListOf<Uri>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var media: AndroidMediaStoreGateway

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
    }

    @After fun close() {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        try { owned.asReversed().forEach { try { resolver.delete(it, args) } catch (_: SecurityException) {} } }
        finally { fixture.close() }
    }

    @Test fun anOwnedPendingImageAndVideoArePlacedInCameraDownloadAndAnAlbumOnEveryVolume() {
        val volumes = MediaStore.getExternalVolumeNames(context).filter { it != MediaStore.VOLUME_EXTERNAL }
        Log.i(TAG, "volumes $volumes")
        for (volume in volumes) for (path in listOf("DCIM/Camera/", "Download/", "Pictures/mj-place-$token/")) {
            for ((kind, mime) in listOf(MediaKind.IMAGE to "image/jpeg", MediaKind.VIDEO to "video/mp4")) {
                val folder = FolderId(volume, path)
                assertTrue("$folder", placement.writable(folder, setOf(kind), setOf(volume)))
                val prefix = "mj-place-$token-${kind.name.lowercase()}."
                val uri = checkNotNull(placement.allocate(volume, kind, prefix + (if (kind == MediaKind.IMAGE) "jpg" else "mp4"), mime,
                    1_600_000_000_000L)) { "$folder $kind not allocated" }.also(owned::add)
                placement.place(uri, folder, prefix)
                assertEquals(Either.Right(uri), placement.find(folder, kind, prefix))
                val bytes = ByteArray(10_000) { (it * 7 + path.length).toByte() }
                resolver.openFileDescriptor(uri, "wt")!!.use { FileOutputStream(it.fileDescriptor).use { out -> out.write(bytes) } }
                val name = "mj-place-$token-${kind.name.lowercase()}-${path.length}." + if (kind == MediaKind.IMAGE) "jpg" else "mp4"
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueTransferName(resolver, folder, name, ContentUris.parseId(uri),
                        placement.directory(folder)))
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }, null, null)
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
                    assertTrue("$folder $kind row", it.moveToFirst())
                    assertEquals("$folder $kind", path to 0, it.getString(0) to it.getInt(1))
                    assertEquals(name, it.getString(2))
                }
                assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
                Log.i(TAG, "placed $kind in $folder on API ${android.os.Build.VERSION.SDK_INT}")
            }
        }
    }

    @Test fun trashIsAcceptedRightAfterTheEditClaimOnTheSameItemIsReleased() = runBlocking {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-place-trash-$token.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-place-$token/")
        })).also(owned::add)
        resolver.openFileDescriptor(uri, "wt")!!.use { FileOutputStream(it.fileDescriptor).use { out -> out.write(ByteArray(2_000) { 1 }) } }
        LibraryCoordinator(fixture.permission, fixture.volumes, media, FakeInvalidations(), fixture.database.libraryDao(),
            fixture.gates).refreshForTest()
        val source = key(MediaStore.VOLUME_EXTERNAL_PRIMARY, MediaKind.IMAGE, ContentUris.parseId(uri))
        val admission = MediaOperationAdmission()
        val mutations = RoomMutationCoordinator(fixture.database,
            MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates),
            AndroidMutationConsentGateway(context), object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit },
            Dispatchers.IO, admission)
        val journal = RoomEditJournal(fixture.database)
        fixture.database.editDao().claim(MutationKeyClaimEntity(source.volumeName, source.kind.name, source.mediaStoreId, "edit-$token"))
        val review = checkNotNull(mutations.prepare(MutationAction.TRASH, listOf(source)).getOrNull())
        assertEquals(Either.Left(MutationFailure.BUSY), mutations.accept(review))
        fixture.database.editDao().release("edit-$token")
        assertEquals(null, journal.claimant(source))
        val id = checkNotNull(mutations.accept(checkNotNull(mutations.prepare(MutationAction.TRASH, listOf(source)).getOrNull())).getOrNull())
        val consent = checkNotNull(mutations.claimConsent(id).getOrNull())
        assertNotNull(consent.intentSender)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null)
        mutations.consentResult(id, consent.batchId, consent.launchToken, true)
        val done = withTimeout(10_000) { mutations.observe(id).first { it != null && it.terminal }!! }
        assertEquals(MutationPhase.COMPLETE, done.phase)
        assertEquals(1, done.changed)
    }

    private companion object {
        const val TAG = "PendingPlacementTest"
    }
}
