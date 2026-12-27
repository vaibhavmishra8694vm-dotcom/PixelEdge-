package com.example

import com.example.core.common.BoundedStreamReader
import com.example.core.common.StreamSizeLimitExceededException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class BoundedStreamReaderTest {

    @Test
    fun readAllBounded_exactLimit_returnsAllBytes() {
        val payload = ByteArray(100) { (it * 7).toByte() }
        val result = BoundedStreamReader.readAllBounded(ByteArrayInputStream(payload), maxBytes = 100)
        assertArrayEquals(payload, result)

        // Multi-buffer exact limit (20 KB with default 8 KB buffer)
        val largeLimit = 20 * 1024
        val largePayload = ByteArray(largeLimit) { (it % 251).toByte() }
        val largeResult = BoundedStreamReader.readAllBounded(
            ByteArrayInputStream(largePayload),
            maxBytes = largeLimit
        )
        assertArrayEquals(largePayload, largeResult)
    }

    @Test
    fun readAllBounded_limitPlusOne_throwsInsteadOfTruncating() {
        val limit = 16 * 1024
        val payload = ByteArray(limit + 1) { (it % 127).toByte() }
        try {
            BoundedStreamReader.readAllBounded(ByteArrayInputStream(payload), maxBytes = limit)
            fail("Expected StreamSizeLimitExceededException for limit + 1 bytes")
        } catch (e: StreamSizeLimitExceededException) {
            assertEquals(limit, e.maxBytes)
        }
    }

    @Test
    fun readAllBounded_partialReads_readsAllBytesAndEnforcesLimit() {
        val limit = 10 * 1024 + 13
        val payload = ByteArray(limit) { (it * 31).toByte() }
        val chunkSizes = intArrayOf(1, 0, 3, 7, 19, 255, 513)

        val exactStream = ChunkedInputStream(payload, chunkSizes)
        val result = BoundedStreamReader.readAllBounded(exactStream, maxBytes = limit)
        assertArrayEquals(payload, result)
        assertTrue(exactStream.readCalls > 20)

        val oversizedPayload = ByteArray(limit + 1) { (it * 31).toByte() }
        val oversizedStream = ChunkedInputStream(oversizedPayload, chunkSizes)
        try {
            BoundedStreamReader.readAllBounded(oversizedStream, maxBytes = limit)
            fail("Expected StreamSizeLimitExceededException on partial-read overflow")
        } catch (e: StreamSizeLimitExceededException) {
            assertEquals(limit, e.maxBytes)
        }
    }

    @Test
    fun readAllBounded_zeroLimit_allowsEmptyAndRejectsSingleByte() {
        val empty = BoundedStreamReader.readAllBounded(ByteArrayInputStream(ByteArray(0)), maxBytes = 0)
        assertEquals(0, empty.size)

        try {
            BoundedStreamReader.readAllBounded(ByteArrayInputStream(byteArrayOf(42)), maxBytes = 0)
            fail("Expected StreamSizeLimitExceededException for 1 byte with maxBytes = 0")
        } catch (e: StreamSizeLimitExceededException) {
            assertEquals(0, e.maxBytes)
        }
    }

    private class ChunkedInputStream(
        private val data: ByteArray,
        private val chunkPattern: IntArray
    ) : InputStream() {
        private var pos = 0
        private var step = 0
        var readCalls = 0
            private set

        override fun read(): Int {
            readCalls++
            if (pos >= data.size) return -1
            return data[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            readCalls++
            if (len == 0) return 0
            if (pos >= data.size) return -1
            val patternLimit = chunkPattern[step % chunkPattern.size]
            step++
            if (patternLimit == 0) return 0
            val count = minOf(len, patternLimit, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }
}
