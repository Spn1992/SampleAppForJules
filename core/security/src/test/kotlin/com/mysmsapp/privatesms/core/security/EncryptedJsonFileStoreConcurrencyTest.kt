package com.mysmsapp.privatesms.core.security

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class EncryptedJsonFileStoreConcurrencyTest {
    @TempDir
    lateinit var tempDir: File

    @Serializable
    private data class TestPayload(
        val label: String = "default",
        val counter: Int = 0,
    )

    private fun testWrappingKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun newStore(
        keyProvider: () -> SecretKey,
        recoverOnCorruption: Boolean = true,
    ): EncryptedJsonFileStore<TestPayload> =
        EncryptedJsonFileStore(
            keysetFile = File(tempDir, "test_keyset.enc"),
            stateFile = File(tempDir, "test_state.enc"),
            wrappingKeyProvider = keyProvider,
            serializer = TestPayload.serializer(),
            aad = TEST_AAD,
            defaultValue = { TestPayload() },
            recoverOnCorruption = recoverOnCorruption,
        )

    @Test
    fun `warm snapshot reads complete lock-free while a writer holds writeLock`() {
        val key = testWrappingKey()
        val store = newStore(keyProvider = { key })
        store.write(TestPayload(label = "v1", counter = 1))
        assertEquals(TestPayload(label = "v1", counter = 1), store.read())

        val writerEntered = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(9)
        try {
            val writerFuture =
                executor.submit {
                    store.update { current ->
                        writerEntered.countDown()
                        assertTrue(releaseWriter.await(5, TimeUnit.SECONDS))
                        current.copy(label = "v2", counter = 2)
                    }
                }
            assertTrue(writerEntered.await(5, TimeUnit.SECONDS))

            val readersDone = CountDownLatch(8)
            val observed = CopyOnWriteArrayList<TestPayload>()
            repeat(8) {
                executor.submit {
                    try {
                        repeat(50) {
                            observed.add(store.read())
                        }
                    } finally {
                        readersDone.countDown()
                    }
                }
            }
            assertTrue(
                readersDone.await(5, TimeUnit.SECONDS),
                "Warm snapshot reads must not block on writeLock while a writer is active",
            )
            assertEquals(400, observed.size)
            assertTrue(observed.all { it == TestPayload(label = "v1", counter = 1) })

            releaseWriter.countDown()
            writerFuture.get(5, TimeUnit.SECONDS)
            assertEquals(TestPayload(label = "v2", counter = 2), store.read())
        } finally {
            releaseWriter.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `clear external overwrite deletion and corruption invalidate cached snapshot`() {
        val key = testWrappingKey()
        val storeA = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val storeB = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val stateFile = File(tempDir, "test_state.enc")

        storeA.write(TestPayload(label = "first", counter = 1))
        assertEquals("first", storeA.read().label)

        // External overwrite by another store instance invalidates storeA's cache
        storeB.write(TestPayload(label = "second", counter = 2))
        assertEquals("second", storeA.read().label)

        // External deletion invalidates cache immediately
        assertTrue(stateFile.delete())
        assertEquals(TestPayload(), storeA.read())

        // clear() purges cached snapshot immediately
        storeA.write(TestPayload(label = "third", counter = 3))
        assertEquals("third", storeA.read().label)
        storeA.clear(deleteKeyset = true)
        assertEquals(TestPayload(), storeA.read())

        // Corruption quarantine clears cached snapshot and raises recovery signal once
        storeA.write(TestPayload(label = "fourth", counter = 4))
        assertEquals("fourth", storeA.read().label)
        stateFile.writeBytes("corrupted-ciphertext".toByteArray(Charsets.UTF_8))
        assertEquals(TestPayload(), storeA.read())
        assertTrue(storeA.consumeRecoverySignal())
        assertFalse(storeA.consumeRecoverySignal())
    }

    @Test
    fun `WrappedTinkAeadKeysetStore initializes AEAD once across concurrent cold starts`() {
        val key = testWrappingKey()
        val keyProviderCalls = AtomicInteger(0)
        val keysetStore =
            WrappedTinkAeadKeysetStore(
                keysetFile = File(tempDir, "single_flight_keyset.enc"),
                wrappingKeyProvider = {
                    keyProviderCalls.incrementAndGet()
                    Thread.sleep(30L)
                    key
                },
            )
        val startGate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val futures =
                List(8) {
                    executor.submit<com.google.crypto.tink.Aead> {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        keysetStore.getOrCreateAead()
                    }
                }
            startGate.countDown()
            val results = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, keyProviderCalls.get(), "Concurrent cold start must run Keystore IPC once")
            results.forEach { assertSame(results.first(), it) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `parallel warm reads stay fast without repeating Keystore IPC`() {
        val key = testWrappingKey()
        val keyProviderCalls = AtomicInteger(0)
        val store =
            newStore(
                keyProvider = {
                    keyProviderCalls.incrementAndGet()
                    key
                },
            )
        store.write(TestPayload(label = "bench", counter = 42))
        assertEquals(42, store.read().counter)

        val latenciesNanos = CopyOnWriteArrayList<Long>()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val futures =
                List(4) {
                    executor.submit {
                        repeat(200) {
                            val start = System.nanoTime()
                            val snapshot = store.read()
                            latenciesNanos.add(System.nanoTime() - start)
                            assertEquals(42, snapshot.counter)
                        }
                    }
                }
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        val sorted = latenciesNanos.sorted()
        val p95Millis = sorted[(sorted.size * 95) / 100] / 1_000_000.0
        assertEquals(1, keyProviderCalls.get(), "Warm reads must not repeat Keystore wrapping key IPC")
        assertTrue(p95Millis < 50.0, "Expected warm parallel read p95 < 50ms, was ${p95Millis}ms")
    }

    @Test
    fun `external keyset deletion regenerates keyset before write and reloads cleanly on cold start`() {
        val key = testWrappingKey()
        val store = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val keysetFile = File(tempDir, "test_keyset.enc")
        val stateFile = File(tempDir, "test_state.enc")

        store.write(TestPayload(label = "before-erase", counter = 1))
        assertEquals(TestPayload(label = "before-erase", counter = 1), store.read())

        assertTrue(stateFile.delete())
        assertTrue(keysetFile.delete())

        store.write(TestPayload(label = "after-erase", counter = 2))
        assertTrue(keysetFile.exists() && keysetFile.length() > 0L)
        assertTrue(stateFile.exists() && stateFile.length() > 0L)

        val coldStartStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        assertEquals(TestPayload(label = "after-erase", counter = 2), coldStartStore.read())
        assertFalse(coldStartStore.consumeRecoverySignal())
    }

    @Test
    fun `external keyset replacement invalidates cached AEAD for reads and subsequent writes`() {
        val key = testWrappingKey()
        val liveStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val replacementStore = newStore(keyProvider = { key }, recoverOnCorruption = true)

        liveStore.write(TestPayload(label = "v1", counter = 1))
        assertEquals(TestPayload(label = "v1", counter = 1), liveStore.read())

        replacementStore.clear(deleteKeyset = true)
        replacementStore.write(TestPayload(label = "v2-replaced", counter = 2))

        assertEquals(TestPayload(label = "v2-replaced", counter = 2), liveStore.read())
        assertFalse(liveStore.consumeRecoverySignal())

        liveStore.write(TestPayload(label = "v3-after-replace", counter = 3))
        val coldStartStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        assertEquals(TestPayload(label = "v3-after-replace", counter = 3), coldStartStore.read())
        assertFalse(coldStartStore.consumeRecoverySignal())
    }

    @Test
    fun `throwaway instance clear with deleteKeyset invalidates live store AEAD cache`() {
        val key = testWrappingKey()
        val liveStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val throwawayStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val keysetFile = File(tempDir, "test_keyset.enc")
        val stateFile = File(tempDir, "test_state.enc")

        liveStore.write(TestPayload(label = "live-v1", counter = 10))
        assertEquals(TestPayload(label = "live-v1", counter = 10), liveStore.read())

        throwawayStore.clear(deleteKeyset = true)
        assertFalse(keysetFile.exists())
        assertFalse(stateFile.exists())
        assertEquals(TestPayload(), liveStore.read())

        liveStore.write(TestPayload(label = "live-v2", counter = 20))
        val coldStartStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        assertEquals(TestPayload(label = "live-v2", counter = 20), coldStartStore.read())
        assertFalse(coldStartStore.consumeRecoverySignal())
    }

    @Test
    fun `zero byte truncated keyset file triggers recovery instead of serving stale AEAD`() {
        val key = testWrappingKey()
        val store = newStore(keyProvider = { key }, recoverOnCorruption = true)
        val keysetFile = File(tempDir, "test_keyset.enc")

        store.write(TestPayload(label = "initial", counter = 1))
        assertEquals(TestPayload(label = "initial", counter = 1), store.read())

        keysetFile.writeBytes(ByteArray(0))
        assertEquals(0L, keysetFile.length())

        store.write(TestPayload(label = "recovered", counter = 2))
        assertTrue(store.consumeRecoverySignal())
        assertTrue(keysetFile.exists() && keysetFile.length() > 0L)

        val coldStartStore = newStore(keyProvider = { key }, recoverOnCorruption = true)
        assertEquals(TestPayload(label = "recovered", counter = 2), coldStartStore.read())
        assertFalse(coldStartStore.consumeRecoverySignal())
    }

    companion object {
        private val TEST_AAD = "privatesms_encrypted_json_store_test_v1".toByteArray(Charsets.UTF_8)
    }
}
