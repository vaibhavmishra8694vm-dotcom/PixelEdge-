package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.common.DispatcherProvider
import com.example.data.local.AlbumPhotoCrossRefEntity
import com.example.data.local.FavoritePhotoEntity
import com.example.data.local.LibraryOrganizationDao
import com.example.data.local.PhotoMetadataEntity
import com.example.data.local.PixelEdgeDatabase
import com.example.data.local.UserAlbumEntity
import com.example.domain.model.PhotoColorLabel
import com.example.domain.model.PhotoFlag
import com.example.domain.model.PhotoMetadata
import com.example.domain.model.UserAlbum
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Versioned JSON snapshot of app-only gallery organization data (favorites, ratings, flags,
 * color labels, and user-created albums). Exported/restored via SAF.
 */
data class LibraryBackupPayload(
    val format: String = FORMAT_ID,
    val version: Int = CURRENT_VERSION,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val favoriteUris: List<String> = emptyList(),
    val metadata: List<PhotoMetadata> = emptyList(),
    val albums: List<UserAlbum> = emptyList(),
    val albumPhotoLinks: List<Pair<String, String>> = emptyList()
) {
    companion object {
        const val FORMAT_ID = "pixeledge_library_backup"
        const val CURRENT_VERSION = 1
    }
}

data class LibraryBackupRestoreResult(
    val favoritesRestored: Int,
    val metadataRestored: Int,
    val albumsRestored: Int,
    val linksRestored: Int
)

/**
 * Safe, zero-crash JSON codec for library backup & restore files.
 */
object LibraryBackupCodec {

    fun encode(payload: LibraryBackupPayload): String {
        val root = JSONObject()
        root.put("format", payload.format)
        root.put("version", payload.version)
        root.put("exportedAtMillis", payload.exportedAtMillis)

        val favArr = JSONArray()
        payload.favoriteUris.distinct().forEach { favArr.put(it) }
        root.put("favorites", favArr)

        val metaArr = JSONArray()
        payload.metadata.forEach { m ->
            val s = m.sanitized()
            if (!s.isEmpty) {
                metaArr.put(
                    JSONObject()
                        .put("uri", s.photoUri)
                        .put("rating", s.starRating)
                        .put("flag", s.flag.name)
                        .put("color", s.colorLabel.name)
                        .put("updatedAtMillis", s.updatedAtMillis)
                )
            }
        }
        root.put("metadata", metaArr)

        val albumArr = JSONArray()
        payload.albums.forEach { a ->
            albumArr.put(
                JSONObject()
                    .put("id", a.albumId)
                    .put("name", a.name)
                    .put("createdAtMillis", a.createdAtMillis)
                    .put("sortOrder", a.sortOrder)
            )
        }
        root.put("albums", albumArr)

        val linkArr = JSONArray()
        payload.albumPhotoLinks.distinct().forEach { (albumId, photoUri) ->
            linkArr.put(
                JSONObject()
                    .put("albumId", albumId)
                    .put("uri", photoUri)
            )
        }
        root.put("albumPhotos", linkArr)
        return root.toString(2)
    }

