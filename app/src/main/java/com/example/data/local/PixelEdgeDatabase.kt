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
        ProjectSnapshotEntity::class,
        ExportHistoryEntity::class,
        CustomPresetEntity::class,
        FavoritePhotoEntity::class,
        PhotoMetadataEntity::class,
        UserAlbumEntity::class,
        AlbumPhotoCrossRefEntity::class
    ],
    version = 7,
    exportSchema = true
)
abstract class PixelEdgeDatabase : RoomDatabase() {
    abstract fun projectDraftDao(): ProjectDraftDao
    abstract fun projectSnapshotDao(): ProjectSnapshotDao
    abstract fun exportHistoryDao(): ExportHistoryDao
    abstract fun customPresetDao(): CustomPresetDao
    abstract fun favoritePhotoDao(): FavoritePhotoDao
    abstract fun libraryOrganizationDao(): LibraryOrganizationDao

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

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `export_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `batch_id` TEXT NOT NULL,
                        `source_uri` TEXT NOT NULL,
                        `source_display_name` TEXT NOT NULL,
                        `output_uri` TEXT,
                        `output_display_name` TEXT NOT NULL,
                        `preset_id` TEXT NOT NULL,
                        `format_name` TEXT NOT NULL,
                        `metadata_mode` TEXT NOT NULL,
                        `output_width` INTEGER NOT NULL,
                        `output_height` INTEGER NOT NULL,
                        `file_size_bytes` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `error_message` TEXT,
                        `duration_ms` INTEGER NOT NULL,
                        `created_at_millis` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_export_history_created_at_millis` ON `export_history` (`created_at_millis`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_export_history_batch_id` ON `export_history` (`batch_id`)"
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `export_history` ADD COLUMN `output_subfolder` TEXT NOT NULL DEFAULT 'PixelEdge'"
                )
                db.execSQL(
                    "ALTER TABLE `export_history` ADD COLUMN `diagnostic_summary` TEXT"
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `custom_presets` (
                        `preset_id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `subtitle` TEXT NOT NULL,
                        `recipe_json` TEXT NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        `updated_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`preset_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_custom_presets_updated_at_millis` ON `custom_presets` (`updated_at_millis`)"
                )
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `favorite_photos` (
                        `photo_uri` TEXT NOT NULL,
                        `starred_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`photo_uri`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_favorite_photos_starred_at_millis` ON `favorite_photos` (`starred_at_millis`)"
                )
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `photo_metadata` (
                        `photo_uri` TEXT NOT NULL,
                        `star_rating` INTEGER NOT NULL DEFAULT 0,
                        `flag` TEXT NOT NULL DEFAULT 'NONE',
                        `color_label` TEXT NOT NULL DEFAULT 'NONE',
                        `updated_at_millis` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`photo_uri`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photo_metadata_star_rating` ON `photo_metadata` (`star_rating`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photo_metadata_flag` ON `photo_metadata` (`flag`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photo_metadata_color_label` ON `photo_metadata` (`color_label`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_albums` (
                        `album_id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `created_at_millis` INTEGER NOT NULL,
                        `sort_order` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`album_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_user_albums_sort_order` ON `user_albums` (`sort_order`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `album_photo_cross_ref` (
                        `album_id` TEXT NOT NULL,
                        `photo_uri` TEXT NOT NULL,
                        `added_at_millis` INTEGER NOT NULL,
                        PRIMARY KEY(`album_id`, `photo_uri`),
                        FOREIGN KEY(`album_id`) REFERENCES `user_albums`(`album_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_album_photo_cross_ref_album_id` ON `album_photo_cross_ref` (`album_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_album_photo_cross_ref_photo_uri` ON `album_photo_cross_ref` (`photo_uri`)")
            }
        }

        fun build(context: Context): PixelEdgeDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                PixelEdgeDatabase::class.java,
                AppConstants.DATABASE_NAME
            )
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7
                )
                .build()
    }
}
