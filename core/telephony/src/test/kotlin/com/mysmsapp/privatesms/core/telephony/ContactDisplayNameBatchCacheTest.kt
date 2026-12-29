package com.mysmsapp.privatesms.core.telephony

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ContactDisplayNameBatchCacheTest {
    @Test
    fun `resolveDisplayNamesBatchCached batches uncached addresses with at most two permission checks`() {
        val resolver =
            CountingContactsResolver(
                namesByAddress =
                    (1..120).associate { i ->
                        "+1555000${i.toString().padStart(4, '0')}" to "Contact $i"
                    },
            )
        val cache = ContactDisplayNameCache(maxEntries = 256)
        val addresses =
            (1..120).map { i -> "+1555000${i.toString().padStart(4, '0')}" } +
                listOf("+15550000001", " +15550000002 ", "")

        val resolved = resolver.resolveDisplayNamesBatchCached(addresses, cache)

        assertEquals(120, resolved.size)
        assertEquals("Contact 1", resolved["+15550000001"])
        assertEquals("Contact 120", resolved["+15550000120"])
        assertEquals(1, resolver.batchLookupCalls.get())
        assertEquals(0, resolver.singleLookupCalls.get())
        assertTrue(
            "Expected at most 2 permission checks per batch, got ${resolver.permissionChecks.get()}",
            resolver.permissionChecks.get() <= 2,
        )
    }

    @Test
    fun `resolveDisplayNamesBatchCached caches hits and negative misses and invalidates on generation change`() {
        val resolver =
            CountingContactsResolver(
                namesByAddress = mutableMapOf("+919800001111" to "Alice", "+919800002222" to "   "),
            )
        val cache = ContactDisplayNameCache(maxEntries = 32)

        val first = resolver.resolveDisplayNamesBatchCached(listOf("+919800001111", "+919800002222", "+919999999999"), cache)
        assertEquals("Alice", first["+919800001111"])
        assertNull(first["+919800002222"])
        assertNull(first["+919999999999"])
        assertEquals(1, resolver.batchLookupCalls.get())

        val second = resolver.resolveDisplayNamesBatchCached(listOf("+919800001111", "+919800002222", "+919999999999"), cache)
        assertEquals("Alice", second["+919800001111"])
        assertNull(second["+919800002222"])
        assertNull(second["+919999999999"])
        assertEquals("Repeat call with cached hits/misses must not re-query", 1, resolver.batchLookupCalls.get())

        cache.syncGeneration(currentGeneration = 5L)
        assertEquals(0, cache.size)
        resolver.names["+919800001111"] = "Alice Updated"
        val afterInvalidation = resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)
        assertEquals("Alice Updated", afterInvalidation["+919800001111"])
        assertEquals(2, resolver.batchLookupCalls.get())
    }

    @Test
    fun `resolveDisplayNamesBatchCached clears cache when permission is revoked before or during lookup`() {
        val resolver =
            CountingContactsResolver(
                namesByAddress = mapOf("+919800001111" to "Alice", "+919800002222" to "Bob"),
            )
        val cache = ContactDisplayNameCache(maxEntries = 16)

        assertEquals("Alice", resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)["+919800001111"])
        assertEquals(1, cache.size)

        resolver.revokeDuringNextBatch.set(true)
        val midLookupRevoked = resolver.resolveDisplayNamesBatchCached(listOf("+919800002222"), cache)
        assertTrue(midLookupRevoked.isEmpty())
        assertEquals(0, cache.size)

        val preLookupRevoked = resolver.resolveDisplayNamesBatchCached(listOf("+919800001111"), cache)
        assertTrue(preLookupRevoked.isEmpty())
        assertEquals(0, cache.size)
    }

    @Test
    fun `benchmark 100 uncached recipients before sequential vs after batch cached resolution`() {
        val addresses = (1..100).map { i -> "+1555100${i.toString().padStart(4, '0')}" }
        val names = addresses.withIndex().associate { (idx, addr) -> addr to "User $idx" }

        val baselineResolver = CountingContactsResolver(names, simulatedIpcDelayMs = 1L)
        val baselineCache = ContactDisplayNameCache(maxEntries = 256)
        val baselineStartNs = System.nanoTime()
        val baselineResults =
            addresses.associateWith { addr ->
                baselineResolver.resolveDisplayNameCached(addr, baselineCache)
            }
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000L

        val batchResolver = CountingContactsResolver(names, simulatedIpcDelayMs = 1L)
        val batchCache = ContactDisplayNameCache(maxEntries = 256)
        val batchStartNs = System.nanoTime()
        val batchResults = batchResolver.resolveDisplayNamesBatchCached(addresses, batchCache)
        val batchElapsedMs = (System.nanoTime() - batchStartNs) / 1_000_000L

        assertEquals(baselineResults, batchResults)
        assertEquals(100, baselineResolver.singleLookupCalls.get())
        assertEquals(200, baselineResolver.permissionChecks.get())
        assertEquals(0, batchResolver.singleLookupCalls.get())
        assertEquals(1, batchResolver.batchLookupCalls.get())
        assertEquals(2, batchResolver.permissionChecks.get())
        assertTrue(
            "Expected batch (${batchElapsedMs}ms) to be faster than sequential baseline (${baselineElapsedMs}ms)",
            batchElapsedMs < baselineElapsedMs,
        )
    }

    private class CountingContactsResolver(
        namesByAddress: Map<String, String>,
        private val simulatedIpcDelayMs: Long = 0L,
    ) : ContactsResolver {
        val names = namesByAddress.toMutableMap()
        val permissionGranted = AtomicBoolean(true)
        val revokeDuringNextBatch = AtomicBoolean(false)
        val permissionChecks = AtomicInteger(0)
        val singleLookupCalls = AtomicInteger(0)
        val batchLookupCalls = AtomicInteger(0)

        override fun hasReadContactsPermission(): Boolean {
            permissionChecks.incrementAndGet()
            return permissionGranted.get()
        }

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            singleLookupCalls.incrementAndGet()
            if (simulatedIpcDelayMs > 0L) Thread.sleep(simulatedIpcDelayMs)
            val name = names[address] ?: return null
            return ContactSummary(displayName = name, phoneNumber = address)
        }

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary?> {
            batchLookupCalls.incrementAndGet()
            if (simulatedIpcDelayMs > 0L) {
                val chunks = (addresses.size + 49) / 50
                Thread.sleep(simulatedIpcDelayMs * chunks)
            }
            if (revokeDuringNextBatch.compareAndSet(true, false)) {
                permissionGranted.set(false)
            }
            return addresses.associateWith { addr ->
                names[addr]?.let { ContactSummary(displayName = it, phoneNumber = addr) }
            }
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
