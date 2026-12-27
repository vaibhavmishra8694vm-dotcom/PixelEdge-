package com.example

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.PixelEdgeDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Verifies Room migrations against all exported schema JSON snapshots present in `app/schemas/`:
 * 1.json, 2.json, 4.json, and 7.json.
 * Note: Schema snapshots 3.json, 5.json, and 6.json are missing and no git history exists in this
 * workspace, so migrations 2->3->4 and 4->5->6->7 are validated end-to-end against 4.json and 7.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DatabaseSchemaMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun existingSchemaSnapshots_arePresentAndValid() {
        listOf(1, 2, 4, 7).forEach { version ->
            val schema = loadSchemaJson(version)
            assertEquals(version, schema.getJSONObject("database").getInt("version"))
        }
    }

    @Test
    fun migrate_1_to_2_matchesSchema2() {
        withMigratedDb(
            startVersion = 1,
            endVersion = 2,
            migrations = arrayOf(PixelEdgeDatabase.MIGRATION_1_2)
        ) { db ->
            assertMatchesSchema(db, 2)
        }
    }

    @Test
    fun migrate_2_to_4_matchesSchema4() {
        withMigratedDb(
            startVersion = 2,
            endVersion = 4,
            migrations = arrayOf(
                PixelEdgeDatabase.MIGRATION_2_3,
                PixelEdgeDatabase.MIGRATION_3_4
            )
        ) { db ->
            assertMatchesSchema(db, 4)
        }
    }

    @Test
    fun migrate_4_to_7_matchesSchema7() {
        withMigratedDb(
            startVersion = 4,
            endVersion = 7,
            migrations = arrayOf(
                PixelEdgeDatabase.MIGRATION_4_5,
                PixelEdgeDatabase.MIGRATION_5_6,
                PixelEdgeDatabase.MIGRATION_6_7
            )
        ) { db ->
            assertMatchesSchema(db, 7)
        }
    }

    private fun withMigratedDb(
        startVersion: Int,
        endVersion: Int,
        migrations: Array<androidx.room.migration.Migration>,
        assertBlock: (SupportSQLiteDatabase) -> Unit
    ) {
        val dbName = "migration_${startVersion}_to_${endVersion}.db"
        val startSchema = loadSchemaJson(startVersion).getJSONObject("database")
        val callback = object : SupportSQLiteOpenHelper.Callback(endVersion) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                val entities = startSchema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val tableName = entity.getString("tableName")
                    val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                    db.execSQL(createSql)
                    val indices = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) {
                        val idxSql = indices.getJSONObject(j).getString("createSql")
                            .replace("\${TABLE_NAME}", tableName)
                        db.execSQL(idxSql)
                    }
                }
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(callback)
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            val db = helper.writableDatabase
            migrations.forEach { it.migrate(db) }
            assertBlock(db)
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    private fun assertMatchesSchema(db: SupportSQLiteDatabase, targetVersion: Int) {
        val entities = loadSchemaJson(targetVersion).getJSONObject("database").getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val tableName = entity.getString("tableName")

            val actualColumns = mutableSetOf<String>()
            db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                while (cursor.moveToNext()) {
                    actualColumns.add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
            }
            val expectedFields = entity.getJSONArray("fields")
            val expectedColumns = mutableSetOf<String>()
            for (j in 0 until expectedFields.length()) {
                expectedColumns.add(expectedFields.getJSONObject(j).getString("columnName"))
            }
            assertEquals("Column mismatch in $tableName (v$targetVersion)", expectedColumns, actualColumns)

            val actualIndices = mutableSetOf<String>()
            db.query("PRAGMA index_list(`$tableName`)").use { cursor ->
                while (cursor.moveToNext()) {
                    actualIndices.add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
            }
            val expectedIndices = entity.optJSONArray("indices")
            if (expectedIndices != null) {
                for (j in 0 until expectedIndices.length()) {
                    val idxName = expectedIndices.getJSONObject(j).getString("name")
                    assertTrue("Missing index $idxName on $tableName (v$targetVersion)", idxName in actualIndices)
                }
            }
        }
    }

    private fun loadSchemaJson(version: Int): JSONObject {
        val candidates = listOf(
            File("schemas/com.example.data.local.PixelEdgeDatabase/$version.json"),
            File("app/schemas/com.example.data.local.PixelEdgeDatabase/$version.json")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("Schema file $version.json not found in $candidates")
        return JSONObject(file.readText(Charsets.UTF_8))
    }
}
