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
import com.mysmsapp.privatesms.feature.backup.worker.resolveFingerprintAndProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun savedOfferBookmarks_remapSourceSmsIdAndDeterministicOfferId_andSurvivePruning() =
        runBlocking {
            val store = createPersistentRestoreStore()
            val matchedFp = smsInboxFingerprint("VM-SWIGGY", 1_765_000_000_000L, "Use code SAVE50 for 50% off")
            val unmatchedFp = smsInboxFingerprint("VM-ZOMATO", 1_765_000_000_500L, "Use code EAT20")
            val targetSmsByFingerprint = mapOf(matchedFp to 909L)

            val restoredCount =
                store.restoreSavedOfferBookmarksBatch(
                    offers =
                        listOf(
                            sampleSavedOfferRecord("101", "VM-SWIGGY", "swiggy", "Swiggy", "SAVE50", matchedFp),
                            sampleSavedOfferRecord("202", "VM-ZOMATO", "zomato", "Zomato", "EAT20", unmatchedFp),
                        ),
                    resolveSmsProviderId = { fp -> targetSmsByFingerprint[fp] },
                )

            assertEquals(1, restoredCount)
            val offers = database.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(1, offers.size)
            val offer = offers.single()
            assertEquals("909", offer.sourceSmsId)
            assertEquals(
                com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
                    .deterministicOfferId(sourceSmsId = "909", couponCode = "SAVE50"),
                offer.offerId,
            )

            database.extractedOfferDao().deleteBySourceSmsIds(listOf("101"))
            assertEquals(1, database.extractedOfferDao().getAllOffersSnapshot().size)
        }

    @Test
    fun passbookOverrides_remapTxnPrefixedIds_preserveManualIds_andSkipUnmatched() =
        runBlocking {
            val store = createPersistentRestoreStore()
            val matchedFp = smsInboxFingerprint("HDFCBK", 1_765_000_010_000L, "INR 500 debited at Swiggy")
            val unmatchedFp = smsInboxFingerprint("ICICIB", 1_765_000_020_000L, "INR 900 debited at Amazon")
            val targetSmsByFingerprint = mapOf(matchedFp to 777L)

            val txOverrides =
                listOf(
                    PassbookTransactionOverrideBackupRecord(
                        "txn_sms:42",
                        null,
                        "Swiggy Dinner",
                        1_765_000_010_000L,
                        matchedFp,
                        MessageProtocol.SMS.name,
                    ),
                    PassbookTransactionOverrideBackupRecord(
                        "txn_sms:88",
                        null,
                        "Amazon",
                        1_765_000_020_000L,
                        unmatchedFp,
                        MessageProtocol.SMS.name,
                    ),
                    PassbookTransactionOverrideBackupRecord("txn_manual_abc", null, "Cash", 1_765_000_030_000L),
                )
            assertEquals(2, store.restorePassbookTransactionOverridesBatch(txOverrides) { targetSmsByFingerprint[it] })
            val persistedTx = database.passbookDao().getOverridesSnapshot().associateBy { it.transactionId }
            assertEquals(setOf("txn_sms:777", "txn_manual_abc"), persistedTx.keys)
            assertEquals("Swiggy Dinner", persistedTx.getValue("txn_sms:777").overriddenMerchantName)

            val catOverrides =
                listOf(
                    PassbookCategoryOverrideBackupRecord("txn_sms:42", "Food", 1_765_000_010_000L, matchedFp, MessageProtocol.SMS.name),
                    PassbookCategoryOverrideBackupRecord(
                        "txn_sms:88",
                        "Shopping",
                        1_765_000_020_000L,
                        unmatchedFp,
                        MessageProtocol.SMS.name,
                    ),
                )
            assertEquals(1, store.restorePassbookCategoryOverridesBatch(catOverrides) { targetSmsByFingerprint[it] })
            val persistedCat = database.passbookCategoryOverrideDao().getAllSnapshot()
            assertEquals(1, persistedCat.size)
            assertEquals("txn_sms:777", persistedCat.single().transactionId)
            assertEquals("Food", persistedCat.single().categoryName)
        }

    private fun createPersistentRestoreStore(): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { database },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
        )

    private fun smsInboxFingerprint(
        address: String,
        timestampEpochMs: Long,
        body: String,
    ): String =
        MessageDeduplicator.messageFingerprint(
            address = address,
            timestampEpochMs = timestampEpochMs,
            body = body,
            messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
        )

    @Suppress("LongParameterList")
    private fun sampleSavedOfferRecord(
        sourceSmsId: String,
        senderAddress: String,
        merchantNormalized: String,
        merchantDisplayName: String,
        couponCode: String,
        fingerprint: String,
    ): SavedOfferBookmarkBackupRecord =
        SavedOfferBookmarkBackupRecord(
            offerId =
                com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
                    .deterministicOfferId(sourceSmsId = sourceSmsId, couponCode = couponCode),
            sourceSmsId = sourceSmsId,
            senderAddress = senderAddress,
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            couponCode = couponCode,
            discountSummary = "50% off",
            expiryEpochMillis = 1_770_000_000_000L,
            confidence = 0.95f,
            status = "ACTIVE",
            sourceBodyPreview = "Use code $couponCode",
            receivedAtEpochMillis = 1_765_000_000_000L,
            createdAtEpochMillis = 1_765_000_000_000L,
            updatedAtEpochMillis = 1_765_000_000_000L,
            isSaved = true,
            sourceMessageFingerprint = fingerprint,
            protocol = MessageProtocol.SMS.name,
        )

    @Test
    @Suppress("LongMethod")
    fun reminders_reconcileSourceMessageIdCrossDevice_whilePreservingReferenceCode() =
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
            val matchedFp =
                MessageDeduplicator.messageFingerprint(
                    address = "BESCOM",
                    timestampEpochMs = 1_765_000_050_000L,
                    body = "Electricity bill due tomorrow",
                    messageType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                )
            val targetSmsByFingerprint = mapOf(matchedFp to 808L)

            store.replaceRemindersWithSourceLinks(
                reminders =
                    listOf(
                        com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord(
                            record =
                                com.mysmsapp.privatesms.core.model.ReminderRecord(
                                    id = "rem-1",
                                    title = "Pay BESCOM bill",
                                    dueEpochMs = 1_765_086_400_000L,
                                    status = "ACTIVE",
                                    sourceMessageFingerprint = "REF-123",
                                ),
                            sourceMessageId = 15L,
                            sourceMessageFingerprint = matchedFp,
                            protocol = MessageProtocol.SMS.name,
                        ),
                        com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord(
                            record =
                                com.mysmsapp.privatesms.core.model.ReminderRecord(
                                    id = "rem-legacy",
                                    title = "Legacy reminder",
                                    dueEpochMs = 1_765_172_800_000L,
                                    status = "ACTIVE",
                                    sourceMessageFingerprint = "LEGACY-99",
                                ),
                            sourceMessageId = null,
                            sourceMessageFingerprint = null,
                            protocol = null,
                        ),
                    ),
                resolveSmsProviderId = { fp -> targetSmsByFingerprint[fp] },
            )

            val persisted =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .map { it.reminder }
                    .associateBy { it.reminderId }
            assertEquals(2, persisted.size)
            assertEquals(808L, persisted.getValue("rem-1").sourceMessageId)
            assertEquals("REF-123", persisted.getValue("rem-1").referenceCode)
            assertEquals(null, persisted.getValue("rem-legacy").sourceMessageId)
            assertEquals("LEGACY-99", persisted.getValue("rem-legacy").referenceCode)
        }

    @Test
    fun resolveFingerprintAndProtocol_explicitSmsPrefixNeverFallsBackToMms_ambiguousDoes() {
        val mmsMap = mapOf(42L to "mms-fp-42")
        val smsMap = emptyMap<Long, String>()

        val explicitSms =
            resolveFingerprintAndProtocol(
                parsed = CanonicalMessageIdCodec.parse("sms:42"),
                existingProtocol = null,
                smsFingerprintsByProviderId = smsMap,
                mmsFingerprintsByProviderId = mmsMap,
            )
        assertEquals(null to CanonicalMessageIdCodec.PROTOCOL_SMS, explicitSms)

        val explicitTxnSms =
            resolveFingerprintAndProtocol(
                parsed = CanonicalMessageIdCodec.parseTransactionId("txn_sms:42"),
                existingProtocol = null,
                smsFingerprintsByProviderId = smsMap,
                mmsFingerprintsByProviderId = mmsMap,
            )
        assertEquals(null to CanonicalMessageIdCodec.PROTOCOL_SMS, explicitTxnSms)

        val ambiguousRaw =
            resolveFingerprintAndProtocol(
                parsed = CanonicalMessageIdCodec.parse("42"),
                existingProtocol = null,
                smsFingerprintsByProviderId = smsMap,
                mmsFingerprintsByProviderId = mmsMap,
            )
        assertEquals("mms-fp-42" to CanonicalMessageIdCodec.PROTOCOL_MMS, ambiguousRaw)

        val ambiguousTxn =
            resolveFingerprintAndProtocol(
                parsed = CanonicalMessageIdCodec.parseTransactionId("txn_42"),
                existingProtocol = null,
                smsFingerprintsByProviderId = smsMap,
                mmsFingerprintsByProviderId = mmsMap,
            )
        assertEquals("mms-fp-42" to CanonicalMessageIdCodec.PROTOCOL_MMS, ambiguousTxn)
    }

    @Test
    fun unmatchedExplicitSmsOverride_doesNotTriggerMmsBinaryHashingFallback() =
        runBlocking {
            val openPartCalls = AtomicInteger(0)
            val gateway =
                object : FakeTelephonyProviderGateway() {
                    override fun openMmsPartInputStream(partId: Long): InputStream {
                        openPartCalls.incrementAndGet()
                        return super.openMmsPartInputStream(partId)
                    }
                }
            gateway.seedMms(
                SeedMmsSpec(
                    dateSeconds = 1_765_000_000L,
                    sender = "+15551112222",
                    text = "Existing MMS",
                    fileName = "photo.jpg",
                    contentType = "image/jpeg",
                    binaryBytes = "mms-binary-bytes".toByteArray(),
                ),
            )
            val store =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
                    providerGateway = gateway,
                )

            val restored =
                store.restorePassbookTransactionOverridesBatch(
                    overrides =
                        listOf(
                            PassbookTransactionOverrideBackupRecord(
                                "txn_sms:99",
                                null,
                                "Unmatched SMS",
                                1_765_000_000_000L,
                                "unmatched-sms-fp",
                                CanonicalMessageIdCodec.PROTOCOL_SMS,
                            ),
                        ),
                    resolveSmsProviderId = { null },
                )

            assertEquals(0, restored)
            assertEquals("Explicit SMS lookup must not trigger MMS binary part hashing", 0, openPartCalls.get())
        }
}
