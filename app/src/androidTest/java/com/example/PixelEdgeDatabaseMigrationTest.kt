package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.PixelEdgeDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented Room migration test verifying every schema step from v1 to v7 on a real SQLite
 * engine without requiring extra `room-testing` dependencies.
 */
@RunWith(AndroidJUnit4::class)
class PixelEdgeDatabaseMigrationTest {

    private lateinit var context: Context
    private val dbName = "pixeledge_migration_test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun migrateAllVersionsFrom1To6PreservesRowsAndPassesRoomValidation() = runBlocking {
        // 1. Seed exact version 1 schema from schemas/com.example.data.local.PixelEdgeDatabase/1.json
        val helper = createOpenHelperAtVersion1()
        val v1Db = helper.writableDatabase
        v1Db.execSQL(
            """
            INSERT INTO `project_drafts`
                (`photo_uri`, `display_name`, `format_name`, `width`, `height`, `graph_json`, `updated_at_millis`)
            VALUES
                ('content://test/photo1.dng', 'photo1.dng', 'DNG', 4000, 3000, '{}', 1700000000000)
            """.trimIndent()
        )
        v1Db.close()
        helper.close()

        // 2. Execute Room's full migration chain 1 -> 2 -> 3 -> 4 -> 5 -> 6 -> 7
        val migratedRoomDb = Room.databaseBuilder(context, PixelEdgeDatabase::class.java, dbName)
            .addMigrations(
                PixelEdgeDatabase.MIGRATION_1_2,
                PixelEdgeDatabase.MIGRATION_2_3,
                PixelEdgeDatabase.MIGRATION_3_4,
                PixelEdgeDatabase.MIGRATION_4_5,
                PixelEdgeDatabase.MIGRATION_5_6,
                PixelEdgeDatabase.MIGRATION_6_7
            )
            .build()

        try {
            // Triggers open + migrations + Room schema validation
            val drafts = migratedRoomDb.projectDraftDao().getAllDrafts()
            assertEquals(1, drafts.size)
            assertEquals("content://test/photo1.dng", drafts.first().photoUri)
            assertEquals("DNG", drafts.first().formatName)

            val sqlite = migratedRoomDb.openHelper.writableDatabase
            val expectedTables = listOf(
                "project_drafts",
                "project_snapshots",
                "export_history",
                "custom_presets",
                "favorite_photos",
                "photo_metadata",
                "user_albums",
                "album_photo_cross_ref"
            )
            for (table in expectedTables) {
                sqlite.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { c ->
                    assertTrue("Missing migrated table '$table'", c.moveToFirst())
                }
            }

            // Confirm v3->v4 added output_subfolder (DEFAULT 'PixelEdge') and diagnostic_summary
            sqlite.query("PRAGMA table_info(`export_history`)").use { c ->
                val cols = mutableSetOf<String>()
                val nameIdx = c.getColumnIndexOrThrow("name")
                while (c.moveToNext()) cols.add(c.getString(nameIdx))
                assertTrue("Missing output_subfolder column", "output_subfolder" in cols)
                assertTrue("Missing diagnostic_summary column", "diagnostic_summary" in cols)
            }

            assertNotNull(migratedRoomDb.favoritePhotoDao())
            assertNotNull(migratedRoomDb.libraryOrganizationDao())
            assertNotNull(migratedRoomDb.customPresetDao())
            assertNotNull(migratedRoomDb.exportHistoryDao())
            assertNotNull(migratedRoomDb.projectSnapshotDao())
        } finally {
            migratedRoomDb.close()
        }
    }

    private fun createOpenHelperAtVersion1(): SupportSQLiteOpenHelper {
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_drafts` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `photo_uri` TEXT NOT NULL,
                        `display_name` TEXT NOT NULL,
                        `format_name` TEXT NOT NULL,
                        `width` INTEGER NOT NULL,
                        `height` INTEGER NOT NULL,
                        `graph_json` TEXT NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_project_drafts_photo_uri` ON `project_drafts` (`photo_uri`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_drafts_updated_at_millis` ON `project_drafts` (`updated_at_millis`)"
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(callback)
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(config)
    }
}
