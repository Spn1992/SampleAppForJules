package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.feature.backup.saf.DirectorySafBlobIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafBlobIndexConcurrencyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun directorySafBlobIndex_concurrentOpenInputStreamCalls_succeedSafely() =
        runBlocking {
            val blobsDir = tempFolder.newFolder("saf_blobs_concurrent")
            val index = DirectorySafBlobIndex(blobsDir = blobsDir, checkWritePermission = { true })
            val payloads =
                (1..16).associate { idx ->
                    val bytes = "saf-concurrent-blob-payload-$idx".toByteArray()
                    val sha = PartPayloadHasher.sha256Hex(bytes)
                    index.writeBlobStream(sha) { out -> out.write(bytes) }
                    sha to bytes
                }

            val results =
                (1..4)
                    .flatMap {
                        payloads.entries.map { (sha, expected) ->
                            async(Dispatchers.IO) {
                                val actual = index.openInputStream(sha).use { it.readBytes() }
                                sha to (expected to actual)
                            }
                        }
                    }.awaitAll()

            assertEquals(payloads.size * 4, results.size)
            for ((_, pair) in results) {
                assertArrayEquals(pair.first, pair.second)
            }
        }
}