    /**
     * Validates and parses a backup JSON string. Never throws; returns `null` on corrupt,
     * truncated, unsupported-version, or non-backup files.
     */
    fun decode(rawJson: String?): Result<LibraryBackupPayload> {
        if (rawJson.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Backup file is empty."))
        }
        return runCatching {
            val root = JSONObject(rawJson)
            val format = root.optString("format", "")
            if (format != LibraryBackupPayload.FORMAT_ID) {
                throw IllegalArgumentException("Unrecognized backup file format.")
            }
            val version = root.optInt("version", -1)
            if (version < 1 || version > LibraryBackupPayload.CURRENT_VERSION) {
                throw IllegalArgumentException("Unsupported backup version: $version.")
            }

            val favorites = ArrayList<String>()
            val favArr = root.optJSONArray("favorites")
            if (favArr != null) {
                for (i in 0 until favArr.length()) {
                    val uri = favArr.optString(i, "").trim()
                    if (uri.isNotEmpty() && uri.length <= 2048) favorites.add(uri)
                }
            }

            val metadata = ArrayList<PhotoMetadata>()
            val metaArr = root.optJSONArray("metadata")
            if (metaArr != null) {
                for (i in 0 until metaArr.length()) {
                    val obj = metaArr.optJSONObject(i) ?: continue
                    val uri = obj.optString("uri", "").trim()
                    if (uri.isEmpty() || uri.length > 2048) continue
                    val rating = obj.optInt("rating", 0).coerceIn(0, 5)
                    val flag = PhotoFlag.fromKey(obj.optString("flag", "NONE"))
                    val color = PhotoColorLabel.fromKey(obj.optString("color", "NONE"))
                    val updated = obj.optLong("updatedAtMillis", 0L).coerceAtLeast(0L)
                    val item = PhotoMetadata(uri, rating, flag, color, updated)
                    if (!item.isEmpty) metadata.add(item)
                }
            }

            val albums = ArrayList<UserAlbum>()
            val validAlbumIds = HashSet<String>()
            val albumArr = root.optJSONArray("albums")
            if (albumArr != null) {
                for (i in 0 until albumArr.length()) {
                    val obj = albumArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim().take(80)
                    if (id.isEmpty() || name.isEmpty()) continue
                    if (validAlbumIds.add(id)) {
                        albums.add(
                            UserAlbum(
                                albumId = id,
                                name = name,
                                createdAtMillis = obj.optLong("createdAtMillis", 0L).coerceAtLeast(0L),
                                sortOrder = obj.optInt("sortOrder", i)
                            )
                        )
                    }
                }
            }

            val links = ArrayList<Pair<String, String>>()
            val linkArr = root.optJSONArray("albumPhotos")
            if (linkArr != null) {
                for (i in 0 until linkArr.length()) {
                    val obj = linkArr.optJSONObject(i) ?: continue
                    val albumId = obj.optString("albumId", "").trim()
                    val uri = obj.optString("uri", "").trim()
                    if (albumId in validAlbumIds && uri.isNotEmpty() && uri.length <= 2048) {
                        links.add(albumId to uri)
                    }
                }
            }

            LibraryBackupPayload(
                format = format,
                version = version,
                exportedAtMillis = root.optLong("exportedAtMillis", 0L).coerceAtLeast(0L),
                favoriteUris = favorites.distinct(),
                metadata = metadata,
                albums = albums,
                albumPhotoLinks = links.distinct()
            )
        }
    }
}

/**
 * Repository owning ratings, flags, color labels, user albums, orphan cleanup, and
 * versioned JSON backup/restore.
 */
