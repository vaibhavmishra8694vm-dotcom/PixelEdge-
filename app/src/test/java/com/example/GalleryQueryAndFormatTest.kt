package com.example

import com.example.core.common.AppConstants
import com.example.data.repository.GalleryQueryEngine
import com.example.domain.model.GallerySortOrder
import com.example.domain.model.ImageFormat
import com.example.domain.model.PhotoAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryQueryAndFormatTest {

    private fun samplePhoto(
        id: Long,
        name: String,
        mime: String = "image/jpeg",
        size: Long = 1000L,
        dateMod: Long = 1000L,
        bucketId: String = "cam_bucket",
        bucketName: String = "Camera",
        relPath: String? = "DCIM/Camera/",
        cameraModel: String? = null
    ): PhotoAsset {
        val format = ImageFormat.detect(mimeType = mime, fileName = name)
        return PhotoAsset(
            id = id,
            uriString = "content://media/external/images/media/$id",
            displayName = name,
            mimeType = mime,
            format = format,
            sizeBytes = size,
            width = 4000,
            height = 3000,
            dateModifiedSeconds = dateMod,
            dateTakenMillis = dateMod * 1000L,
            bucketId = bucketId,
            bucketDisplayName = bucketName,
            relativePath = relPath,
            cameraModel = cameraModel
        )
    }

    @Test
    fun `detects all standard and pro camera RAW formats accurately`() {
        assertEquals(ImageFormat.JPEG, ImageFormat.detect("image/jpeg", "IMG_001.JPG"))
        assertEquals(ImageFormat.PNG, ImageFormat.detect("image/png", "graphic.png"))
        assertEquals(ImageFormat.WEBP, ImageFormat.detect("image/webp", "photo.webp"))
        assertEquals(ImageFormat.HEIC, ImageFormat.detect("image/heic", "IMG_002.HEIC"))
        assertEquals(ImageFormat.HEIC, ImageFormat.detect("image/heif", "IMG_003.heif"))

        val rawCases = listOf(
            "IMG_1.dng" to ImageFormat.DNG,
            "DSC001.ARW" to ImageFormat.ARW,
            "DSC002.sr2" to ImageFormat.SR2,
            "IMG_2.CR2" to ImageFormat.CR2,
            "IMG_3.cr3" to ImageFormat.CR3,
            "DSC_04.NEF" to ImageFormat.NEF,
            "DSCN01.NRW" to ImageFormat.NRW,
            "P101.ORF" to ImageFormat.ORF,
            "IMGP01.PEF" to ImageFormat.PEF,
            "DSCF1.RAF" to ImageFormat.RAF,
            "P102.RW2" to ImageFormat.RW2,
            "SAM_01.srw" to ImageFormat.SRW
        )
        rawCases.forEach { (filename, expected) ->
            val detected = ImageFormat.detect("application/octet-stream", filename)
            assertEquals("Failed for $filename", expected, detected)
            assertTrue("Expected isRaw=true for $filename", detected.isRaw)
        }
        assertFalse(ImageFormat.JPEG.isRaw)
        assertFalse(ImageFormat.HEIC.isRaw)
    }

    @Test
    fun `detects formats on Unicode emoji Hindi and RTL filenames`() {
        assertEquals(ImageFormat.DNG, ImageFormat.detect(null, "फ़ोटो_🌅_हिमालय.dng"))
        assertEquals(ImageFormat.CR3, ImageFormat.detect(null, "صورة_الشمس.CR3"))
        assertEquals(ImageFormat.HEIC, ImageFormat.detect(null, "🎉_party_2026.heic"))
    }

    @Test
    fun `builds virtual and dynamic album folders with accurate counts`() {
        val photos = listOf(
            samplePhoto(1, "A.jpg", bucketId = "b_cam", bucketName = "Camera"),
            samplePhoto(2, "B.dng", mime = "image/x-adobe-dng", bucketId = "b_cam", bucketName = "Camera"),
            samplePhoto(3, "C.nef", mime = "image/x-nikon-nef", bucketId = "b_trip", bucketName = "Trips", relPath = "Pictures/Trips/"),
            samplePhoto(4, "D.png", mime = "image/png", bucketId = "b_scr", bucketName = "Screenshots", relPath = "Pictures/Screenshots/"),
            samplePhoto(5, "E.png", mime = "image/png", bucketId = "b_scr", bucketName = "Screenshots", relPath = "Pictures/Screenshots/")
        )

        val albums = GalleryQueryEngine.buildAlbumFolders(photos)
        assertEquals(AppConstants.ALBUM_ALL_ID, albums[0].id)
        assertEquals(5, albums[0].count)

        assertEquals(AppConstants.ALBUM_CAMERA_ID, albums[1].id)
        assertEquals(2, albums[1].count)

        assertEquals(AppConstants.ALBUM_RAW_ID, albums[2].id)
        assertEquals(2, albums[2].count)

        assertEquals("Screenshots", albums[3].name)
        assertEquals(2, albums[3].count)
        assertEquals("Trips", albums[4].name)
        assertEquals(1, albums[4].count)
    }

    @Test
    fun `filters by album and searches filename format and camera model`() {
        val photos = listOf(
            samplePhoto(1, "sunset.jpg", cameraModel = "Sony A7RV"),
            samplePhoto(2, "फ़ोटो_🌅.dng", mime = "image/x-adobe-dng", cameraModel = "Pixel 9 Pro"),
            samplePhoto(3, "studio.cr3", mime = "image/x-canon-cr3", bucketId = "b_studio", bucketName = "Studio", relPath = "Pictures/Studio/")
        )

        val rawOnly = GalleryQueryEngine.filterAndSort(
            photos = photos,
            selectedAlbumId = AppConstants.ALBUM_RAW_ID,
            searchQuery = "",
            sortOrder = GallerySortOrder.NAME_ASC
        )
        assertEquals(listOf(3L, 2L), rawOnly.map { it.id })

        val byCamera = GalleryQueryEngine.filterAndSort(
            photos = photos,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "a7rv",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC
        )
        assertEquals(listOf(1L), byCamera.map { it.id })

        val byHindi = GalleryQueryEngine.filterAndSort(
            photos = photos,
            selectedAlbumId = AppConstants.ALBUM_ALL_ID,
            searchQuery = "फ़ोटो",
            sortOrder = GallerySortOrder.DATE_MODIFIED_DESC
        )
        assertEquals(listOf(2L), byHindi.map { it.id })
    }

    @Test
    fun `sorts accurately across all six GallerySortOrder modes`() {
        val photos = listOf(
            samplePhoto(1, "charlie.jpg", size = 500, dateMod = 300),
            samplePhoto(2, "Alpha.jpg", size = 2000, dateMod = 100),
            samplePhoto(3, "bravo.jpg", size = 1000, dateMod = 200)
        )

        assertEquals(listOf(1L, 3L, 2L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.DATE_MODIFIED_DESC).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.DATE_MODIFIED_ASC).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.SIZE_DESC).map { it.id })
        assertEquals(listOf(1L, 3L, 2L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.SIZE_ASC).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.NAME_ASC).map { it.id })
        assertEquals(listOf(1L, 3L, 2L), GalleryQueryEngine.sortPhotos(photos, GallerySortOrder.NAME_DESC).map { it.id })
    }
}
