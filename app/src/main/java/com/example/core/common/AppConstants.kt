package com.example.core.common

object AppConstants {
    const val APP_NAME = "PixelEdge"
    const val DATABASE_NAME = "pixeledge_studio.db"
    const val SETTINGS_DATASTORE_NAME = "pixeledge_settings"

    // Virtual album identifiers
    const val ALBUM_ALL_ID = "__all_photos__"
    const val ALBUM_CAMERA_ID = "__camera__"
    const val ALBUM_RAW_ID = "__raw_dng__"

    // Gallery defaults & bounds
    const val DEFAULT_GRID_COLUMNS = 3
    const val MIN_GRID_COLUMNS = 3
    const val MAX_GRID_COLUMNS = 5
    const val THUMBNAIL_DISK_CACHE_DIR = "pixeledge_thumb_cache"
    const val DECODE_SCRATCH_CACHE_DIR = "pixeledge_decode_cache"
    const val RESTORE_CACHE_DIR = "pixeledge_restore_cache"
    const val THUMBNAIL_DISK_CACHE_MAX_BYTES = 128L * 1024L * 1024L // 128 MB

    // Imaging & GPU tile defaults
    const val DEFAULT_SAFE_MAX_TEXTURE_SIZE = 4096
    const val DEFAULT_TILE_SIZE_LOW_MEM = 512
    const val DEFAULT_TILE_SIZE_STANDARD = 1024
    const val DEFAULT_TILE_SIZE_HIGH_MEM = 2048

    // Supported URI schemes
    val SUPPORTED_URI_SCHEMES = setOf("content", "file")
}
