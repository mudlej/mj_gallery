package com.mudlej.mjgallery.library.db

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomDaoTransactionProofTest {
    private lateinit var database: LibraryDatabase

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun generatedDaosShareOneDatabaseTransactionAndRollbackTogether() = runTest {
        val projection = database.libraryDao()
        val timeline = database.timelineDao()
        var observedInsideTransaction: TimelinePresentationSnapshot? = null

        runCatching {
            database.withTransaction {
                projection.beginScopeReplacement(FULL)
                observedInsideTransaction = timeline.presentationSnapshot()
                throw ControlledRollback
            }
        }.onSuccess { error("Controlled transaction failure did not propagate") }

        assertEquals(AccessPhase.EVALUATING, observedInsideTransaction?.phase)
        assertNull(projection.accessState())
        assertNull(timeline.presentationSnapshot())
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val ControlledRollback = IllegalStateException("controlled rollback")
    }
}
