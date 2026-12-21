package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RetentionCleanupWorkerTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var provider: FakeProviderGateway
    private lateinit var stateMachine: VaultTrashStateMachine
    private lateinit var retentionStore: RetentionPreferencesStore

    private val nowMillis = 1_765_500_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        provider = FakeProviderGateway()
        stateMachine =
            VaultTrashStateMachine(
                dao = db.vaultTrashDao(),
                providerGateway = provider,
                attachmentCrypto =
                    TinkStreamingAttachmentCrypto(
                        appFilesDir = context.filesDir,
                        keyWrapper =
                            object : MasterKeyWrapper {
                                override fun wrap(
                                    plaintextKey: ByteArray,
                                    associatedData: ByteArray,
                                ): ByteArray = plaintextKey.copyOf()

                                override fun unwrap(
                                    wrappedBlob: ByteArray,
                                    associatedData: ByteArray,
                                ): ByteArray = wrappedBlob.copyOf()
                            },
                    ),
                clockMillis = { nowMillis },
            )
        retentionStore = RetentionPreferencesStore(db.appMetadataDao())
    }

    @After
    fun tearDown() {
        RetentionCleanupWorker.testCoordinatorOverride = null
        db.close()
    }

    @Test
    fun `skips cleanly without touching TelephonyProvider when ROLE_SMS is not held`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            seedSms(providerId = 10L, address = "AD-HDFCBK-S", body = "OTP 123456", ageDays = 5, labelsCsv = MessageLabel.OTP.name)

            val coordinator = buildCoordinator(roleHeld = { false })
            val report = coordinator.runCleanup()

            assertTrue(report.skippedNoRole)
            assertEquals(0, report.movedToTrashCount)
            assertFalse(provider.anyCallMade.get())
        }

    @Test
    fun `moves expired OTP, Promotions, and Blocked rows to Trash while sparing starred, vaulted, fresh, and zero timestamps`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setBlockedRetention(FolderRetentionWindow.DAYS_7)

            db.blockRuleDao().upsertRule(
                BlockRuleEntity("blk-1", BlockRuleType.SENDER.name, "+919800001909", "+919800001909", 1L, 1L),
            )

            // 1. Expired OTP -> should move to TRASH_OWNED
            val expiredOtpId =
                seedSms(providerId = 1L, address = "AD-HDFCBK-S", body = "OTP 849201", ageDays = 3, labelsCsv = MessageLabel.OTP.name)
            // 2. Starred expired OTP -> MUST be spared
            val starredOtpId =
                seedSms(providerId = 2L, address = "AD-HDFCBK-S", body = "OTP 112233", ageDays = 10, labelsCsv = MessageLabel.OTP.name)
            db.starredMessageDao().star(StarredMessageEntity("sms:2", nowMillis))
            // 3. Fresh OTP (under 1 day) -> MUST be spared
            val freshOtpId =
                seedSms(providerId = 3L, address = "AD-HDFCBK-S", body = "OTP 445566", ageDays = 0, labelsCsv = MessageLabel.OTP.name)
            // 4. Expired Promotions -> should move to TRASH_OWNED
            val expiredPromoId =
                seedSms(providerId = 4L, address = "VM-SALE-P", body = "Big Sale 50% off", ageDays = 14, category = SmsCategory.PROMOTIONS)
            // 5. Expired Blocked sender -> should move to TRASH_OWNED
            val expiredBlockedId =
                seedSms(providerId = 5L, address = "+919800001909", body = "Spam call", ageDays = 10, category = SmsCategory.PERSONAL)
            // 6. Zero timestamp OTP -> MUST be spared (Golden Rule)
            val zeroTsOtpId =
                seedSms(providerId = 6L, address = "AD-HDFCBK-S", body = "OTP 778899", ageDays = null, labelsCsv = MessageLabel.OTP.name)
            // 7. VAULT_OWNED row -> MUST be untouched
            val vaultedId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 7L,
                        address = "AD-HDFCBK-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 7L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = nowMillis - 20L * RetentionPolicy.MILLIS_PER_DAY,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-S",
                        previewSummary = "Vaulted OTP 999999",
                        createdAtMillis = nowMillis,
                        updatedAtMillis = nowMillis,
                    ),
                )

            val coordinator = buildCoordinator(roleHeld = { true })
            RetentionCleanupWorker.testCoordinatorOverride = coordinator
            val worker = TestListenableWorkerBuilder<RetentionCleanupWorker>(context).build()
            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)

            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredOtpId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredBlockedId)!!.storageState)

            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(starredOtpId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(freshOtpId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(zeroTsOtpId)!!.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, db.vaultTrashDao().getMessageMetaById(vaultedId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `moves expired extended block rule messages to Trash while sparing allowlisted trusted senders`() =
        runTest {
            retentionStore.setBlockedRetention(FolderRetentionWindow.DAYS_7)

            db.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity("blk-prefix", BlockRuleType.PREFIX.name, "+919820", "+919820", 1L, 1L),
                    BlockRuleEntity("blk-keyword", BlockRuleType.KEYWORD.name, "instant loan", "instant loan", 2L, 2L),
                    BlockRuleEntity("blk-wild", "WILDCARD", "+1800*", "+1800*", 3L, 3L),
                    BlockRuleEntity(
                        "blk-nonnum",
                        "NON_NUMERIC",
                        BlockRuleMatcher.NON_NUMERIC_PATTERN,
                        BlockRuleMatcher.NON_NUMERIC_PATTERN,
                        4L,
                        4L,
                    ),
                    BlockRuleEntity("blk-intl", "INTERNATIONAL_PREFIX", "+44", "+44", 5L, 5L),
                ),
            )
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "ts-prefix",
                    displayAddress = "+91 98201 44120",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201 44120"),
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "ts-bank",
                    displayAddress = "AD-HDFCBK-S",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("AD-HDFCBK-S"),
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "ts-uk",
                    displayAddress = "+44 7700 900123",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+44 7700 900123"),
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )

            // Untrusted expired messages matching WILDCARD, NON_NUMERIC, and INTERNATIONAL_PREFIX -> TRASH_OWNED
            val expiredWildcardId =
                seedSms(
                    providerId = 11L,
                    address = "+1 800 555 0199",
                    body = "Toll-free spam",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )
            val expiredNonNumericId =
                seedSms(
                    providerId = 12L,
                    address = "VM-SPAMCO-P",
                    body = "Alphanumeric spam",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )
            val expiredIntlId =
                seedSms(
                    providerId = 13L,
                    address = "+44 7700 900999",
                    body = "Overseas spam",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )

            // Allowlisted trusted senders matching PREFIX, KEYWORD, NON_NUMERIC, and INTERNATIONAL_PREFIX -> PROVIDER_BACKED
            val trustedPrefixAndKeywordId =
                seedSms(
                    providerId = 14L,
                    address = "9820144120",
                    body = "Pre-approved instant loan info",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                )
            val trustedNonNumericId =
                seedSms(
                    providerId = 15L,
                    address = "AD-HDFCBK-S",
                    body = "Your instant loan statement",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                )
            val trustedIntlId =
                seedSms(
                    providerId = 16L,
                    address = "+447700900123",
                    body = "Family update",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                )

            val coordinator = buildCoordinator(roleHeld = { true })
            val report = coordinator.runCleanup()

            assertEquals(3, report.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredWildcardId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredNonNumericId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredIntlId)!!.storageState)

            assertEquals(
                MessageStorageState.PROVIDER_BACKED,
                db.vaultTrashDao().getMessageMetaById(trustedPrefixAndKeywordId)!!.storageState,
            )
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(trustedNonNumericId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(trustedIntlId)!!.storageState)
        }

    @Suppress("LongParameterList")
    private suspend fun seedSms(
        providerId: Long,
        address: String,
        body: String,
        ageDays: Int?,
        category: SmsCategory = SmsCategory.TRANSACTIONS,
        labelsCsv: String = "",
        isRead: Boolean = true,
    ): Long {
        val ts = if (ageDays == null) 0L else nowMillis - ageDays * RetentionPolicy.MILLIS_PER_DAY
        provider.smsRows[providerId] =
            SmsEnvelope(
                originalProviderId = providerId,
                originalThreadId = providerId,
                address = address,
                body = body,
                dateMillis = ts,
                dateSentMillis = ts,
                smsType = 1,
                read = isRead,
                seen = isRead,
                status = -1,
                locked = false,
                subId = 1,
                serviceCenter = null,
            )
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = ts,
                    isRead = isRead,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                ),
            )
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = "sms:$providerId",
                    category = category.name,
                    customFolderName = null,
                    labelsCsv = labelsCsv,
                    transactionScore = 0.8,
                    promotionScore = 0.2,
                    confidence = 0.9,
                    traiSuffix = "S",
                    traiPriorWeight = 0.5,
                    winningRuleId = "test",
                    rulePackVersion = "v1",
                    normalizedTemplateHash = "h-$providerId",
                    phishingFlagged = false,
                    passbookEligible = false,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = nowMillis,
                ),
            ),
        )
        return metaId
    }

    private fun buildCoordinator(roleHeld: () -> Boolean): RetentionCleanupCoordinator =
        RetentionCleanupCoordinator(
            isSmsRoleHeld = roleHeld,
            retentionPreferencesStore = retentionStore,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            classificationAuditDao = db.classificationAuditDao(),
            starredMessageDao = db.starredMessageDao(),
            blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
            vaultTrashStateMachine = stateMachine,
            singleMessageOverrideDao = db.singleMessageOverrideDao(),
            trustedSenderDao = db.trustedSenderDao(),
            clockMillis = { nowMillis },
        )

    @Test
    fun `spares trusted senders when block_rules is empty and spares non-spam SingleMessageOverrideEntity despite stale SPAM audit`() =
        runTest {
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "ts-rescued-bank",
                    displayAddress = "+91 98201 44120",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("+91 98201 44120"),
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            // 1. Expired spam from trusted sender while block_rules is empty -> MUST be spared
            val trustedSpamId =
                seedSms(
                    providerId = 41L,
                    address = "+919820144120",
                    body = "Rescued bank alert with stale spam audit",
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )
            // 2. Expired spam from untrusted sender with non-spam SingleMessageOverrideEntity -> MUST be spared
            val overriddenSpamId =
                seedSms(
                    providerId = 42L,
                    address = "+919800009999",
                    body = "Restored quarantined message with stale spam audit",
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity(
                    messageId = "sms:42",
                    targetCategory = SmsCategory.PERSONAL.name,
                    customFolderName = null,
                    updatedAtEpochMs = nowMillis,
                ),
            )
            // 3. Expired spam from untrusted sender with no override -> MUST move to TRASH_OWNED
            val genuineSpamId =
                seedSms(
                    providerId = 43L,
                    address = "+919800008888",
                    body = "Win free prize click now",
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )

            val coordinator = buildCoordinator(roleHeld = { true })
            val report = coordinator.runCleanup()

            assertFalse(report.skippedNoRole)
            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(trustedSpamId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(overriddenSpamId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(genuineSpamId)!!.storageState)
        }

    @Test
    fun `spares expired unread messages when keepUnread is true and sweeps them when keepUnread is false`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)

            val unreadOtpId =
                seedSms(
                    providerId = 61L,
                    address = "AD-HDFCBK-S",
                    body = "OTP 111222",
                    ageDays = 3,
                    labelsCsv = MessageLabel.OTP.name,
                    isRead = false,
                )
            val readOtpId =
                seedSms(
                    providerId = 62L,
                    address = "AD-HDFCBK-S",
                    body = "OTP 333444",
                    ageDays = 3,
                    labelsCsv = MessageLabel.OTP.name,
                    isRead = true,
                )
            val unreadPromoId =
                seedSms(
                    providerId = 63L,
                    address = "VM-SALE-P",
                    body = "Flash sale 50% off",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    isRead = false,
                )

            val coordinator = buildCoordinator(roleHeld = { true })

            // Default keepUnread = true: only read expired OTP moves to Trash; unread rows are spared
            val firstReport = coordinator.runCleanup()
            assertEquals(1, firstReport.movedToTrashCount)
            assertEquals(2, firstReport.skippedUnreadCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(readOtpId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(unreadOtpId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(unreadPromoId)!!.storageState)

            // Opting out (keepUnread = false): remaining expired unread rows move to Trash
            retentionStore.setKeepUnread(false)
            val secondReport = coordinator.runCleanup()
            assertEquals(2, secondReport.movedToTrashCount)
            assertEquals(0, secondReport.skippedUnreadCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unreadOtpId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unreadPromoId)!!.storageState)
        }

    private class FakeProviderGateway : TelephonyProviderGateway {
        val smsRows = LinkedHashMap<Long, SmsEnvelope>()
        val anyCallMade = AtomicBoolean(false)

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
            anyCallMade.set(true)
            return smsRows[providerSmsId]
        }

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? {
            anyCallMade.set(true)
            return null
        }

        override fun openMmsPartInputStream(partId: Long): InputStream {
            anyCallMade.set(true)
            return ByteArrayInputStream(ByteArray(0))
        }

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> {
            anyCallMade.set(true)
            return smsRows.values.toList()
        }

        override fun listAllMmsRecords(): List<ProviderMmsRecord> {
            anyCallMade.set(true)
            return emptyList()
        }

        override fun deleteSms(providerSmsId: Long): Boolean {
            anyCallMade.set(true)
            return smsRows.remove(providerSmsId) != null
        }

        override fun deleteMms(providerPduId: Long): Boolean {
            anyCallMade.set(true)
            return false
        }

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
            anyCallMade.set(true)
            val id = envelope.originalProviderId.takeIf { it > 0L } ?: ((smsRows.keys.maxOrNull() ?: 0L) + 1L)
            smsRows[id] = envelope.copy(originalProviderId = id)
            return InsertedProviderMessage(
                providerId = id,
                threadId = envelope.originalThreadId,
                providerUri = "content://sms/$id",
            )
        }

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage {
            anyCallMade.set(true)
            return InsertedProviderMessage(
                providerId = 0L,
                threadId = envelope.pdu.originalThreadId,
                providerUri = "content://mms/0",
            )
        }

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = "content://sms/$providerId"
    }
}
