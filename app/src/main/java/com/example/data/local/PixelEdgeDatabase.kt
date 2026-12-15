package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.core.common.AppConstants

@Database(
    entities = [
        ProjectDraftEntity::class,
        ProjectSnapshotEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class PixelEdgeDatabase : RoomDatabase() {
    abstract fun projectDraftDao(): ProjectDraftDao
    abstract fun projectSnapshotDao(): ProjectSnapshotDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `project_snapshots` (
                        `snapshot_id` TEXT NOT NULL,
                        `photo_uri` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `recipe_json` TEXT NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`snapshot_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_snapshots_photo_uri` ON `project_snapshots` (`photo_uri`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_project_snapshots_created_at_millis` ON `project_snapshots` (`created_at_millis`)"
                )
            }
        }

        fun build(context: Context): PixelEdgeDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                PixelEdgeDatabase::class.java,
                AppConstants.DATABASE_NAME
            )
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
