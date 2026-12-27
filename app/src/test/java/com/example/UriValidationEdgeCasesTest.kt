package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.common.UriFileHelper
import com.example.core.ml.HardwareProfileInspector
import com.example.domain.model.ImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UriValidationEdgeCasesTest {

    @Test
    fun `rejects zero-byte missing and unsupported MIME metadata`() {
        val missing = UriFileHelper.validateMetadata(
            scheme = "content",
            displayName = "deleted.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 2048L,
            exists = false
        )
        assertTrue(missing is AppResult.Error && missing.reason == ErrorReason.FILE_NOT_FOUND)

        val zeroByte = UriFileHelper.validateMetadata(
            scheme = "content",
            displayName = "corrupt.dng",
            mimeType = "image/x-adobe-dng",
            sizeBytes = 0L,
            exists = true
        )
        assertTrue(zeroByte is AppResult.Error && zeroByte.reason == ErrorReason.ZERO_BYTE_FILE)

        val badMime = UriFileHelper.validateMetadata(
            scheme = "content",
            displayName = "document.pdf",
            mimeType = "application/pdf",
            sizeBytes = 4096L,
            exists = true
        )
        assertTrue(badMime is AppResult.Error && badMime.reason == ErrorReason.UNSUPPORTED_MIME)

        val badScheme = UriFileHelper.validateMetadata(
            scheme = "https",
            displayName = "remote.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 4096L,
            exists = true
        )
        assertTrue(badScheme is AppResult.Error && badScheme.reason == ErrorReason.UNSUPPORTED_MIME)
    }

    @Test
    fun `validates real local file URIs including zero-byte missing and Unicode RAW names`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = java.nio.file.Files.createTempDirectory("uri_validation_test_").toFile()
        try {
            val zeroFile = File(tempDir, "empty.jpg").apply { writeBytes(ByteArray(0)) }
            val zeroResult = UriFileHelper.validateImageUri(context, Uri.fromFile(zeroFile))
            assertTrue(zeroResult is AppResult.Error && zeroResult.reason == ErrorReason.ZERO_BYTE_FILE)

            val missingFile = File(tempDir, "does_not_exist.dng")
            val missingResult = UriFileHelper.validateImageUri(context, Uri.fromFile(missingFile))
            assertTrue(missingResult is AppResult.Error && missingResult.reason == ErrorReason.FILE_NOT_FOUND)

            val unicodeRaw = File(tempDir, "फ़ोटो_🌅_raw.dng").apply { writeBytes(byteArrayOf(0x49, 0x49, 0x2A, 0x00)) }
            val validResult = UriFileHelper.validateImageUri(context, Uri.fromFile(unicodeRaw))
            assertTrue(validResult is AppResult.Success)
            val descriptor = (validResult as AppResult.Success).data
            assertEquals(ImageFormat.DNG, descriptor.format)
            assertEquals("फ़ोटो_🌅_raw.dng", descriptor.displayName)
            assertEquals(4L, descriptor.sizeBytes)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `computes safe GPU tile size from RAM and max texture size`() {
        val lowMemTile = HardwareProfileInspector.computeRecommendedTileSize(
            totalRamBytes = 3L * 1024L * 1024L * 1024L,
            isLowMemory = true,
            maxTextureSize = 8192
        )
        assertEquals(512, lowMemTile)

        val highMemTile = HardwareProfileInspector.computeRecommendedTileSize(
            totalRamBytes = 12L * 1024L * 1024L * 1024L,
            isLowMemory = false,
            maxTextureSize = 16384
        )
        assertEquals(2048, highMemTile)
    }
}
