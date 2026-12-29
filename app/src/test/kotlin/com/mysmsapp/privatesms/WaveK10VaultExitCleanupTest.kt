package com.mysmsapp.privatesms

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveK10VaultExitCleanupTest {
    @Test
    fun `cleanupOrphanedVaultedThreadRules batches lookups and deletes while preserving active and sender-matched rules`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val spyDao = CountingVaultTrashDao(baseDao)
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
                seedMixedActiveAndOrphanedRules(baseDao)

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = spyDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                assertEquals(3, cleaned)
                assertEquals(0, spyDao.getByStateCalls.get())
                assertEquals(1, spyDao.getAllVaultedThreadsCalls.get())
                assertEquals(1, spyDao.getDistinctVaultOwnedThreadIdsCalls.get())
                assertEquals(1, spyDao.getDistinctVaultedAddressesCalls.get())
                assertEquals(1, spyDao.batchDeleteCalls.get())
                assertEquals(setOf(200L, 201L, 202L), spyDao.deletedIdBatches.single().toSet())
                assertEquals(setOf(100L, 101L, 102L), baseDao.getAllVaultedThreads().map { it.threadId }.toSet())
            } finally {
                db.close()
            }
        }

    @Test
    fun `cleanupOrphanedVaultedThreadRules skips address lookup and delete when all rules are active`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val spyDao = CountingVaultTrashDao(baseDao)
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())

                baseDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 100L,
                        normalizedAddressKey = "+15551112222",
                        lockedAtMillis = 1_000L,
                    ),
                )
                baseDao.insertMessageMeta(
                    vaultMessage(
                        threadId = 100L,
                        address = "+1 555-111-2222",
                        state = MessageStorageState.VAULT_OWNED,
                    ),
                )

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = spyDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                assertEquals(0, cleaned)
                assertEquals(0, spyDao.getDistinctVaultedAddressesCalls.get())
                assertEquals(0, spyDao.batchDeleteCalls.get())
                assertEquals(listOf(100L), baseDao.getAllVaultedThreads().map { it.threadId })
            } finally {
                db.close()
            }
        }

    @Test
    fun `cleanupOrphanedVaultedThreadRules preserves pre-registered contacts and their vaulted rules on Vault exit`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
                seedMixedActiveAndOrphanedRules(baseDao)

                assertTrue(preRegisteredStore.registerContact("+1 (555) 999-8888", "Purged Private Contact", 1_000L).isSuccess)
                assertTrue(preRegisteredStore.registerContact("+1 (555) 111-2222", "Active Vault", 2_000L).isSuccess)
                assertTrue(preRegisteredStore.registerContact("+1 (555) 333-4444", "Zero-Msg PreReg", 3_000L).isSuccess)

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = baseDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                assertEquals(2, cleaned)
                assertEquals(setOf(100L, 101L, 102L, 200L), baseDao.getAllVaultedThreads().map { it.threadId }.toSet())

                val remainingAddresses = preRegisteredStore.getNormalizedAddressesStrict()
                assertTrue("+15559998888" in remainingAddresses)
                assertTrue("+15551112222" in remainingAddresses)
                assertTrue("+15553334444" in remainingAddresses)
            } finally {
                db.close()
            }
        }

    @Test
    fun `cleanupOrphanedVaultedThreadRules preserves Vault-originated trashed threads while deleting inbox-originated trash rules`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())

                baseDao.upsertVaultedThreads(
                    listOf(
                        VaultedThreadEntity(threadId = 300L, normalizedAddressKey = "+15554445555", lockedAtMillis = 1_000L),
                        VaultedThreadEntity(threadId = 301L, normalizedAddressKey = "+1 (555) 444-5555", lockedAtMillis = 1_000L),
                        VaultedThreadEntity(threadId = 302L, normalizedAddressKey = "+15556667777", lockedAtMillis = 1_000L),
                    ),
                )
                baseDao.insertMessageMeta(
                    vaultMessage(
                        threadId = 300L,
                        address = "+1 (555) 444-5555",
                        state = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.VAULT_OWNED,
                    ),
                )
                baseDao.insertMessageMeta(
                    vaultMessage(
                        threadId = 302L,
                        address = "+15556667777",
                        state = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                    ),
                )

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = baseDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                assertEquals(1, cleaned)
                assertEquals(setOf(300L, 301L), baseDao.getAllVaultedThreads().map { it.threadId }.toSet())
            } finally {
                db.close()
            }
        }

    @Test
    fun `cleanupOrphanedVaultedThreadRules fails closed when pre-registered contacts store metadata is malformed`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())

                baseDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 400L,
                        normalizedAddressKey = "+15558889999",
                        lockedAtMillis = 1_000L,
                    ),
                )
                db.appMetadataDao().upsertValue(
                    key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    value = "{malformed-json",
                    nowMillis = 1_000L,
                )

                try {
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = baseDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                    fail("Expected malformed pre-registered contacts metadata to fail closed")
                } catch (_: JSONException) {
                    // Expected fail-closed error
                }
                assertEquals(listOf(400L), baseDao.getAllVaultedThreads().map { it.threadId })
            } finally {
                db.close()
            }
        }

    @Test
    fun `cleanupOrphanedVaultedThreadRules preserves zero-message pre-registered contacts when no vaulted rules exist`() =
        runTest {
            val db = buildInMemoryDb()
            try {
                val baseDao = db.vaultTrashDao()
                val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
                assertTrue(preRegisteredStore.registerContact("+91 98765-43210", "Zero-Msg Contact", 1_000L).isSuccess)

                val cleaned =
                    cleanupOrphanedVaultedThreadRules(
                        vaultTrashDao = baseDao,
                        preRegisteredContactsStore = preRegisteredStore,
                    )
                assertEquals(0, cleaned)
                assertEquals(setOf("+919876543210"), preRegisteredStore.getNormalizedAddressesStrict())
            } finally {
                db.close()
            }
        }

    private fun buildInMemoryDb(): PrivateSmsDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private suspend fun seedMixedActiveAndOrphanedRules(baseDao: VaultTrashDao) {
        baseDao.upsertVaultedThreads(
            listOf(
                VaultedThreadEntity(threadId = 100L, normalizedAddressKey = "+15551112222", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 101L, normalizedAddressKey = "+1 (555) 111-2222", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 102L, normalizedAddressKey = "+15552223333", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 200L, normalizedAddressKey = "+15559998888", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 201L, normalizedAddressKey = "+15557776666", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 202L, normalizedAddressKey = "", lockedAtMillis = 1_000L),
            ),
        )
        baseDao.insertMessageMeta(vaultMessage(100L, "+1 555-111-2222", MessageStorageState.VAULT_OWNED))
        baseDao.insertMessageMeta(vaultMessage(102L, "+15552223333", MessageStorageState.VAULT_OWNED))
        baseDao.insertMessageMeta(vaultMessage(201L, "+15557776666", MessageStorageState.TRASH_OWNED))
    }

    private fun vaultMessage(
        threadId: Long,
        address: String,
        state: MessageStorageState,
        originBeforeTrash: MessageStorageState? = null,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = state,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = 1_000L,
            isRead = true,
            displayTitle = "Vault Sender",
            previewSummary = "Message",
            createdAtMillis = 1_000L,
            updatedAtMillis = 1_000L,
        )

    private class CountingVaultTrashDao(
        private val delegate: VaultTrashDao,
    ) : VaultTrashDao by delegate {
        val getByStateCalls = AtomicInteger(0)
        val getAllVaultedThreadsCalls = AtomicInteger(0)
        val getDistinctVaultOwnedThreadIdsCalls = AtomicInteger(0)
        val getDistinctVaultedAddressesCalls = AtomicInteger(0)
        val batchDeleteCalls = AtomicInteger(0)
        val deletedIdBatches = mutableListOf<List<Long>>()

        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
            getByStateCalls.incrementAndGet()
            return delegate.getMessagesByState(state)
        }

        override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
            getAllVaultedThreadsCalls.incrementAndGet()
            return delegate.getAllVaultedThreads()
        }

        override suspend fun getDistinctVaultOwnedThreadIds(): List<Long> {
            getDistinctVaultOwnedThreadIdsCalls.incrementAndGet()
            return delegate.getDistinctVaultOwnedThreadIds()
        }

        override suspend fun getDistinctVaultedAddresses(): List<String> {
            getDistinctVaultedAddressesCalls.incrementAndGet()
            return delegate.getDistinctVaultedAddresses()
        }

        override suspend fun deleteVaultedThreadsByIds(threadIds: List<Long>) {
            batchDeleteCalls.incrementAndGet()
            deletedIdBatches += threadIds.toList()
            delegate.deleteVaultedThreadsByIds(threadIds)
        }
    }
}
