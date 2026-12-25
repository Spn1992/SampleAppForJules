package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.model.MessageProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class TrackedProviderMessageIndexTest {
    @Test
    fun `register evicts stale provider ID previously mapped to same messageMetaId`() {
        val index = TrackedProviderMessageIndex()

        index.register(MessageProtocol.SMS, providerMessageId = 101L, messageMetaId = 1L)
        assertEquals(1L, index.getMessageMetaId(MessageProtocol.SMS, 101L))
        assertEquals(101L, index.getProviderMessageId(MessageProtocol.SMS, 1L))

        index.register(MessageProtocol.SMS, providerMessageId = 202L, messageMetaId = 1L)

        assertFalse(index.containsProviderId(MessageProtocol.SMS, 101L))
        assertNull(index.getMessageMetaId(MessageProtocol.SMS, 101L))
        assertEquals(1L, index.getMessageMetaId(MessageProtocol.SMS, 202L))
        assertEquals(202L, index.getProviderMessageId(MessageProtocol.SMS, 1L))
        assertEquals(1, index.size(MessageProtocol.SMS))
    }

    @Test
    fun `register evicts stale messageMetaId on provider ID reuse and cross-swap`() {
        val index = TrackedProviderMessageIndex()

        index.register(MessageProtocol.SMS, providerMessageId = 10L, messageMetaId = 100L)
        index.register(MessageProtocol.SMS, providerMessageId = 10L, messageMetaId = 200L)

        assertEquals(200L, index.getMessageMetaId(MessageProtocol.SMS, 10L))
        assertEquals(10L, index.getProviderMessageId(MessageProtocol.SMS, 200L))
        assertNull(index.getProviderMessageId(MessageProtocol.SMS, 100L))
        assertEquals(1, index.size(MessageProtocol.SMS))

        index.register(MessageProtocol.SMS, providerMessageId = 20L, messageMetaId = 300L)
        index.register(MessageProtocol.SMS, providerMessageId = 10L, messageMetaId = 300L)

        assertEquals(300L, index.getMessageMetaId(MessageProtocol.SMS, 10L))
        assertEquals(10L, index.getProviderMessageId(MessageProtocol.SMS, 300L))
        assertNull(index.getMessageMetaId(MessageProtocol.SMS, 20L))
        assertNull(index.getProviderMessageId(MessageProtocol.SMS, 200L))
        assertEquals(1, index.size(MessageProtocol.SMS))
    }

    @Test
    fun `protocol namespaces remain completely isolated`() {
        val index = TrackedProviderMessageIndex()

        index.register(MessageProtocol.SMS, providerMessageId = 50L, messageMetaId = 500L)
        index.register(MessageProtocol.MMS, providerMessageId = 50L, messageMetaId = 600L)

        assertEquals(500L, index.getMessageMetaId(MessageProtocol.SMS, 50L))
        assertEquals(600L, index.getMessageMetaId(MessageProtocol.MMS, 50L))
        assertEquals(50L, index.getProviderMessageId(MessageProtocol.SMS, 500L))
        assertEquals(50L, index.getProviderMessageId(MessageProtocol.MMS, 600L))

        index.removeByProviderId(MessageProtocol.SMS, 50L)

        assertNull(index.getMessageMetaId(MessageProtocol.SMS, 50L))
        assertNull(index.getProviderMessageId(MessageProtocol.SMS, 500L))
        assertEquals(600L, index.getMessageMetaId(MessageProtocol.MMS, 50L))
        assertEquals(50L, index.getProviderMessageId(MessageProtocol.MMS, 600L))
    }

    @Test
    fun `removeByProviderId clears both forward and reverse entries and handles missing keys`() {
        val index = TrackedProviderMessageIndex()

        index.register(MessageProtocol.MMS, providerMessageId = 77L, messageMetaId = 700L)
        assertEquals(700L, index.removeByProviderId(MessageProtocol.MMS, 77L))
        assertNull(index.getMessageMetaId(MessageProtocol.MMS, 77L))
        assertNull(index.getProviderMessageId(MessageProtocol.MMS, 700L))
        assertFalse(index.containsProviderId(MessageProtocol.MMS, 77L))
        assertEquals(0, index.size(MessageProtocol.MMS))

        assertNull(index.removeByProviderId(MessageProtocol.MMS, 77L))
    }

    @Test
    fun `registerAll applies multi-protocol batches atomically and handles empty collections`() {
        val index = TrackedProviderMessageIndex()
        index.registerAll(emptyList())
        assertEquals(0, index.size(MessageProtocol.SMS))
        assertEquals(0, index.size(MessageProtocol.MMS))

        index.registerAll(
            listOf(
                TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = 1L, messageMetaId = 10L),
                TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = 2L, messageMetaId = 10L),
                TrackedProviderMessageMapping(MessageProtocol.MMS, providerMessageId = 3L, messageMetaId = 30L),
            ),
        )

        assertNull(index.getMessageMetaId(MessageProtocol.SMS, 1L))
        assertEquals(10L, index.getMessageMetaId(MessageProtocol.SMS, 2L))
        assertEquals(2L, index.getProviderMessageId(MessageProtocol.SMS, 10L))
        assertEquals(30L, index.getMessageMetaId(MessageProtocol.MMS, 3L))
        assertEquals(3L, index.getProviderMessageId(MessageProtocol.MMS, 30L))
        assertEquals(1, index.size(MessageProtocol.SMS))
        assertEquals(1, index.size(MessageProtocol.MMS))
    }

    @Test
    fun `snapshotProviderIds returns an isolated copy unaffected by subsequent mutations`() {
        val index = TrackedProviderMessageIndex()
        index.registerAll(
            listOf(
                TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = 10L, messageMetaId = 1L),
                TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = 20L, messageMetaId = 2L),
            ),
        )

        val snapshot = index.snapshotProviderIds(MessageProtocol.SMS)
        assertEquals(setOf(10L, 20L), snapshot.toSet())

        index.register(MessageProtocol.SMS, providerMessageId = 30L, messageMetaId = 3L)
        index.removeByProviderId(MessageProtocol.SMS, 10L)

        assertEquals(setOf(10L, 20L), snapshot.toSet())
        assertEquals(setOf(20L, 30L), index.snapshotProviderIds(MessageProtocol.SMS).toSet())
    }

    @Test
    fun `concurrent readers and writers maintain strict bidirectional consistency`() {
        val index = TrackedProviderMessageIndex()
        val workerCount = 6
        val iterationsPerWorker = 400
        val executor = Executors.newFixedThreadPool(workerCount)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(workerCount)
        val failure = AtomicReference<Throwable?>()

        try {
            for (workerId in 0 until workerCount) {
                executor.execute {
                    try {
                        startGate.await()
                        executeConcurrentIterations(index, workerId, iterationsPerWorker)
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent stress workers timed out", doneLatch.await(15, TimeUnit.SECONDS))
            assertNull("Unexpected failure during concurrent access: ${failure.get()}", failure.get())
            assertBidirectionalConsistency(index, MessageProtocol.SMS)
            assertBidirectionalConsistency(index, MessageProtocol.MMS)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `bulk registration scales in O(K) time and outperforms linear scan baseline by over 10x`() {
        val smallN = 2_000
        val largeN = 20_000
        val updateCount = 1_000

        repeat(2) {
            measureIndexedBulkUpdateNanos(totalTracked = smallN, updateCount = updateCount)
            measureIndexedBulkUpdateNanos(totalTracked = largeN, updateCount = updateCount)
            measureLinearBaselineUpdateNanos(totalTracked = largeN, updateCount = updateCount)
        }

        val smallIndexedMedianNanos =
            medianNanos(runs = 5) {
                measureIndexedBulkUpdateNanos(totalTracked = smallN, updateCount = updateCount)
            }
        val largeIndexedMedianNanos =
            medianNanos(runs = 5) {
                measureIndexedBulkUpdateNanos(totalTracked = largeN, updateCount = updateCount)
            }
        val linearBaselineMedianNanos =
            medianNanos(runs = 3) {
                measureLinearBaselineUpdateNanos(totalTracked = largeN, updateCount = updateCount)
            }

        val scalingAllowanceNanos = maxOf(smallIndexedMedianNanos * 5L, 10_000_000L)
        assertTrue(
            "Expected O(K) scaling for N=$largeN (${largeIndexedMedianNanos}ns) vs N=$smallN (${smallIndexedMedianNanos}ns)",
            largeIndexedMedianNanos <= scalingAllowanceNanos,
        )
        assertTrue(
            "Expected >= 10x speedup over linear baseline (baseline=${linearBaselineMedianNanos}ns, indexed=${largeIndexedMedianNanos}ns)",
            linearBaselineMedianNanos >= largeIndexedMedianNanos * 10L,
        )
    }
}

private fun executeConcurrentIterations(
    index: TrackedProviderMessageIndex,
    workerId: Int,
    iterations: Int,
) {
    val protocol = if (workerId % 2 == 0) MessageProtocol.SMS else MessageProtocol.MMS
    for (step in 0 until iterations) {
        val metaId = ((workerId * 31 + step) % 64) + 1L
        val providerId = ((step * 17 + workerId) % 96) + 1L
        when (step % 5) {
            0, 1 -> index.register(protocol, providerId, metaId)
            2 ->
                index.registerAll(
                    listOf(
                        TrackedProviderMessageMapping(protocol, providerId, metaId),
                        TrackedProviderMessageMapping(protocol, providerId + 100L, metaId + 100L),
                    ),
                )
            3 -> index.removeByProviderId(protocol, providerId)
            else -> readSnapshotSample(index, protocol)
        }
    }
}

private fun readSnapshotSample(
    index: TrackedProviderMessageIndex,
    protocol: MessageProtocol,
) {
    val snapshot = index.snapshotProviderIds(protocol)
    for (pid in snapshot.take(8)) {
        index.getMessageMetaId(protocol, pid)
        index.containsProviderId(protocol, pid)
    }
}

private fun assertBidirectionalConsistency(
    index: TrackedProviderMessageIndex,
    protocol: MessageProtocol,
) {
    val providerIds = index.snapshotProviderIds(protocol)
    assertEquals(providerIds.size, index.size(protocol))
    val seenMetaIds = HashSet<Long>(providerIds.size)
    for (providerId in providerIds) {
        val metaId = index.getMessageMetaId(protocol, providerId)
        assertTrue("Missing forward entry for providerId=$providerId", metaId != null)
        assertTrue("Duplicate messageMetaId=$metaId in forward map", seenMetaIds.add(metaId!!))
        assertEquals(providerId, index.getProviderMessageId(protocol, metaId))
    }
}

private fun measureIndexedBulkUpdateNanos(
    totalTracked: Int,
    updateCount: Int,
): Long {
    val index = TrackedProviderMessageIndex()
    val initialMappings =
        List(totalTracked) { i ->
            val id = (i + 1).toLong()
            TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = id, messageMetaId = id)
        }
    index.registerAll(initialMappings)

    val restoredUpdates =
        List(updateCount) { i ->
            val metaId = (i + 1).toLong()
            val newProviderId = (totalTracked + i + 1).toLong()
            TrackedProviderMessageMapping(MessageProtocol.SMS, providerMessageId = newProviderId, messageMetaId = metaId)
        }

    val startNanos = System.nanoTime()
    index.registerAll(restoredUpdates)
    val elapsedNanos = System.nanoTime() - startNanos

    assertEquals(totalTracked, index.size(MessageProtocol.SMS))
    assertNull(index.getMessageMetaId(MessageProtocol.SMS, 1L))
    assertEquals(1L, index.getMessageMetaId(MessageProtocol.SMS, (totalTracked + 1).toLong()))
    return elapsedNanos
}

private fun measureLinearBaselineUpdateNanos(
    totalTracked: Int,
    updateCount: Int,
): Long {
    val trackedMap = ConcurrentHashMap<Long, Long>(totalTracked)
    for (i in 1..totalTracked) {
        val id = i.toLong()
        trackedMap[id] = id
    }
    val restoredUpdates =
        List(updateCount) { i ->
            val metaId = (i + 1).toLong()
            val newProviderId = (totalTracked + i + 1).toLong()
            newProviderId to metaId
        }

    val startNanos = System.nanoTime()
    for ((newProviderId, metaId) in restoredUpdates) {
        trackedMap.entries.removeIf { (existingProviderId, existingMetaId) ->
            existingMetaId == metaId && existingProviderId != newProviderId
        }
        trackedMap[newProviderId] = metaId
    }
    val elapsedNanos = System.nanoTime() - startNanos

    assertEquals(totalTracked, trackedMap.size)
    return elapsedNanos
}

private fun medianNanos(
    runs: Int,
    block: () -> Long,
): Long {
    val samples = LongArray(runs) { block() }
    samples.sort()
    return samples[runs / 2]
}
