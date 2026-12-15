package com.mysmsapp.privatesms.core.notifications

import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WholeAppLockHydrationFailClosedTest {
    @Test
    fun `isWholeAppLocked fails closed before hydration completes and resolves once unlocked state hydrates`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val delayedStore =
                    object : VaultPinStore {
                        override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                        override fun read(): VaultPinRecord {
                            readStarted.countDown()
                            assertTrue(allowRead.await(5, TimeUnit.SECONDS))
                            return VaultPinRecord(appLockEnabled = false)
                        }

                        override fun write(record: VaultPinRecord) = Unit

                        override fun clear() = Unit
                    }

                val auth =
                    VaultAuthSessionManager(
                        pinStore = delayedStore,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )

                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertFalse(auth.isAuthStateHydrated.value)
                assertTrue(
                    "Unhydrated VaultAuthSessionManager must fail closed in isWholeAppLocked()",
                    auth.isWholeAppLocked(),
                )

                allowRead.countDown()
                auth.awaitHydration()

                assertTrue(auth.isAuthStateHydrated.value)
                assertFalse(auth.isWholeAppLocked())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `isWholeAppLocked stays fail closed before and after persisted storage read failure`() =
        runBlocking {
            val readStarted = CountDownLatch(1)
            val allowRead = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val failingStore =
                    object : VaultPinStore {
                        override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                        override fun read(): VaultPinRecord {
                            readStarted.countDown()
                            assertTrue(allowRead.await(5, TimeUnit.SECONDS))
                            throw IOException("Simulated unreadable VaultPinStore")
                        }

                        override fun write(record: VaultPinRecord) = Unit

                        override fun clear() = Unit
                    }

                val auth =
                    VaultAuthSessionManager(
                        pinStore = failingStore,
                        pbkdf2Iterations = 10_000,
                        ioDispatcher = executor.asCoroutineDispatcher(),
                    )

                assertTrue(readStarted.await(5, TimeUnit.SECONDS))
                assertTrue(auth.isWholeAppLocked())

                allowRead.countDown()
                auth.awaitHydration()

                assertTrue(auth.hasPinStorageReadError.value)
                assertTrue(auth.isWholeAppLocked())
            } finally {
                allowRead.countDown()
                executor.shutdownNow()
            }
        }
}
