package com.mysmsapp.privatesms.core.common

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class CountingOutputStreamTest {
    private class RecordingOutputStream(
        private val failOnFlush: Boolean = false,
    ) : OutputStream() {
        val buffer = ByteArrayOutputStream()
        var flushCount = 0
        var closeCount = 0
        var bulkWriteCalls = 0
        var sliceWriteCalls = 0
        val events = mutableListOf<String>()

        override fun write(b: Int) {
            buffer.write(b)
        }

        override fun write(b: ByteArray) {
            bulkWriteCalls++
            // Delegate to slice write on this stream (mirrors OutputStream.write(ByteArray))
            // to verify CountingOutputStream does not double-count bulk writes.
            write(b, 0, b.size)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            sliceWriteCalls++
            buffer.write(b, off, len)
        }

        override fun flush() {
            flushCount++
            events += "flush"
            if (failOnFlush) {
                throw IOException("Simulated flush failure")
            }
        }

        override fun close() {
            closeCount++
            events += "close"
        }
    }

    @Test
    fun `single-byte writes are forwarded and counted accurately`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)

        stream.write(0x41)
        stream.write(0x42)
        stream.write(0xFF)

        assertEquals(3L, stream.bytesWritten)
        assertArrayEquals(byteArrayOf(0x41, 0x42, 0xFF.toByte()), delegate.buffer.toByteArray())
    }

    @Test
    fun `bulk array writes delegate directly without double-counting`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)
        val payload = byteArrayOf(1, 2, 3, 4, 5)

        stream.write(payload)

        assertEquals(5L, stream.bytesWritten)
        assertEquals(1, delegate.bulkWriteCalls)
        assertArrayEquals(payload, delegate.buffer.toByteArray())
    }

    @Test
    fun `slice writes and mixed writes accumulate exact byte count`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)
        val data = byteArrayOf(10, 20, 30, 40, 50, 60)

        stream.write(1)
        stream.write(data, 1, 3)
        stream.write(byteArrayOf(70, 80))

        assertEquals(6L, stream.bytesWritten)
        assertArrayEquals(byteArrayOf(1, 20, 30, 40, 70, 80), delegate.buffer.toByteArray())
    }

    @Test
    fun `zero-length writes leave bytesWritten unchanged`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)
        val data = byteArrayOf(1, 2, 3)

        stream.write(ByteArray(0))
        stream.write(data, 0, 0)
        stream.write(data, 2, 0)

        assertEquals(0L, stream.bytesWritten)
        assertEquals(0, delegate.buffer.size())
    }

    @Test
    fun `flush delegates to underlying stream`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)

        stream.write(byteArrayOf(1, 2))
        stream.flush()
        stream.flush()

        assertEquals(2, delegate.flushCount)
        assertEquals(0, delegate.closeCount)
        assertEquals(2L, stream.bytesWritten)
    }

    @Test
    fun `close with default closeDelegate true flushes and closes delegate`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate)

        stream.write(byteArrayOf(9, 8, 7))
        stream.close()

        assertEquals(1, delegate.flushCount)
        assertEquals(1, delegate.closeCount)
        assertEquals(listOf("flush", "close"), delegate.events)
        assertEquals(3L, stream.bytesWritten)
    }

    @Test
    fun `close with closeDelegate true still closes delegate when flush throws IOException`() {
        val delegate = RecordingOutputStream(failOnFlush = true)
        val stream = CountingOutputStream(delegate, closeDelegate = true)

        val thrown = assertThrows(IOException::class.java) { stream.close() }

        assertEquals("Simulated flush failure", thrown.message)
        assertEquals(1, delegate.flushCount)
        assertEquals(1, delegate.closeCount)
        assertEquals(listOf("flush", "close"), delegate.events)
    }

    @Test
    fun `close with closeDelegate false flushes without closing delegate`() {
        val delegate = RecordingOutputStream()
        val stream = CountingOutputStream(delegate, closeDelegate = false)

        stream.write(byteArrayOf(4, 5))
        stream.close()

        assertTrue(delegate.flushCount == 1)
        assertFalse(delegate.closeCount > 0)
        assertEquals(listOf("flush"), delegate.events)
        assertEquals(2L, stream.bytesWritten)
    }
}
