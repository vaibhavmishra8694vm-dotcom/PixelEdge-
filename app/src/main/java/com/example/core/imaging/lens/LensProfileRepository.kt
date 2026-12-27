package com.example.core.imaging.lens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.core.common.AppResult
import com.example.core.common.ErrorReason
import com.example.core.imaging.raw.DngLensProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Offline summary of the available Lensfun databases shown honestly in the Optics panel.
 */
data class LensDatabaseSummary(
    val bundledLoaded: Boolean = false,
    val bundledLensCount: Int = 0,
    val bundledCameraCount: Int = 0,
    val bundledVerified: Boolean = false,
    val userImportedFiles: List<String> = emptyList(),
    val userImportedLensCount: Int = 0,
    val bundledError: String? = null
)

/**
 * Lazy, 100% offline repository for:
 * 1. Bundled official Lensfun database (`assets/lens_profiles/lensfun_db.xml.gz`, CC BY-SA 3.0)
 * 2. Optional user-imported Lensfun XML files stored under `filesDir/lens_profiles/`
 *
 * Uses zero network access and zero extra Android permissions (SAF `OpenDocument` imports).
 */
class LensProfileRepository(
    private val context: Context
) {
    private val mutex = Mutex()
    private var bundledDb: LensfunDatabase? = null
    private var bundledVerified = false
    private var bundledError: String? = null
    private var userDbs: List<Pair<String, LensfunDatabase>>? = null

    private val userDir: File
        get() = File(context.filesDir, USER_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    suspend fun getSummary(): LensDatabaseSummary = withContext(Dispatchers.IO) {
        ensureLoaded()
        val b = bundledDb
        val u = userDbs.orEmpty()
        LensDatabaseSummary(
            bundledLoaded = b != null && !b.isEmpty,
            bundledLensCount = b?.lenses?.size ?: 0,
            bundledCameraCount = b?.cameras?.size ?: 0,
            bundledVerified = bundledVerified,
            userImportedFiles = u.map { it.first },
            userImportedLensCount = u.sumOf { it.second.lenses.size },
            bundledError = bundledError
        )
    }

    suspend fun matchForPhoto(
        query: LensMatchQuery,
        embeddedDngProfile: DngLensProfile?
    ): LensMatchResult = withContext(Dispatchers.IO) {
        ensureLoaded()
        LensProfileMatcher.resolve(
            query = query,
            embeddedDngProfile = embeddedDngProfile,
            userDatabases = userDbs.orEmpty().map { it.second },
            bundledDatabase = bundledDb
        )
    }

    suspend fun findById(profileId: String): LensProfileEntry? = withContext(Dispatchers.IO) {
        if (profileId.isBlank()) return@withContext null
        ensureLoaded()
        userDbs.orEmpty().asSequence()
            .flatMap { it.second.lenses.asSequence() }
            .firstOrNull { it.id == profileId }
            ?: bundledDb?.lenses?.firstOrNull { it.id == profileId }
    }

    suspend fun searchLenses(query: String, limit: Int = 30): List<LensProfileEntry> =
        withContext(Dispatchers.IO) {
            ensureLoaded()
            LensProfileMatcher.search(
                queryText = query,
                userDatabases = userDbs.orEmpty().map { it.second },
                bundledDatabase = bundledDb,
                limit = limit
            )
        }

    /**
     * Validates and stores a user-selected Lensfun XML file into `filesDir/lens_profiles/`.
     */
    suspend fun importXmlFromUri(uri: Uri): AppResult<LensfunDatabase> = withContext(Dispatchers.IO) {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                readBounded(stream, MAX_IMPORT_BYTES)
            }
        } catch (t: Throwable) {
            return@withContext AppResult.Error(
                message = "Could not read selected XML file: ${t.localizedMessage ?: "I/O error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        } ?: return@withContext AppResult.Error(
            message = "Selected Lensfun XML file is unavailable.",
            reason = ErrorReason.FILE_NOT_FOUND
        )

        val rawName = resolveDisplayName(uri) ?: "custom_lensfun.xml"
        val safeName = sanitizeFileName(rawName)
        val parsed = LensfunXmlParser.parseBytes(
            bytes = bytes,
            source = LensProfileSource.LENSFUN_USER_IMPORTED,
            sourceFileName = safeName
        )
        val db = parsed.getOrElse { err ->
            return@withContext AppResult.Error(
                message = err.message ?: "Invalid Lensfun XML file.",
                cause = err,
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }
        if (db.lenses.isEmpty()) {
            return@withContext AppResult.Error(
                message = "XML parsed cleanly, but contains zero <lens> profiles.",
                reason = ErrorReason.CORRUPTED_IMAGE
            )
        }

        val target = File(userDir, safeName)
        return@withContext try {
            mutex.withLock {
                val tmp = File(userDir, "$safeName.tmp")
                try {
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
                userDbs = null // Force clean reload on next query
            }
            ensureLoaded()
            AppResult.Success(db)
        } catch (t: Throwable) {
            AppResult.Error(
                message = "Failed to save imported Lensfun XML: ${t.localizedMessage ?: "disk error"}",
                cause = t,
                reason = ErrorReason.IO_FAILURE
            )
        }
    }

    suspend fun removeImportedFile(fileName: String): Boolean = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName)
        mutex.withLock {
            val target = File(userDir, safeName)
            val deleted = if (target.exists() && target.parentFile == userDir) target.delete() else false
            if (deleted) {
                userDbs = null
            }
            deleted
        }
    }

    private suspend fun ensureLoaded() {
        mutex.withLock {
            if (bundledDb == null && bundledError == null) {
                loadBundledLocked()
            }
            if (userDbs == null) {
                loadUserDatabasesLocked()
            }
        }
    }

    private fun loadBundledLocked() {
        runCatching {
            val gzBytes = context.assets.open(LensfunDatabase.BUNDLED_ASSET_PATH).use { it.readBytes() }
            val actualSha = LensfunXmlParser.sha256Hex(gzBytes)
            val hashMatches = actualSha.equals(LensfunDatabase.BUNDLED_SHA256, ignoreCase = true)
            if (!hashMatches) {
                bundledError = "Bundled Lensfun DB checksum mismatch."
                bundledVerified = false
                bundledDb = LensfunDatabase.EMPTY
                return
            }
            val parsed = GZIPInputStream(gzBytes.inputStream()).use { gzStream ->
                LensfunXmlParser.parseStream(
                    inputStream = gzStream,
                    source = LensProfileSource.LENSFUN_BUNDLED,
                    sourceFileName = "lensfun_db.xml.gz"
                )
            }
            val db = parsed.getOrThrow()
            bundledDb = db
            bundledVerified = true
            bundledError = null
        }.onFailure { err ->
            bundledError = err.message ?: "Bundled Lensfun DB unavailable"
            bundledVerified = false
            bundledDb = LensfunDatabase.EMPTY
        }
    }

    private fun loadUserDatabasesLocked() {
        val loaded = mutableListOf<Pair<String, LensfunDatabase>>()
        val files = userDir.listFiles { f -> f.isFile && f.name.endsWith(".xml", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase(Locale.US) }
            .orEmpty()
        for (file in files) {
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            val db = LensfunXmlParser.parseBytes(
                bytes = bytes,
                source = LensProfileSource.LENSFUN_USER_IMPORTED,
                sourceFileName = file.name
            ).getOrNull() ?: continue
            if (db.lenses.isNotEmpty()) {
                loaded.add(file.name to db)
            }
        }
        userDbs = loaded
    }

    private fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    internal fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_', '.')
            .ifEmpty { "custom_lensfun" }
        val stem = if (base.endsWith(".xml", ignoreCase = true)) {
            base.dropLast(4)
        } else {
            base
        }.trim('_', '.').ifEmpty { "custom_lensfun" }
        val truncatedStem = stem.take(MAX_FILE_NAME_LENGTH - 4)
            .trimEnd('_', '.')
            .ifEmpty { "custom_lensfun" }
        return "$truncatedStem.xml"
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(16 * 1024)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Lensfun XML exceeds 16 MiB safety limit.")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private const val USER_DIR_NAME = "lens_profiles"
        private const val MAX_IMPORT_BYTES = 16 * 1024 * 1024
        private const val MAX_FILE_NAME_LENGTH = 80
    }
}
