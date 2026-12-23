package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN277PinnedMessageCleanupHookTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private var currentClockMillis: Long = 1_766_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
    }

    @After
    fun tearDown() {
        TrashPurgeWorker.testCoordinatorOverride = null
        database.close()
    }

    @Test
    fun `lockToVault, moveToTrash, and permanent purge unpin pinned_messages rows`() =
        runTest {
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    pinnedMessageCleanupHook =
                        PinnedMessageCleanupHook { messageIds ->
                            database.pinnedMessageDao().unpinByMessageIds(messageIds)
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val pVault = provider.seedSms(address = "+919820000101", body = "Vault secret pin")
            val pTrash1 = provider.seedSms(address = "+919820000102", body = "Trash secret pin 1")
            val pTrash2 = provider.seedSms(address = "+919820000103", body = "Trash secret pin 2")
            reconciler.reconcileWithProvider()

            val mVault = vaultDao.findByProviderMessage(MessageProtocol.SMS, pVault)!!
            val mTrash1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, pTrash1)!!
            val mTrash2 = vaultDao.findByProviderMessage(MessageProtocol.SMS, pTrash2)!!

            seedPin(threadId = 101L, messageId = "sms:$pVault", preview = "Vault secret pin")
            seedPin(threadId = 102L, messageId = "sms:$pTrash1", preview = "Trash secret pin 1")
            seedPin(threadId = 103L, messageId = "sms:$pTrash2", preview = "Trash secret pin 2")
            assertEquals(3, database.pinnedMessageDao().getAllPinnedMessages().size)

            // Single-message lockToVault deletes its pinned_messages row
            stateMachine.lockToVault(listOf(mVault.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(101L))
            assertEquals(2, database.pinnedMessageDao().getAllPinnedMessages().size)

            // Bulk moveToTrash flushes deferred PinnedMessageCleanupHook for both threads
            stateMachine.moveToTrash(listOf(mTrash1.messageMetaId, mTrash2.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(102L))
            assertNull(database.pinnedMessageDao().getPinnedMessage(103L))
            assertTrue(database.pinnedMessageDao().getAllPinnedMessages().isEmpty())

            // Re-seed stale pin for vaulted message to simulate pre-existing orphan before permanent purge.
            // getPinnedMessage(101L) already hides VAULT_OWNED tombstones, so verify raw table presence via getAllPinnedMessages().
            seedPin(threadId = 101L, messageId = "sms:$pVault", preview = "Vault secret pin")
            assertNull(database.pinnedMessageDao().getPinnedMessage(101L))
            assertTrue(
                database.pinnedMessageDao().getAllPinnedMessages().any {
                    it.threadId == 101L && it.messageId == "sms:$pVault"
                },
            )

            stateMachine.purgeVaultMessagesPermanently(listOf(mVault.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(101L))
            assertTrue(database.pinnedMessageDao().getAllPinnedMessages().none { it.threadId == 101L })
        }

    @Test
    fun `PinnedMessageCleanupHook still runs when passbookCleanupHook throws independently`() =
        runTest {
            val failuresRemaining = AtomicInteger(2)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    passbookCleanupHook =
                        PassbookCleanupHook { _ ->
                            if (failuresRemaining.getAndDecrement() > 0) {
                                throw IllegalStateException("Simulated passbook cleanup failure")
                            }
                        },
                    pinnedMessageCleanupHook =
                        PinnedMessageCleanupHook { messageIds ->
                            database.pinnedMessageDao().unpinByMessageIds(messageIds)
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                )

            val p1 = provider.seedSms(address = "+919820000201", body = "Confidential pin")
            reconciler.reconcileWithProvider()
            val m1 = vaultDao.findByProviderMessage(MessageProtocol.SMS, p1)!!
            seedPin(threadId = 201L, messageId = "sms:$p1", preview = "Confidential pin")

            // Hide throws due to passbookCleanupHook, yet PinnedMessageCleanupHook STILL clears the pin
            val hideError = runCatching { stateMachine.lockToVault(listOf(m1.messageMetaId)) }.exceptionOrNull()
            assertNotNull(hideError)
            assertNull(database.pinnedMessageDao().getPinnedMessage(201L))

            // Re-seed stale pin before purge; passbookCleanupHook throws again, yet pin is STILL cleared
            seedPin(threadId = 201L, messageId = "sms:$p1", preview = "Confidential pin")
            val purgeError = runCatching { stateMachine.purgeVaultMessagesPermanently(listOf(m1.messageMetaId)) }.exceptionOrNull()
            assertNotNull(purgeError)
            assertNull(database.pinnedMessageDao().getPinnedMessage(201L))
        }

    @Test
    fun `TrashPurgeWorkerFactory purges expired trash and removes pinned_messages with zero provider IO`() =
        runTest {
            val expiredAt = currentClockMillis - 60_000L
            vaultDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 301L,
                    address = "+919820000301",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 301L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = expiredAt - 86_400_000L,
                    isRead = true,
                    displayTitle = "Expired Pin",
                    previewSummary = "Expired pinned body",
                    purgeEligibleAtMillis = expiredAt,
                    createdAtMillis = expiredAt - 86_400_000L,
                    updatedAtMillis = expiredAt - 86_400_000L,
                ),
            )
            seedPin(threadId = 301L, messageId = "sms:301", preview = "Expired pinned body")
            assertNotNull(database.pinnedMessageDao().getPinnedMessage(301L))

            val factory =
                TrashPurgeWorkerFactory(
                    database = database,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                )
            val worker =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(factory)
                    .build()

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)
            assertNull(database.pinnedMessageDao().getPinnedMessage(301L))
            assertTrue(vaultDao.getExpiredTrashMessages(currentClockMillis).isEmpty())
        }

    private suspend fun seedPin(
        threadId: Long,
        messageId: String,
        preview: String,
    ) {
        database.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = messageId,
                previewText = preview,
                messageTimestampEpochMillis = currentClockMillis,
                pinnedAtEpochMillis = currentClockMillis,
            ),
        )
    }
}
