package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.core.common.AppResult
import com.example.core.common.DefaultDispatcherProvider
import com.example.core.common.ErrorReason
import com.example.core.common.UriFileHelper
import com.example.core.storage.SafDocumentHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class UriSecurityAndSafHelperTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun validateImageUri_rejectsAppPrivateDirectories() {
        val privateTargets = listOf(
            File(context.applicationInfo.dataDir, "secret_root.jpg"),
            File(context.filesDir, "private_photo.jpg"),
            File(context.cacheDir, "cached_temp.jpg"),
            File(context.noBackupFilesDir, "nobackup.jpg")
        )

        for (target in privateTargets) {
            target.parentFile?.mkdirs()
            target.writeBytes(byteArrayOf(1, 2, 3, 4))
            val uri = Uri.fromFile(target)

            assertTrue("Expected private rejection for ${target.path}", UriFileHelper.isAppPrivateFileUri(context, uri))
            val result = UriFileHelper.validateImageUri(context, uri)
            assertTrue("Expected AppResult.Error for ${target.path}", result is AppResult.Error)
            assertEquals(ErrorReason.PERMISSION_DENIED, (result as AppResult.Error).reason)
        }
    }

    @Test
    fun validateImageUri_rejectsTraversalAndSymlinkIntoPrivateStorage() {
        val secret = File(context.filesDir, "secret.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val traversalPath = File(context.cacheDir, "../files/secret.png")
        val traversalUri = Uri.parse("file://${traversalPath.path}")
        assertTrue(UriFileHelper.isAppPrivateFileUri(context, traversalUri))
        val traversalRes = UriFileHelper.validateImageUri(context, traversalUri)
        assertTrue(traversalRes is AppResult.Error)
        assertEquals(ErrorReason.PERMISSION_DENIED, (traversalRes as AppResult.Error).reason)

        val outsideDir = Files.createTempDirectory("pixeledge_outside_").toFile()
        try {
            val linkFile = File(outsideDir, "link_to_secret.png")
            Files.createSymbolicLink(linkFile.toPath(), secret.toPath())
            val linkUri = Uri.fromFile(linkFile)
            assertTrue(UriFileHelper.isAppPrivateFileUri(context, linkUri))
            val linkRes = UriFileHelper.validateImageUri(context, linkUri)
            assertTrue(linkRes is AppResult.Error)
            assertEquals(ErrorReason.PERMISSION_DENIED, (linkRes as AppResult.Error).reason)
        } finally {
            outsideDir.deleteRecursively()
        }
    }

    @Test
    fun validateImageUri_allowsExternalFilesEvenWithMatchingPrefix() {
        val dataDir = File(context.applicationInfo.dataDir).canonicalFile
        val siblingDir = File(dataDir.parentFile, "${dataDir.name}_public").apply {
            mkdirs()
        }
        try {
            val publicFile = File(siblingDir, "public_photo.jpg").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
            }
            val uri = Uri.fromFile(publicFile)
            assertFalse(UriFileHelper.isAppPrivateFileUri(context, uri))
            val result = UriFileHelper.validateImageUri(context, uri)
            assertTrue("Expected AppResult.Success, got $result", result is AppResult.Success)
        } finally {
            siblingDir.deleteRecursively()
        }
    }

    @Test
    fun extractExternalImageUri_blocksPrivateViewAndSendIntents() {
        val helper = SafDocumentHelper(context, DefaultDispatcherProvider())
        val secret = File(context.filesDir, "shared_secret.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val secretUri = Uri.fromFile(secret)

        val viewIntent = Intent(Intent.ACTION_VIEW).apply { data = secretUri }
        val sendIntent = Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, secretUri) }
        assertNull(helper.extractExternalImageUri(viewIntent))
        assertNull(helper.extractExternalImageUri(sendIntent))

        val outsideDir = Files.createTempDirectory("pixeledge_ext_").toFile()
        try {
            val okFile = File(outsideDir, "ok.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val okUri = Uri.fromFile(okFile)
            val okIntent = Intent(Intent.ACTION_VIEW).apply { data = okUri }
            assertNotNull(helper.extractExternalImageUri(okIntent))
        } finally {
            outsideDir.deleteRecursively()
        }
    }
}
