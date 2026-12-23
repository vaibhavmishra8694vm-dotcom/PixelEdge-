package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.common.AppConstants
import com.example.core.common.DispatcherProvider
import com.example.data.local.FavoritePhotoEntity
import com.example.data.local.PixelEdgeDatabase
import com.example.data.repository.GalleryQueryEngine
import com.example.data.repository.LibraryBackupCodec
import com.example.data.repository.LibraryOrganizationRepository
import com.example.domain.model.AdvancedGalleryFilters
import com.example.domain.model.GalleryLibraryFilter
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import com.example.domain.model.PhotoColorLabel
import com.example.domain.model.PhotoFlag
import com.example.domain.model.PhotoMetadata
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class Phase1LibraryOrganizationTest {

    private lateinit var context: Context
    private lateinit var database: PixelEdgeDatabase
    private lateinit var repository: LibraryOrganizationRepository

    private val testDispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val unconfined: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, PixelEdgeDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = LibraryOrganizationRepository(
            dao = database.libraryOrganizationDao(),
            dispatchers = testDispatchers
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun photo(
        id: Long,
        bucket: String = "cam",
        bucketName: String = "Camera",
        format: ImageFormat = ImageFormat.JPEG,
        modified: Long = 1_700_000_000L + id
    ) = PhotoAsset(
        id = id,
        uriString = "content://media/external/images/media/$id",
        displayName = "IMG_$id.${format.displayLabel.lowercase()}",
        mimeType = "image/jpeg",
        format = format,
        sizeBytes = 1_000_000L + id,
        width = 4000,
        height = 3000,
        dateModifiedSeconds = modified,
        dateTakenMillis = modified * 1000L,
        bucketId = bucket,
        bucketDisplayName = bucketName,
        relativePath = "DCIM/$bucketName/"
    )

    @Test
    fun migration6To7CreatesNewTablesAndPreservesExistingFavorites() {
        val dbName = "migration_6_7_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val factory = FrameworkSQLiteOpenHelperFactory()
        val helper = factory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE `favorite_photos` (`photo_uri` TEXT NOT NULL, `starred_at_millis` INTEGER NOT NULL, PRIMARY KEY(`photo_uri`))"
                        )
                        db.execSQL(
                            "INSERT INTO `favorite_photos` (`photo_uri`, `starred_at_millis`) VALUES ('content://media/1', 123456)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val supportDb = helper.writableDatabase
            PixelEdgeDatabase.MIGRATION_6_7.migrate(supportDb)

            // Existing v6 favorite preserved
            supportDb.query("SELECT photo_uri, starred_at_millis FROM favorite_photos").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("content://media/1", c.getString(0))
                assertEquals(123456L, c.getLong(1))
            }

            // New tables exist and accept inserts
            supportDb.execSQL(
                "INSERT INTO `photo_metadata` (`photo_uri`, `star_rating`, `flag`, `color_label`, `updated_at_millis`) VALUES ('content://media/1', 5, 'PICK', 'GREEN', 999)"
            )
            supportDb.execSQL(
                "INSERT INTO `user_albums` (`album_id`, `name`, `created_at_millis`, `sort_order`) VALUES ('alb_1', 'Trips', 999, 0)"
            )
            supportDb.execSQL(
                "INSERT INTO `album_photo_cross_ref` (`album_id`, `photo_uri`, `added_at_millis`) VALUES ('alb_1', 'content://media/1', 999)"
            )
            supportDb.query("SELECT COUNT(*) FROM photo_metadata").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            supportDb.query("SELECT COUNT(*) FROM album_photo_cross_ref").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
        } finally {
            helper.close()
            dbFile.delete()
        }
    }

    @Test
    fun daoCrudRatingsFlagsColorLabelsAndAlbumCascadeDelete() = runTest {
        val uri1 = "content://media/external/images/media/1"
        val uri2 = "content://media/external/images/media/2"

        // Star toggle sets then clears when same star tapped
        assertEquals(4, repository.toggleStarRating(uri1, 4))
        assertEquals(4, repository.observeMetadataByUri().first()[uri1]?.starRating)
        assertEquals(0, repository.toggleStarRating(uri1, 4))
        // Empty metadata row removed automatically
        assertNull(repository.observeMetadataByUri().first()[uri1])

        // Flags and color labels
        repository.setFlag(listOf(uri1, uri2), PhotoFlag.PICK)
        repository.setColorLabel(listOf(uri1), PhotoColorLabel.BLUE)
        val metaMap = repository.observeMetadataByUri().first()
        assertEquals(PhotoFlag.PICK, metaMap[uri1]?.flag)
        assertEquals(PhotoColorLabel.BLUE, metaMap[uri1]?.colorLabel)
        assertEquals(PhotoFlag.PICK, metaMap[uri2]?.flag)

        // Album CRUD + cross-ref cascade delete
        val album = repository.createAlbum("Landscapes")
        assertNotNull(album)
        repository.addPhotosToAlbum(album!!.albumId, listOf(uri1, uri2))
        assertEquals(setOf(uri1, uri2), repository.observeAlbumPhotoUrisMap().first()[album.albumId])

        repository.renameAlbum(album.albumId, "Mountains")
        assertEquals("Mountains", repository.observeAlbums().first().single().name)

        repository.removePhotosFromAlbum(album.albumId, listOf(uri2))
        assertEquals(setOf(uri1), repository.observeAlbumPhotoUrisMap().first()[album.albumId])

        repository.deleteAlbum(album.albumId)
        assertTrue(repository.observeAlbums().first().isEmpty())
        assertTrue(repository.observeAlbumPhotoUrisMap().first().isEmpty())
    }

    @Test
    fun galleryQueryEngineCombinesAllFiltersAndSortsByRating() {
        val p1 = photo(1, bucket = "cam", bucketName = "Camera", format = ImageFormat.DNG, modified = 100)
        val p2 = photo(2, bucket = "cam", bucketName = "Camera", format = ImageFormat.JPEG, modified = 200)
        val p3 = photo(3, bucket = "dl", bucketName = "Downloads", format = ImageFormat.JPEG, modified = 300)
        val p4 = photo(4, bucket = "cam", bucketName = "Camera", format = ImageFormat.DNG, modified = 400)
        val all = listOf(p1, p2, p3, p4)

        val meta = mapOf(
            p1.uriString to PhotoMetadata(p1.uriString, starRating = 5, flag = PhotoFlag.PICK, colorLabel = PhotoColorLabel.GREEN),
            p2.uriString to PhotoMetadata(p2.uriString, starRating = 3, flag = PhotoFlag.REJECT, colorLabel = PhotoColorLabel.RED),
            p3.uriString to PhotoMetadata(p3.uriString, starRating = 4, flag = PhotoFlag.PICK, colorLabel = PhotoColorLabel.GREEN),
            p4.uriString to PhotoMetadata(p4.uriString, starRating = 2, flag = PhotoFlag.NONE, colorLabel = PhotoColorLabel.GREEN)
        )
        val favorites = setOf(p1.uriString, p3.uriString)
        val edited = setOf(p1.uriString, p2.uriString, p3.uriString)
        val albumLinks = mapOf("best" to setOf(p1.uriString, p3.uriString, p4.uriString))

        // hideRejectedInAll hides p2 in All view
        val hiddenRejected = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
            metadataByUri = meta,
            hideRejectedInAll = true
        )
        assertEquals(listOf(p4, p3, p1), hiddenRejected)

        // Explicit Reject filter still shows p2 even when hideRejectedInAll is true
        val onlyRejected = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC,
            metadataByUri = meta,
            advancedFilters = AdvancedGalleryFilters(flagFilter = PhotoFlag.REJECT),
            hideRejectedInAll = true
        )
        assertEquals(listOf(p2), onlyRejected)

        // Combined: RAW + Edited + 4+ stars + Pick + Green + user album "best"
        val combined = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_RAW_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.RATING_DESC,
            libraryFilter = GalleryLibraryFilter.EDITED_PXE,
            favoriteUris = favorites,
            projectLinkedUris = edited,
            metadataByUri = meta,
            advancedFilters = AdvancedGalleryFilters(
                minRating = 4,
                flagFilter = PhotoFlag.PICK,
                colorLabelFilter = PhotoColorLabel.GREEN,
                userAlbumId = "best"
            ),
            albumPhotoUrisById = albumLinks
        )
        assertEquals(listOf(p1), combined)

        // Sort by rating ascending & descending
        val desc = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.RATING_DESC,
            metadataByUri = meta
        )
        assertEquals(listOf(p1, p3, p2, p4), desc)

        val asc = GalleryQueryEngine.filterAndSort(
            photos = all,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.RATING_ASC,
            metadataByUri = meta
        )
        assertEquals(listOf(p4, p2, p3, p1), asc)
    }

    @Test
    fun cleanupMissingPhotosRemovesOnlyStaleRows() = runTest {
        val keepUri = "content://media/external/images/media/keep"
        val staleUri = "content://media/external/images/media/deleted"

        repository.setStarRating(listOf(keepUri, staleUri), 5)
        database.libraryOrganizationDao().insertAllFavoritesIgnore(
            listOf(FavoritePhotoEntity(keepUri, 1L), FavoritePhotoEntity(staleUri, 2L))
        )
        val album = repository.createAlbum("Keepers")!!
        repository.addPhotosToAlbum(album.albumId, listOf(keepUri, staleUri))

        val removed = repository.cleanupMissingPhotos(setOf(keepUri))
        assertEquals(3, removed)
        assertEquals(setOf(keepUri), repository.observeMetadataByUri().first().keys)
        assertEquals(setOf(keepUri), repository.observeAlbumPhotoUrisMap().first()[album.albumId])
        assertEquals(listOf(keepUri), database.libraryOrganizationDao().getAllFavorites().map { it.photoUri })
    }

    @Test
    fun backupRoundTripMergeAndCorruptRejection() = runTest {
        val uri1 = "content://media/external/images/media/1"
        val uri2 = "content://media/external/images/media/2"
        repository.setStarRating(listOf(uri1), 5)
        repository.setFlag(listOf(uri1), PhotoFlag.PICK)
        repository.setColorLabel(listOf(uri1), PhotoColorLabel.PURPLE)
        database.libraryOrganizationDao().insertAllFavoritesIgnore(listOf(FavoritePhotoEntity(uri1, 100L)))
        val album = repository.createAlbum("Vacation")!!
        repository.addPhotosToAlbum(album.albumId, listOf(uri1))

        val json = repository.buildBackupJson()

        // Wipe DB and add one newer/independent local record to verify merge-on-restore
        database.clearAllTables()
        repository.setStarRating(listOf(uri2), 3)

        val restored = repository.restoreBackupJson(json)
        assertTrue(restored.isSuccess)
        val meta = repository.observeMetadataByUri().first()
        assertEquals(5, meta[uri1]?.starRating)
        assertEquals(PhotoFlag.PICK, meta[uri1]?.flag)
        assertEquals(PhotoColorLabel.PURPLE, meta[uri1]?.colorLabel)
        // Local uri2 preserved by merge
        assertEquals(3, meta[uri2]?.starRating)
        assertEquals(listOf("Vacation"), repository.observeAlbums().first().map { it.name })
        assertEquals(setOf(uri1), repository.observeAlbumPhotoUrisMap().first()[album.albumId])

        // Corrupt, empty, wrong-format, and unsupported-version inputs never throw
        assertTrue(LibraryBackupCodec.decode(null).isFailure)
        assertTrue(LibraryBackupCodec.decode("").isFailure)
        assertTrue(LibraryBackupCodec.decode("{not json").isFailure)
        assertTrue(LibraryBackupCodec.decode("""{"format":"other","version":1}""").isFailure)
        assertTrue(
            LibraryBackupCodec.decode("""{"format":"pixeledge_library_backup","version":99}""").isFailure
        )
    }
}
