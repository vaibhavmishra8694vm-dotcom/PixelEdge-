package com.example.core.common

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Thrown when an [InputStream] contains more bytes than the caller's allowed limit.
 */
class StreamSizeLimitExceededException(
    val maxBytes: Int,
    message: String = "Stream exceeds the maximum allowed size of $maxBytes bytes."
) : IOException(message)

/**
 * API 26+-compatible bounded stream reader using a fixed-size buffer (8 KB by default).
 * Unlike `InputStream.readNBytes` (API 33+), this runs on all supported Android versions,
 * handles partial reads, and throws [StreamSizeLimitExceededException] instead of truncating.
 */
object BoundedStreamReader {
    const val DEFAULT_BUFFER_SIZE_BYTES = 8 * 1024

    fun readAllBounded(
        input: InputStream,
        maxBytes: Int,
        bufferSize: Int = DEFAULT_BUFFER_SIZE_BYTES
    ): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative (was $maxBytes)" }
        require(bufferSize > 0) { "bufferSize must be positive (was $bufferSize)" }

        val buffer = ByteArray(bufferSize)
        val out = ByteArrayOutputStream(minOf(maxBytes, bufferSize))
        var total = 0L

        while (true) {
            val remaining = maxBytes - total
            // Request up to remaining + 1 bytes so overflow is detected immediately without unbounded reads.
            val maxToRead = if (remaining >= buffer.size) {
                buffer.size
            } else {
                (remaining.toInt() + 1).coerceAtMost(buffer.size)
            }
            val read = input.read(buffer, 0, maxToRead)
            if (read == -1) break
            if (read == 0) continue

            total += read
            if (total > maxBytes) {
                throw StreamSizeLimitExceededException(maxBytes)
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
