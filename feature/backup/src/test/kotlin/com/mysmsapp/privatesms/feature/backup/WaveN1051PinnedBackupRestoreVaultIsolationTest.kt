package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1051PinnedBackupRestoreVaultIsolationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun streamingBackupAndRestore_excludePreRegisteredVaultPinnedMessagesWhileKeepingPublicPins() =
        runTest {
            val now = 1_767_400_000_000L
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550106666", displayName = "PreReg Pin", nowMillis = now)

            seedPinnedPair(now)

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = FakeTelephonyProviderGateway(),
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val exportedPins = dataSource.pinnedMessages().toList()
            assertEquals(listOf(202L), exportedPins.map { it.threadId })
            assertEquals(listOf("sms:502"), exportedPins.map { it.messageId })

            // Now test restore exclusion for pre-registered Vault contacts
            database.pinnedMessageDao().unpinThread(201L)
            database.pinnedMessageDao().unpinThread(202L)

            val restoreStore = buildRestoreStore()
            val restoredCount =
                restoreStore.restorePinnedMessagesBatch(
                    items = samplePinnedBackupRecords(now),
                    resolveSmsProviderId = { fp ->
                        when (fp) {
                            "fp-501" -> 501L
                            "fp-502" -> 502L
                            else -> null
                        }
                    },
                    resolveThreadIdByNormalizedAddress = { key ->
                        when (key) {
                            "+15550106666" -> 201L
                            "+15550106667" -> 202L
                            else -> null
                        }
                    },
                )
            assertEquals(1, restoredCount)
            val persisted = database.pinnedMessageDao().getAllPinnedMessages()
            assertEquals(listOf(202L), persisted.map { it.threadId })
        }

    private fun samplePinnedBackupRecords(now: Long): List<PinnedMessageBackupRecord> =
        listOf(
            PinnedMessageBackupRecord(
                threadId = 201L,
                normalizedAddressKey = "+15550106666",
                messageId = "sms:501",
                previewText = "Secret pinned message",
                messageTimestampEpochMillis = now - 2_000L,
                pinnedAtEpochMillis = now - 1_000L,
                messageFingerprint = "fp-501",
            ),
            PinnedMessageBackupRecord(
                threadId = 202L,
                normalizedAddressKey = "+15550106667",
                messageId = "sms:502",
                previewText = "Public pinned message",
                messageTimestampEpochMillis = now - 2_000L,
                pinnedAtEpochMillis = now - 1_000L,
                messageFingerprint = "fp-502",
            ),
        )

    @Test
    fun corruptedPreRegisteredVaultJson_failsClosedForPinnedBackupAndRestore() =
        runTest {
            val now = 1_767_400_100_000L
            seedPinnedPair(now)
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "{corrupted-json",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = database,
                    providerGateway = FakeTelephonyProviderGateway(),
                    attachmentCrypto = null,
                    createdAtEpochMs = now,
                )
            val thrown =
                try {
                    dataSource.pinnedMessages().toList()
                    null
                } catch (e: java.io.IOException) {
                    e
                }
            assertTrue(
                "Pinned backup export must abort with IOException on corrupted pre-registered Vault JSON",
                thrown is java.io.IOException,
            )

            database.pinnedMessageDao().unpinThread(201L)
            database.pinnedMessageDao().unpinThread(202L)
            val restoreStore = buildRestoreStore()
            val restoredCount =
                restoreStore.restorePinnedMessagesBatch(
                    items =
                        listOf(
                            PinnedMessageBackupRecord(
                                threadId = 202L,
                                normalizedAddressKey = "+15550106667",
                                messageId = "sms:502",
                                previewText = "Public pinned message",
                                messageTimestampEpochMillis = now - 2_000L,
                                pinnedAtEpochMillis = now - 1_000L,
                                messageFingerprint = "fp-502",
                            ),
                        ),
                    resolveSmsProviderId = { 502L },
                    resolveThreadIdByNormalizedAddress = { 202L },
                )
            assertEquals(0, restoredCount)
            assertTrue(database.pinnedMessageDao().getAllPinnedMessages().isEmpty())
        }

    private suspend fun seedPinnedPair(now: Long) {
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = 201L,
                address = "+1 (555) 010-6666",
                protocol = MessageProtocol.SMS,
                providerMessageId = 501L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = now - 2_000L,
                isRead = true,
                displayTitle = "PreReg Pin",
                previewSummary = "Secret pinned message",
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = 202L,
                address = "+1 (555) 010-6667",
                protocol = MessageProtocol.SMS,
                providerMessageId = 502L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = now - 2_000L,
                isRead = true,
                displayTitle = "Public Pin",
                previewSummary = "Public pinned message",
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
        database.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = 201L,
                messageId = "sms:501",
                previewText = "Secret pinned message",
                messageTimestampEpochMillis = now - 2_000L,
                pinnedAtEpochMillis = now - 1_000L,
            ),
        )
        database.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = 202L,
                messageId = "sms:502",
                previewText = "Public pinned message",
                messageTimestampEpochMillis = now - 2_000L,
                pinnedAtEpochMillis = now - 1_000L,
            ),
        )
    }

    private fun buildRestoreStore(): PersistentSmsRestoreStore {
        val cryptoRoot = tempFolder.newFolder("crypto_wave_n1051_${System.nanoTime()}")
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = FakeTelephonyProviderGateway(),
            attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
        )
    }
}
