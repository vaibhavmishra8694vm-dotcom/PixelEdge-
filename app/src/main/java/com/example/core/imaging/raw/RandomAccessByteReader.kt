package com.example.core.imaging.raw

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min

/**
 * Bounded random-access byte reader abstraction so TIFF/DNG parsing and strip/tile reads
 * work identically on Android `ParcelFileDescriptor`/`FileChannel` and in-memory JVM tests
 * without ever loading an entire 50MP file into one `ByteArray`.
 */
interface RandomAccessByteReader : Closeable {
    val size: Long

    /**
     * Reads up to [length] bytes starting at [offset] into [dest] at [destOffset].
     * Returns the exact number of bytes read, or `-1` if [offset] is at/beyond EOF.
     */
    @Throws(IOException::class)
    fun readAt(offset: Long, dest: ByteArray, destOffset: Int = 0, length: Int = dest.size - destOffset): Int

    /**
     * Reads exactly [length] bytes from [offset] into a freshly allocated bounded `ByteArray`.
     * Throws [IOException] if out of bounds or exceeding [maxAllowedBytes].
     */
    @Throws(IOException::class)
    fun readExact(offset: Long, length: Int, maxAllowedBytes: Int = DEFAULT_MAX_CHUNK_BYTES): ByteArray {
        if (offset < 0L || length < 0) {
            throw IOException("Negative read offset=$offset or length=$length")
        }
        if (length > maxAllowedBytes) {
            throw IOException("Requested chunk ($length bytes) exceeds safety limit ($maxAllowedBytes bytes)")
        }
        if (offset + length.toLong() > size) {
            throw IOException("Truncated file: requested $length bytes at $offset (size=$size)")
        }
        val out = ByteArray(length)
        if (length == 0) return out
        var total = 0
        while (total < length) {
            val n = readAt(offset + total, out, total, length - total)
            if (n <= 0) {
                throw IOException("Unexpected EOF at offset=${offset + total} (expected $length bytes)")
            }
            total += n
        }
        return out
    }

    companion object {
        const val DEFAULT_MAX_CHUNK_BYTES = 128 * 1024 * 1024 // 128 MB hard safety cap per chunk
    }
}

/**
 * In-memory reader for synthetic unit tests and small headers.
 */
class ByteArrayRandomAccessReader(
    private val data: ByteArray
) : RandomAccessByteReader {
    override val size: Long get() = data.size.toLong()

    override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > dest.size) {
            throw IOException("Invalid read bounds: offset=$offset len=$length")
        }
        if (offset >= size) return -1
        val avail = (size - offset).toInt()
        val toCopy = min(length, avail)
        System.arraycopy(data, offset.toInt(), dest, destOffset, toCopy)
        return toCopy
    }

    override fun close() = Unit
}

/**
 * Bounded `FileChannel` reader backed by an open `ParcelFileDescriptor` or `RandomAccessFile`.
 * Uses a small reusable sliding cache page (64 KB) so IFD walking and tag reads issue very few
 * syscalls while keeping heap footprint tiny.
 */
class FileChannelRandomAccessReader(
    private val channel: FileChannel,
    private val owner: Closeable? = null,
    private val pageSize: Int = DEFAULT_PAGE_SIZE
) : RandomAccessByteReader {

    private val lock = Any()
    override val size: Long = channel.size()
    private val cacheBytes = ByteArray(pageSize.coerceAtLeast(4096))
    private var cacheStart: Long = -1L
    private var cacheLength: Int = 0
    private var closed = false

    override fun readAt(offset: Long, dest: ByteArray, destOffset: Int, length: Int): Int {
        if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > dest.size) {
            throw IOException("Invalid read bounds: offset=$offset len=$length")
        }
        if (length == 0) return 0
        if (offset >= size) return -1

        synchronized(lock) {
            if (closed) throw IOException("Reader already closed")
            // Large reads (e.g., raw strips/tiles) stream directly from channel without thrashing cache.
            if (length >= cacheBytes.size) {
                val target = ByteBuffer.wrap(dest, destOffset, length)
                var pos = offset
                var total = 0
                while (target.hasRemaining() && pos < size) {
                    val n = channel.read(target, pos)
                    if (n <= 0) break
                    pos += n
                    total += n
                }
                return if (total == 0) -1 else total
            }

            var totalRead = 0
            var curOffset = offset
            var curDest = destOffset
            var remaining = min(length.toLong(), size - offset).toInt()

            while (remaining > 0) {
                if (curOffset < cacheStart || curOffset >= cacheStart + cacheLength) {
                    refillCache(curOffset)
                    if (cacheLength <= 0) break
                }
                val inPageOffset = (curOffset - cacheStart).toInt()
                val availInPage = cacheLength - inPageOffset
                val copyLen = min(remaining, availInPage)
                System.arraycopy(cacheBytes, inPageOffset, dest, curDest, copyLen)
                curOffset += copyLen
                curDest += copyLen
                totalRead += copyLen
                remaining -= copyLen
            }
            return if (totalRead == 0) -1 else totalRead
        }
    }

    private fun refillCache(offset: Long) {
        val alignedStart = (offset / cacheBytes.size) * cacheBytes.size
        val toRead = min(cacheBytes.size.toLong(), (size - alignedStart).coerceAtLeast(0L)).toInt()
        if (toRead <= 0) {
            cacheStart = -1L
            cacheLength = 0
            return
        }
        val buf = ByteBuffer.wrap(cacheBytes, 0, toRead)
        var pos = alignedStart
        var total = 0
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
            total += n
        }
        cacheStart = alignedStart
        cacheLength = total
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { channel.close() }
            runCatching { owner?.close() }
        }
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 64 * 1024
    }
}
