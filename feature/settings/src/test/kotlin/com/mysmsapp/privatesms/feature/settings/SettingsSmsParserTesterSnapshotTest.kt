package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Suppress("LongMethod")
class SettingsSmsParserTesterSnapshotTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `onLoadSmsParserTesterData uses bounded getRecentMessagesSnapshot and excludes Vault and Trash`() =
        runBlocking {
            val baseTime = 1_763_000_000_000L
            val rows =
                (1..40).map { idx ->
                    SmsMessageMetaEntity(
                        smsId = "sms:$idx",
                        senderAddress = "VM-BANK$idx-S",
                        previewBody = "A/c 1234 settled Rs ${idx * 10}.00",
                        timestampEpochMillis = baseTime + idx * 1_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    )
                } +
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms:501",
                            senderAddress = "VM-VAULTT-S",
                            previewBody = "Vault tombstone body",
                            timestampEpochMillis = baseTime + 50_000L,
                            simSlot = 0,
                            category = "PERSONAL",
                            createdAt = baseTime,
                            updatedAt = baseTime,
                        ),
                        SmsMessageMetaEntity(
                            smsId = "sms:502",
                            senderAddress = "VM-TRASHT-S",
                            previewBody = "Trash tombstone body",
                            timestampEpochMillis = baseTime + 51_000L,
                            simSlot = 0,
                            category = "PERSONAL",
                            createdAt = baseTime,
                            updatedAt = baseTime,
                        ),
                        SmsMessageMetaEntity(
                            smsId = "sms:503",
                            senderAddress = "+91 98765 11111",
                            previewBody = "Vaulted thread body",
                            timestampEpochMillis = baseTime + 52_000L,
                            simSlot = 0,
                            category = "PERSONAL",
                            createdAt = baseTime,
                            updatedAt = baseTime,
                        ),
                        SmsMessageMetaEntity(
                            smsId = "sms:504",
                            senderAddress = "+91 98765 22222",
                            previewBody = "Pre-registered vault contact body",
                            timestampEpochMillis = baseTime + 53_000L,
                            simSlot = 0,
                            category = "PERSONAL",
                            createdAt = baseTime,
                            updatedAt = baseTime,
                        ),
                    )
            database.passbookDao().upsertSmsMessages(rows)
            val vaultMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 501L,
                        address = "VM-VAULTT-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 501L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "VM-VAULTT-S",
                        previewSummary = "vault",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 501L,
                    suppressedProviderUri = "content://sms/501",
                    envelopeFingerprint = "fp-501",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            val trashMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 502L,
                        address = "VM-TRASHT-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 502L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "VM-TRASHT-S",
                        previewSummary = "trash",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 502L,
                    suppressedProviderUri = "content://sms/502",
                    envelopeFingerprint = "fp-502",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 88L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize("+91 98765 11111"),
                    lockedAtMillis = baseTime,
                ),
            )
            VaultPreRegisteredContactsStore(database.appMetadataDao()).registerContact(
                rawAddress = "+91 98765 22222",
                displayName = "Private Contact",
                nowMillis = baseTime,
            )

            val delegate = database.passbookDao()
            var getAllCalls = 0
            val recentLimits = mutableListOf<Int>()
            val spyDao =
                object : PassbookDao by delegate {
                    override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> {
                        getAllCalls += 1
                        return delegate.getAllMessagesSnapshot()
                    }

                    override suspend fun getRecentMessagesSnapshot(limit: Int): List<SmsMessageMetaEntity> {
                        recentLimits += limit
                        return delegate.getRecentMessagesSnapshot(limit)
                    }
                }
            val vaultResolver =
                VaultMembershipResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    appMetadataDao = database.appMetadataDao(),
                )
            val repo =
                OfflinePassbookRepository(
                    dao = spyDao,
                    logger = PrivacySafeLogger(),
                    vaultMembershipResolver = vaultResolver,
                )
            val viewModel =
                SettingsViewModel(
                    context = ApplicationProvider.getApplicationContext<Context>(),
                    installSourceDetector = FakeInstallSourceDetector(),
                    smsRoleController = FakeSmsRoleController(),
                    backgroundInboxSorter = FakeBackgroundInboxSorter(),
                    passbookRepository = repo,
                    ioDispatcher = Dispatchers.IO,
                )

            viewModel.onLoadSmsParserTesterData()
            val loaded =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.recentLocalSmsForParserTester.isNotEmpty() }
                }

            assertEquals("onLoadSmsParserTesterData must NOT call getAllMessagesSnapshot", 0, getAllCalls)
            assertEquals(listOf(25), recentLimits)
            val returnedIds = loaded.recentLocalSmsForParserTester.map { it.smsId }
            assertTrue(returnedIds.size <= 25)
            assertFalse("sms:501" in returnedIds)
            assertFalse("sms:502" in returnedIds)
            assertFalse("sms:503" in returnedIds)
            assertFalse("sms:504" in returnedIds)
            // Verify descending timestamp order
            val timestamps = loaded.recentLocalSmsForParserTester.map { it.timestampEpochMillis }
            assertEquals(timestamps.sortedDescending(), timestamps)

            // Verify fail-closed on corrupted vault metadata JSON
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "not-valid-json{",
                    createdAtEpochMillis = baseTime,
                    updatedAtEpochMillis = baseTime,
                ),
            )
            viewModel.onLoadSmsParserTesterData()
            val failedClosed =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.recentLocalSmsForParserTester.isEmpty() }
                }
            assertTrue(failedClosed.recentLocalSmsForParserTester.isEmpty())
            assertEquals(0, getAllCalls)
        }

    private class FakeBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun invalidateAndRefreshIfAuthorized() = Unit
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }
}
