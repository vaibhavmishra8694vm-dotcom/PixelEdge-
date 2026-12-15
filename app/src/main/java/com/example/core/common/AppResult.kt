package com.example.core.common

sealed interface AppResult<out T> {
    data class Success<T>(val data: T) : AppResult<T>

    data class Error(
        val message: String,
        val cause: Throwable? = null,
        val reason: ErrorReason = ErrorReason.UNKNOWN
    ) : AppResult<Nothing>

    data object Loading : AppResult<Nothing>
}

enum class ErrorReason {
    PERMISSION_DENIED,
    FILE_NOT_FOUND,
    ZERO_BYTE_FILE,
    UNSUPPORTED_MIME,
    CORRUPTED_IMAGE,
    STORAGE_UNAVAILABLE,
    IO_FAILURE,
    UNKNOWN
}

inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R> = when (this) {
    is AppResult.Success -> AppResult.Success(transform(data))
    is AppResult.Error -> this
    AppResult.Loading -> AppResult.Loading
}
