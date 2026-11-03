package com.mudlej.mjgallery.library.db

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),
        LibraryDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun upgradePreservesActiveProjectionAndStartsTrashUninitialized() {
        helper.createDatabase("trash-v6-v7", 6).apply {
            execSQL("""INSERT INTO access_state(singletonId,imageGrant,videoGrant,accessEpoch,phase,diagnosticId,
                presentationRevision,timelineItemCount,albumMetadataReady) VALUES(1,'FULL','FULL',4,'READY',NULL,8,1,1)""")
            execSQL("""INSERT INTO volume_checkpoint(volumeName,opaqueVersion,durableGeneration,mounted,reconcileState,committedAccessEpoch)
                VALUES('external_primary','version',42,1,'READY',4)""")
            execSQL("""INSERT INTO media_item(volumeName,kind,mediaStoreId,relativePath,displayName,mimeType,width,height,durationMillis,
                timelineInstant,dateAdded,generationModified,size,accessEpoch,timelineSortInstant,dateAddedSortValue,mediaStoreIdSortValue)
                VALUES('external_primary','IMAGE',7,'Pictures/','keep.jpg','image/jpeg',1,1,0,0,0,42,1,4,
                9223372036854775807,9223372036854775807,9223372036854775800)""")
            close()
        }
        helper.runMigrationsAndValidate("trash-v6-v7", 7, true, MIGRATION_6_7).use { db ->
            db.query("SELECT displayName,accessEpoch FROM media_item").use {
                assertTrue(it.moveToFirst()); assertEquals("keep.jpg",it.getString(0)); assertEquals(4,it.getInt(1))
            }
            db.query("SELECT initialized,revision FROM trash_state").use {
                assertTrue(it.moveToFirst()); assertEquals(0,it.getInt(0)); assertEquals(0,it.getInt(1))
            }
            db.query("SELECT COUNT(*) FROM mutation_operation").use { assertTrue(it.moveToFirst()); assertEquals(0,it.getInt(0)) }
            db.query("SELECT COUNT(*) FROM trash_item").use { assertTrue(it.moveToFirst()); assertEquals(0,it.getInt(0)) }
        }
    }
}
