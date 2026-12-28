package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultMembershipResolverTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var appMetadataDao: AppMetadataDao
    private lateinit var preRegisteredStore: VaultPreRegisteredContactsStore
    private lateinit var resolver: VaultMembershipResolver

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = database.vaultTrashDao()
        appMetadataDao = database.appMetadataDao()
        preRegisteredStore = VaultPreRegisteredContactsStore(appMetadataDao)
        resolver = VaultMembershipResolver(vaultDao, preRegisteredStore)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `unions vaulted_thread_rule and pre-registered contacts across point lookup, multi-recipient, snapshot, and flow`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = "+919876543210",
                    lockedAtMillis = 1_000L,
                ),
            )
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+1 (555) 010-0001",
                        displayName = "PreRegistered Contact",
                        nowMillis = 2_000L,
                    ).isSuccess,
            )

            // Point lookup: vaulted thread and pre-registered contact (with varied formatting)
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = 42L, address = null))
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = null, address = "09876543210"))
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = 999L, address = "+1 555-010-0001"))
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = 0L, address = "+15550100001"))
            assertFalse(resolver.isThreadOrAddressVaulted(threadId = 999L, address = "+15550109999"))

            // Multi-recipient MMS lookup
            assertTrue(
                resolver.isThreadOrAddressesVaulted(
                    threadId = 999L,
                    recipientAddress = "+15550109999, +1 (555) 010-0001",
                ),
            )
            assertTrue(
                resolver.isThreadOrAddressesVaulted(
                    threadId = 999L,
                    recipientAddress = "+15550109999; 09876543210",
                ),
            )
            assertFalse(
                resolver.isThreadOrAddressesVaulted(
                    threadId = 999L,
                    recipientAddress = "+15550109999, +15550108888",
                ),
            )

            // Batch snapshot
            val snapshot = resolver.loadSnapshot()
            assertEquals(setOf(42L), snapshot.vaultedThreadIds)
            assertTrue("+919876543210" in snapshot.vaultedNormalizedAddresses)
            assertTrue("+15550100001" in snapshot.vaultedNormalizedAddresses)
            assertTrue(snapshot.isVaulted(threadId = 999L, address = "+1 555-010-0001"))
            assertTrue(snapshot.isMultiRecipientVaulted(threadId = 999L, recipientAddress = "+15550109999, +15550100001"))
            assertFalse(snapshot.isVaulted(threadId = 999L, address = "+15550109999"))

            // Reactive flow updates when pre-registered contact is removed
            val initialObserved = resolver.observeSnapshot().first()
            assertTrue("+15550100001" in initialObserved.vaultedNormalizedAddresses)

            preRegisteredStore.removeContact("+15550100001")
            val afterRemoval = resolver.observeSnapshot().first()
            assertFalse("+15550100001" in afterRemoval.vaultedNormalizedAddresses)
            assertTrue("+919876543210" in afterRemoval.vaultedNormalizedAddresses)
            assertFalse(resolver.isThreadOrAddressVaulted(threadId = 999L, address = "+15550100001"))
        }

    @Test
    fun `fails closed on database error and malformed pre-registered metadata JSON`() =
        runTest {
            // Corrupt pre-registered metadata JSON
            appMetadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            assertTrue(resolver.isThreadOrAddressVaulted(threadId = 100L, address = "+15550109999", failClosed = true))
            assertTrue(
                resolver.isThreadOrAddressesVaulted(
                    threadId = 100L,
                    recipientAddress = "+15550109999, +15550108888",
                    failClosed = true,
                ),
            )

            var strictThrew = false
            try {
                resolver.isThreadOrAddressVaultedStrict(threadId = 100L, address = "+15550109999")
            } catch (_: Throwable) {
                strictThrew = true
            }
            assertTrue("Strict lookup must throw on malformed pre-registered JSON", strictThrew)

            var snapshotThrew = false
            try {
                resolver.loadSnapshot()
            } catch (_: Throwable) {
                snapshotThrew = true
            }
            assertTrue("loadSnapshot must throw on malformed pre-registered JSON", snapshotThrew)

            // Throwing VaultTrashDao must fail closed
            val throwingDao =
                Proxy.newProxyInstance(
                    VaultTrashDao::class.java.classLoader,
                    arrayOf(VaultTrashDao::class.java),
                ) { _, _, _ ->
                    throw IllegalStateException("SQLCipher unavailable")
                } as VaultTrashDao
            val failingResolver = VaultMembershipResolver(throwingDao, preRegisteredStore)
            assertTrue(failingResolver.isThreadOrAddressVaulted(threadId = 100L, address = "+15550109999", failClosed = true))
        }

    @Test
    fun `cleanupLegacyZeroThreadSentinelRules migrates address to pre-registered store before removing sentinel row`() =
        runTest {
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 0L,
                    normalizedAddressKey = "+15550100001",
                    lockedAtMillis = 5_000L,
                ),
            )
            vaultDao.upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 77L,
                    normalizedAddressKey = "+15550100002",
                    lockedAtMillis = 6_000L,
                ),
            )

            val cleanedCount = resolver.cleanupLegacyZeroThreadSentinelRules(nowMillis = 10_000L)
            assertEquals(1, cleanedCount)

            // Legacy thread_id = 0 row removed; real thread_id = 77 preserved
            assertNull(vaultDao.getVaultedThread(0L))
            assertNotNull(vaultDao.getVaultedThread(77L))

            // Contact's Vault status preserved in pre-registered store and resolver
            assertTrue("+15550100001" in preRegisteredStore.getNormalizedAddressesStrict())
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = null, address = "+15550100001"))
            assertTrue(resolver.isThreadOrAddressVaulted(threadId = 888L, address = "+1 (555) 010-0001"))

            // Snapshot must never expose threadId <= 0 in vaultedThreadIds
            val snapshot = resolver.loadSnapshot()
            assertEquals(setOf(77L), snapshot.vaultedThreadIds)
            assertTrue("+15550100001" in snapshot.vaultedNormalizedAddresses)
        }
}
