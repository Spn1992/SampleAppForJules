package com.mysmsapp.privatesms.core.common

import java.io.OutputStream

/**
 * [OutputStream] wrapper that counts the total number of bytes written to [delegate].
 *
 * @param delegate Underlying output stream to receive all writes and flushes.
 * @param closeDelegate When `true` (default), [close] flushes and closes [delegate], ensuring
 *   [delegate] is still closed if [OutputStream.flush] throws. When `false`, [close] flushes
 *   [delegate] without closing it so caller-owned streams remain open.
 */
class CountingOutputStream(
    private val delegate: OutputStream,
    private val closeDelegate: Boolean = true,
) : OutputStream() {
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        delegate.write(b)
        bytesWritten += 1L
    }

    override fun write(b: ByteArray) {
        delegate.write(b)
        bytesWritten += b.size.toLong()
    }

    override fun write(
        b: ByteArray,
        off: Int,
        len: Int,
    ) {
        delegate.write(b, off, len)
        bytesWritten += len.toLong()
    }

    override fun flush() {
        delegate.flush()
    }

    override fun close() {
        if (closeDelegate) {
            try {
                delegate.flush()
            } finally {
                delegate.close()
            }
        } else {
            delegate.flush()
        }
    }
}
