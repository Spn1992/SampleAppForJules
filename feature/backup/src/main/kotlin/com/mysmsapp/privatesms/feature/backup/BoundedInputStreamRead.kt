package com.mysmsapp.privatesms.feature.backup

import java.io.IOException
import java.io.InputStream

/**
 * Maximum permitted size (32 MiB) when buffering a legacy `PSMSBAK1` archive or in-memory
 * archive snapshot into a [ByteArray]. Streaming `PSMSBK01` archives are processed in
 * fixed-size chunks via [StreamingBackupEngine] and are not subject to this cap.
 */
const val MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES: Int = 32 * 1024 * 1024

private const val BOUNDED_READ_CHUNK_BYTES: Int = 64 * 1024

/**
 * Reads all bytes from this [InputStream] into a [ByteArray], throwing [IOException] as soon as
 * the stream yields more than [maxBytes] bytes.
 *
 * Uses fixed-size chunk buffers instead of a doubling [java.io.ByteArrayOutputStream] so an
 * oversized stream fails fast without transient 2x heap spikes or unbounded allocations.
 */
@Throws(IOException::class)
fun InputStream.readBytesBounded(maxBytes: Int = MAX_LEGACY_PSMSBAK1_ARCHIVE_BYTES): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    val chunks = ArrayList<ByteArray>()
    var currentChunk = ByteArray(minOf(BOUNDED_READ_CHUNK_BYTES, maxOf(maxBytes, 1)))
    var currentOffset = 0
    var totalRead = 0L
    val limit = maxBytes.toLong()
    val probe = ByteArray(1)

    while (true) {
        val remaining = limit - totalRead
        if (remaining == 0L) {
            val extra = read(probe, 0, 1)
            if (extra < 0) break
            if (extra > 0) {
                throw IOException("Archive exceeds maximum legacy size limit of $maxBytes bytes")
            }
            continue
        }

        val bytesToRead = minOf((currentChunk.size - currentOffset).toLong(), remaining).toInt()
        val read = read(currentChunk, currentOffset, bytesToRead)
        if (read < 0) break
        currentOffset += read
        totalRead += read.toLong()
        if (currentOffset == currentChunk.size && totalRead < limit) {
            chunks.add(currentChunk)
            val nextSize = minOf(BOUNDED_READ_CHUNK_BYTES.toLong(), limit - totalRead).toInt()
            currentChunk = ByteArray(nextSize)
            currentOffset = 0
        }
    }

    return assembleBoundedChunks(chunks, currentChunk, currentOffset, totalRead.toInt())
}

private fun assembleBoundedChunks(
    chunks: List<ByteArray>,
    tailChunk: ByteArray,
    tailLength: Int,
    totalBytes: Int,
): ByteArray {
    if (chunks.isEmpty()) {
        return if (tailLength == tailChunk.size) tailChunk else tailChunk.copyOf(tailLength)
    }
    val result = ByteArray(totalBytes)
    var destPos = 0
    for (chunk in chunks) {
        chunk.copyInto(result, destinationOffset = destPos)
        destPos += chunk.size
    }
    if (tailLength > 0) {
        tailChunk.copyInto(result, destinationOffset = destPos, endIndex = tailLength)
    }
    return result
}
