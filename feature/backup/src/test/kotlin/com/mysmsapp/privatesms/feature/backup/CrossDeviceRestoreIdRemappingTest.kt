package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.feature.backup.restore.MessageDeduplicator
import com.mysmsapp.privatesms.feature.backup.restore.PersistentMmsAndVaultRestoreHelper
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.syntheticVaultedThreadId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrossDeviceRestoreIdRemappingTest {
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
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun vaultedThreads_remapToTargetThreadIdOrNegativeSyntheticId_neverCollidingWithSourceId() =
        runBlocking {
            val helper =
                PersistentMmsAndVaultRestoreHelper(
                    databaseProvider = Provider { database },
                    providerGateway = null,
                    attachmentCrypto = null,
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                )
            val targetThreads = mapOf("+15551112222" to 99L)
            val vaultedThreads =
                listOf(
                    VaultedThreadRecord(
                        threadId = 42L,
                        normalizedAddressKey = "+15551112222",
                        lockedAtMillis = 1_765_000_000_000L,
                    ),
                    VaultedThreadRecord(
                        threadId = 42L,
                        normalizedAddressKey = "+15553334444",
                        lockedAtMillis = 1_765_000_000_001L,
                    ),
                )

            val (restoredThreads, _) =
                helper.restoreVaultedThreadsAndTombstonesBatch(
                    vaultedThreads = vaultedThreads,
                    tombstones = emptyList(),
                    resolveThreadIdByNormalizedAddress = { key -> targetThreads[key] },
                )

            assertEquals(2, restoredThreads)
            val persisted = database.vaultTrashDao().getAllVaultedThreads().associateBy { it.normalizedAddressKey }
            assertEquals(99L, persisted.getValue("+15551112222").threadId)
            val syntheticId = persisted.getValue("+15553334444").threadId
            assertTrue("Expected negative synthetic thread ID, got $syntheticId", syntheticId < 0L)
            assertNotEquals(42L, syntheticId)
            assertEquals(syntheticVaultedThreadId("+15553334444"), syntheticId)
        }

    @Test
    fun suppressionTombstones_remapMatchedFingerprintToTargetId_andSkipUnmatched() =
        runBlocking {
            val helper =
                PersistentMmsAndVaultRestoreHelper(
                    databaseProvider = Provider { database },
                    providerGateway = null,
                    attachmentCrypto = null,
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                )
            val matchedFp =
                MessageDeduplicator.messageFingerprint(
                    address = "+15557778888",
                    timestampEpochMs = 1_765_000_000_100L,
                    body = "Secret vault SMS",
                    messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            val unmatchedFp =
                MessageDeduplicator.messageFingerprint(
                    address = "+15557779999",
                    timestampEpochMs = 1_765_000_000_200L,
                    body = "Only on source device",
                    messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )

            helper.restoreVaultTrashSmsBatch(
                listOf(
                    sampleVaultSms(1001L, 7L, "+15557778888", 1_765_000_000_100L, "Secret vault SMS"),
                    sampleVaultSms(1002L, 8L, "+15557779999", 1_765_000_000_200L, "Only on source device"),
                ),
            )

            val targetSmsByFingerprint = mapOf(matchedFp to 505L)
            val (_, restoredTombstones) =
                helper.restoreVaultedThreadsAndTombstonesBatch(
                    vaultedThreads = emptyList(),
                    tombstones =
                        listOf(
                            sampleTombstone(1001L, 7L, matchedFp, 1_765_000_000_300L),
                            sampleTombstone(1002L, 8L, unmatchedFp, 1_765_000_000_400L),
                        ),
                    resolveSmsProviderId = { fp -> targetSmsByFingerprint[fp] },
                )

            assertEquals(1, restoredTombstones)
            val persisted = database.vaultTrashDao().getAllSuppressionTombstones()
            assertEquals(1, persisted.size)
            assertEquals(505L, persisted.single().suppressedProviderId)
            assertEquals("content://sms/505", persisted.single().suppressedProviderUri)
            assertEquals(matchedFp, persisted.single().envelopeFingerprint)
        }

    private fun sampleVaultSms(
        originalMetaId: Long,
        threadId: Long,
        address: String,
        timestampMillis: Long,
        body: String,
    ) = VaultTrashSmsRecord(
        originalMessageMetaId = originalMetaId,
        threadId = threadId,
        address = address,
        storageState = MessageStorageState.VAULT_OWNED.name,
        timestampMillis = timestampMillis,
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
        body = body,
        dateMillis = timestampMillis,
    )

    private fun sampleTombstone(
        originalMetaId: Long,
        providerId: Long,
        fingerprint: String,
        createdAtMillis: Long,
    ) = SuppressionTombstoneRecord(
        originalMessageMetaId = originalMetaId,
        protocol = MessageProtocol.SMS.name,
        suppressedProviderId = providerId,
        suppressedProviderUri = "content://sms/$providerId",
        envelopeFingerprint = fingerprint,
        ownershipState = MessageStorageState.VAULT_OWNED.name,
        createdAtMillis = createdAtMillis,
    )

    @Test
    fun threadTriageStates_remapNumericThreadKey_skipUnmappable_andKeepAddressKeys() =
        runBlocking {
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val store =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = dispatcherProvider,
                )
            val targetThreads = mapOf("+15551234567" to 99L)
            val count =
                store.restoreThreadTriageStatesBatch(
                    states =
                        listOf(
                            ThreadTriageStateBackupRecord(
                                threadKey = "thread:42",
                                isPinned = true,
                                pinnedAtMillis = 1_765_000_000_000L,
                                isMuted = true,
                                updatedAtMillis = 1_765_000_000_000L,
                                normalizedAddressKey = "+15551234567",
                            ),
                            ThreadTriageStateBackupRecord(
                                threadKey = "thread:88",
                                isPinned = false,
                                isArchived = true,
                                updatedAtMillis = 1_765_000_000_001L,
                                normalizedAddressKey = "+15550000000",
                            ),
                            ThreadTriageStateBackupRecord(
                                threadKey = "thread:77",
                                isPinned = false,
                                isMuted = true,
                                updatedAtMillis = 1_765_000_000_002L,
                                normalizedAddressKey = null,
                            ),
                            ThreadTriageStateBackupRecord(
                                threadKey = "addr:+15559990000",
                                isPinned = false,
                                isStarred = true,
                                updatedAtMillis = 1_765_000_000_003L,
                            ),
                        ),
                    resolveThreadIdByNormalizedAddress = { key -> targetThreads[key] },
                )

            assertEquals(2, count)
            val persisted = database.threadTriageStateDao().getAll().associateBy { it.threadKey }
            assertEquals(setOf("thread:99", "addr:+15559990000"), persisted.keys)
            assertTrue(persisted.getValue("thread:99").isPinned)
            assertTrue(persisted.getValue("thread:99").isMuted)
            assertTrue(persisted.getValue("addr:+15559990000").isStarred)
        }
}