class LibraryOrganizationRepository(
    private val dao: LibraryOrganizationDao,
    private val dispatchers: DispatcherProvider,
    private val database: PixelEdgeDatabase? = null
) {

    private suspend fun <T> inTransaction(block: suspend () -> T): T =
        if (database != null) database.withTransaction(block) else block()

    internal fun isMediaStoreUri(uri: String): Boolean =
        uri.startsWith("content://media/", ignoreCase = true)

    fun observeMetadataByUri(): Flow<Map<String, PhotoMetadata>> =
        dao.observeAllMetadata().map { rows ->
            rows.associate { row ->
                row.photoUri to PhotoMetadata(
                    photoUri = row.photoUri,
                    starRating = row.starRating.coerceIn(0, 5),
                    flag = PhotoFlag.fromKey(row.flag),
                    colorLabel = PhotoColorLabel.fromKey(row.colorLabel),
                    updatedAtMillis = row.updatedAtMillis
                )
            }
        }

    fun observeAlbums(): Flow<List<UserAlbum>> =
        dao.observeAllAlbums().map { rows ->
            rows.map { it.toDomain() }
        }

    fun observeAlbumPhotoUrisMap(): Flow<Map<String, Set<String>>> =
        dao.observeAllAlbumCrossRefs().map { refs ->
            val map = LinkedHashMap<String, LinkedHashSet<String>>()
            for (ref in refs) {
                map.getOrPut(ref.albumId) { LinkedHashSet() }.add(ref.photoUri)
            }
            map
        }

    suspend fun setStarRating(photoUris: Collection<String>, rating: Int) = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val clean = rating.coerceIn(0, 5)
        inTransaction {
            for (uri in photoUris) {
                val existing = dao.getMetadataByUri(uri)
                val next = PhotoMetadata(
                    photoUri = uri,
                    starRating = clean,
                    flag = PhotoFlag.fromKey(existing?.flag),
                    colorLabel = PhotoColorLabel.fromKey(existing?.colorLabel),
                    updatedAtMillis = now
                )
                persistOrDelete(next)
            }
        }
    }

    suspend fun toggleStarRating(photoUri: String, tappedStar: Int): Int = withContext(dispatchers.io) {
        val cleanStar = tappedStar.coerceIn(1, 5)
        inTransaction {
            val existing = dao.getMetadataByUri(photoUri)
            val currentRating = existing?.starRating?.coerceIn(0, 5) ?: 0
            val nextRating = if (currentRating == cleanStar) 0 else cleanStar
            val next = PhotoMetadata(
                photoUri = photoUri,
                starRating = nextRating,
                flag = PhotoFlag.fromKey(existing?.flag),
                colorLabel = PhotoColorLabel.fromKey(existing?.colorLabel),
                updatedAtMillis = System.currentTimeMillis()
            )
            persistOrDelete(next)
            nextRating
        }
    }

    suspend fun setFlag(photoUris: Collection<String>, flag: PhotoFlag) = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        inTransaction {
            for (uri in photoUris) {
                val existing = dao.getMetadataByUri(uri)
                val next = PhotoMetadata(
                    photoUri = uri,
                    starRating = existing?.starRating?.coerceIn(0, 5) ?: 0,
                    flag = flag,
                    colorLabel = PhotoColorLabel.fromKey(existing?.colorLabel),
                    updatedAtMillis = now
                )
                persistOrDelete(next)
            }
        }
    }

    suspend fun toggleFlag(photoUri: String, tappedFlag: PhotoFlag): PhotoFlag = withContext(dispatchers.io) {
        inTransaction {
            val existing = dao.getMetadataByUri(photoUri)
            val current = PhotoFlag.fromKey(existing?.flag)
            val next = if (current == tappedFlag) PhotoFlag.NONE else tappedFlag
            val updated = PhotoMetadata(
                photoUri = photoUri,
                starRating = existing?.starRating?.coerceIn(0, 5) ?: 0,
                flag = next,
                colorLabel = PhotoColorLabel.fromKey(existing?.colorLabel),
                updatedAtMillis = System.currentTimeMillis()
            )
            persistOrDelete(updated)
            next
        }
    }

    suspend fun setColorLabel(photoUris: Collection<String>, color: PhotoColorLabel) = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        inTransaction {
            for (uri in photoUris) {
                val existing = dao.getMetadataByUri(uri)
                val next = PhotoMetadata(
                    photoUri = uri,
                    starRating = existing?.starRating?.coerceIn(0, 5) ?: 0,
                    flag = PhotoFlag.fromKey(existing?.flag),
                    colorLabel = color,
                    updatedAtMillis = now
                )
                persistOrDelete(next)
            }
        }
    }

    suspend fun createAlbum(name: String): UserAlbum? = withContext(dispatchers.io) {
        val trimmed = name.trim().take(80)
        if (trimmed.isEmpty()) return@withContext null
        val existing = dao.getAllAlbums()
        val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val entity = UserAlbumEntity(
            albumId = UUID.randomUUID().toString(),
            name = trimmed,
            createdAtMillis = System.currentTimeMillis(),
            sortOrder = nextOrder
        )
        dao.upsertAlbum(entity)
        entity.toDomain()
    }

    suspend fun renameAlbum(albumId: String, newName: String) = withContext(dispatchers.io) {
        val trimmed = newName.trim().take(80)
        if (trimmed.isNotEmpty()) {
            dao.renameAlbum(albumId, trimmed)
        }
    }

    suspend fun deleteAlbum(albumId: String) = withContext(dispatchers.io) {
        dao.deleteAlbumById(albumId)
    }

    suspend fun addPhotosToAlbum(albumId: String, photoUris: Collection<String>) = withContext(dispatchers.io) {
        if (photoUris.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val refs = photoUris.distinct().map { uri ->
            AlbumPhotoCrossRefEntity(
                albumId = albumId,
                photoUri = uri,
                addedAtMillis = now
            )
        }
        dao.insertAllAlbumPhotoCrossRefs(refs)
    }

    suspend fun removePhotosFromAlbum(albumId: String, photoUris: Collection<String>) = withContext(dispatchers.io) {
        if (photoUris.isEmpty()) return@withContext
        photoUris.distinct().chunked(250).forEach { chunk ->
            dao.removePhotosFromAlbum(albumId, chunk)
        }
    }

    /**
     * Removes metadata, album cross-refs, and favorite rows for URIs that no longer exist
     * in the device library. Runs safely in chunks to stay below SQLite's bind-parameter limit.
     */
    suspend fun cleanupMissingPhotos(existingUris: Set<String>): Int = withContext(dispatchers.io) {
        if (existingUris.isEmpty()) return@withContext 0
        inTransaction {
            val staleMeta = dao.getAllMetadata()
                .map { it.photoUri }
                .filter { isMediaStoreUri(it) && it !in existingUris }
            val staleRefs = dao.getAllAlbumCrossRefs()
                .map { it.photoUri }
                .distinct()
                .filter { isMediaStoreUri(it) && it !in existingUris }
            val staleFavs = dao.getAllFavorites()
                .map { it.photoUri }
                .filter { isMediaStoreUri(it) && it !in existingUris }

            staleMeta.chunked(250).forEach { dao.deleteMetadataByUris(it) }
            staleRefs.chunked(250).forEach { dao.deleteCrossRefsByUris(it) }
            staleFavs.chunked(250).forEach { dao.deleteFavoritesByUris(it) }
            staleMeta.size + staleRefs.size + staleFavs.size
        }
    }

    suspend fun buildBackupJson(): String = withContext(dispatchers.io) {
        val favs = dao.getAllFavorites().map { it.photoUri }
        val meta = dao.getAllMetadata().map {
            PhotoMetadata(
                photoUri = it.photoUri,
                starRating = it.starRating.coerceIn(0, 5),
                flag = PhotoFlag.fromKey(it.flag),
                colorLabel = PhotoColorLabel.fromKey(it.colorLabel),
                updatedAtMillis = it.updatedAtMillis
            )
        }
        val albums = dao.getAllAlbums().map { it.toDomain() }
        val links = dao.getAllAlbumCrossRefs().map { it.albumId to it.photoUri }
        LibraryBackupCodec.encode(
            LibraryBackupPayload(
                favoriteUris = favs,
                metadata = meta,
                albums = albums,
                albumPhotoLinks = links
            )
        )
    }

    /**
     * Merges a validated backup JSON into the local database without deleting existing data.
     * For per-photo metadata, newer timestamps win (or incoming fills missing rows).
     */
    suspend fun restoreBackupJson(rawJson: String): Result<LibraryBackupRestoreResult> = withContext(dispatchers.io) {
        val parsed = LibraryBackupCodec.decode(rawJson)
        val payload = parsed.getOrElse { return@withContext Result.failure(it) }
        val now = System.currentTimeMillis()

        val result = inTransaction {
            val favEntities = payload.favoriteUris.map { FavoritePhotoEntity(it, now) }
            val insertedFavCount = if (favEntities.isNotEmpty()) {
                dao.insertAllFavoritesIgnore(favEntities).count { it != -1L }
            } else {
                0
            }

            val existingMeta = dao.getAllMetadata().associateBy { it.photoUri }
            val metaToUpsert = ArrayList<PhotoMetadataEntity>()
            for (incoming in payload.metadata) {
                val cur = existingMeta[incoming.photoUri]
                if (cur == null || incoming.updatedAtMillis >= cur.updatedAtMillis) {
                    metaToUpsert.add(
                        PhotoMetadataEntity(
                            photoUri = incoming.photoUri,
                            starRating = incoming.starRating.coerceIn(0, 5),
                            flag = incoming.flag.name,
                            colorLabel = incoming.colorLabel.name,
                            updatedAtMillis = incoming.updatedAtMillis.takeIf { it > 0L } ?: now
                        )
                    )
                }
            }
            if (metaToUpsert.isNotEmpty()) {
                dao.upsertAllMetadata(metaToUpsert)
            }

            val existingAlbums = dao.getAllAlbums().associateBy { it.albumId }
            val albumsToInsert = payload.albums.filter { it.albumId !in existingAlbums }.map {
                UserAlbumEntity(
                    albumId = it.albumId,
                    name = it.name,
                    createdAtMillis = it.createdAtMillis.takeIf { t -> t > 0L } ?: now,
                    sortOrder = it.sortOrder
                )
            }
            if (albumsToInsert.isNotEmpty()) {
                dao.upsertAllAlbums(albumsToInsert)
            }

            val allAlbumIds = (existingAlbums.keys + albumsToInsert.map { it.albumId }).toSet()
            val linksToInsert = payload.albumPhotoLinks
                .filter { (albumId, _) -> albumId in allAlbumIds }
                .map { (albumId, uri) -> AlbumPhotoCrossRefEntity(albumId, uri, now) }
            val insertedLinksCount = if (linksToInsert.isNotEmpty()) {
                dao.insertAllAlbumPhotoCrossRefs(linksToInsert).count { it != -1L }
            } else {
                0
            }

            LibraryBackupRestoreResult(
                favoritesRestored = insertedFavCount,
                metadataRestored = metaToUpsert.size,
                albumsRestored = albumsToInsert.size,
                linksRestored = insertedLinksCount
            )
        }
        Result.success(result)
    }

    private suspend fun persistOrDelete(meta: PhotoMetadata) {
        val clean = meta.sanitized()
        if (clean.isEmpty) {
            dao.deleteMetadataByUri(clean.photoUri)
        } else {
            dao.upsertMetadata(
                PhotoMetadataEntity(
                    photoUri = clean.photoUri,
                    starRating = clean.starRating,
                    flag = clean.flag.name,
                    colorLabel = clean.colorLabel.name,
                    updatedAtMillis = clean.updatedAtMillis
                )
            )
        }
    }

    private fun UserAlbumEntity.toDomain() = UserAlbum(
        albumId = albumId,
        name = name,
        createdAtMillis = createdAtMillis,
        sortOrder = sortOrder
    )
}
