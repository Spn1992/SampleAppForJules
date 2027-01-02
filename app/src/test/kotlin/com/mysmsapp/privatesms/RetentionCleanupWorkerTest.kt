@file:Suppress("TooManyFunctions", "LargeClass")

package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditDao
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.ThreadAutoDeleteEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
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
import java.util.concurrent.atomic.AtomicInteger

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
    fun `previewScopedCleanup and runScopedCleanup use read-only defaults when OFF and protect golden messages`() =
        runTest {
            // Both Promotions and OTP retention remain OFF (default).
            assertEquals(FolderRetentionWindow.OFF, retentionStore.getPreferences().promotions)
            assertEquals(OtpRetentionWindow.OFF, retentionStore.getPreferences().otp)

            val oldPromoId =
                seedSms(providerId = 101L, address = "VM-SALE-P", body = "50% off today", ageDays = 10, category = SmsCategory.PROMOTIONS)
            val freshPromoId =
                seedSms(providerId = 102L, address = "VM-SALE-P", body = "Fresh promo", ageDays = 2, category = SmsCategory.PROMOTIONS)
            val starredPromoId =
                seedSms(providerId = 103L, address = "VM-SALE-P", body = "Saved coupon", ageDays = 14, category = SmsCategory.PROMOTIONS)
            db.starredMessageDao().star(StarredMessageEntity("sms:103", nowMillis))
            val pinnedPromoId =
                seedSms(providerId = 104L, address = "VM-SALE-P", body = "Pinned deal", ageDays = 14, category = SmsCategory.PROMOTIONS)
            db.pinnedMessageDao().pinMessages(
                listOf(PinnedMessageEntity(104L, "sms:104", "Pinned deal", nowMillis, nowMillis)),
            )
            val unreadPromoId =
                seedSms(
                    providerId = 105L,
                    address = "VM-SALE-P",
                    body = "Unread promo",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    isRead = false,
                )
            val oldOtpId =
                seedSms(providerId = 106L, address = "AD-HDFCBK-S", body = "OTP 849201", ageDays = 3, labelsCsv = MessageLabel.OTP.name)
            val freshOtpId =
                seedSms(providerId = 107L, address = "AD-HDFCBK-S", body = "OTP 112233", ageDays = 0, labelsCsv = MessageLabel.OTP.name)

            val coordinator = buildCoordinator(roleHeld = { true })

            val promoPreview = coordinator.previewScopedCleanup(OnDemandCleanupScope.PROMOTIONS)
            assertEquals(1, promoPreview.eligibleCount)
            assertEquals(1, promoPreview.sparedStarredCount)
            assertEquals(1, promoPreview.sparedPinnedCount)
            assertEquals(1, promoPreview.sparedUnreadCount)
            assertEquals(7, promoPreview.activeWindowDays)
            // Must NOT mutate RetentionPreferences
            assertEquals(FolderRetentionWindow.OFF, retentionStore.getPreferences().promotions)

            val promoResult = coordinator.runScopedCleanup(OnDemandCleanupScope.PROMOTIONS)
            assertFalse(promoResult.skippedNoRole)
            assertEquals(listOf(oldPromoId), promoResult.movedMetaIds)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(oldPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(freshPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(starredPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinnedPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(unreadPromoId)!!.storageState)
            // OTP untouched by PROMOTIONS scope
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(oldOtpId)!!.storageState)

            val otpPreview = coordinator.previewScopedCleanup(OnDemandCleanupScope.EXPIRED_OTPS)
            assertEquals(1, otpPreview.eligibleCount)
            assertEquals(1, otpPreview.activeWindowDays)
            assertEquals(OtpRetentionWindow.OFF, retentionStore.getPreferences().otp)

            val otpResult = coordinator.runScopedCleanup(OnDemandCleanupScope.EXPIRED_OTPS)
            assertFalse(otpResult.skippedNoRole)
            assertEquals(listOf(oldOtpId), otpResult.movedMetaIds)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(oldOtpId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(freshOtpId)!!.storageState)
        }

    @Test
    fun `runScopedCleanup skips cleanly without touching TelephonyProvider when ROLE_SMS is not held`() =
        runTest {
            seedSms(providerId = 201L, address = "VM-SALE-P", body = "Big Sale", ageDays = 14, category = SmsCategory.PROMOTIONS)
            val coordinator = buildCoordinator(roleHeld = { false })

            val result = coordinator.runScopedCleanup(OnDemandCleanupScope.PROMOTIONS)

            assertTrue(result.skippedNoRole)
            assertTrue(result.movedMetaIds.isEmpty())
            assertFalse(provider.anyCallMade.get())
        }

    @Test
    fun `protects all pinned message IDs across a multi-pin thread during retention cleanup`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)

            val threadId = 77L
            val pinned1Id =
                seedSms(providerId = 701L, address = "VM-SALE-P", body = "Pinned deal 1", ageDays = 20, category = SmsCategory.PROMOTIONS)
            val pinned2Id =
                seedSms(providerId = 702L, address = "VM-SALE-P", body = "Pinned deal 2", ageDays = 20, category = SmsCategory.PROMOTIONS)
            val pinned3Id =
                seedSms(providerId = 703L, address = "VM-SALE-P", body = "Pinned deal 3", ageDays = 20, category = SmsCategory.PROMOTIONS)
            val unpinnedId =
                seedSms(
                    providerId = 704L,
                    address = "VM-SALE-P",
                    body = "Unpinned expired deal",
                    ageDays = 20,
                    category = SmsCategory.PROMOTIONS,
                )

            db.pinnedMessageDao().pinMessages(
                listOf(
                    com.mysmsapp.privatesms.core.database.PinnedMessageEntity(
                        threadId,
                        "sms:701",
                        "Pinned deal 1",
                        nowMillis,
                        nowMillis + 1L,
                    ),
                    com.mysmsapp.privatesms.core.database.PinnedMessageEntity(
                        threadId,
                        "sms:702",
                        "Pinned deal 2",
                        nowMillis,
                        nowMillis + 2L,
                    ),
                    com.mysmsapp.privatesms.core.database.PinnedMessageEntity(
                        threadId,
                        "sms:703",
                        "Pinned deal 3",
                        nowMillis,
                        nowMillis + 3L,
                    ),
                ),
            )

            val coordinator = buildCoordinator(roleHeld = { true })
            val report = coordinator.runCleanup()

            assertEquals(3, report.skippedPinnedCount)
            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinned1Id)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinned2Id)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinned3Id)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unpinnedId)!!.storageState)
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
        previewSummary: String = body,
        normalizedTemplateHash: String = "h-$providerId",
        passbookEligible: Boolean = false,
        traiSuffix: String = "S",
        winningRuleId: String = "test",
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
                    previewSummary = previewSummary,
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
                    traiSuffix = traiSuffix,
                    traiPriorWeight = 0.5,
                    winningRuleId = winningRuleId,
                    rulePackVersion = "v1",
                    normalizedTemplateHash = normalizedTemplateHash,
                    phishingFlagged = false,
                    passbookEligible = passbookEligible,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = nowMillis,
                ),
            ),
        )
        return metaId
    }

    @Suppress("LongParameterList")
    private suspend fun seedMms(
        providerId: Long,
        address: String,
        previewSummary: String,
        ageDays: Int?,
        category: SmsCategory = SmsCategory.PROMOTIONS,
        subject: String? = null,
        parts: List<ProviderMmsPartDescriptor> = emptyList(),
        isRead: Boolean = true,
    ): Long {
        val ts = if (ageDays == null) 0L else nowMillis - ageDays * RetentionPolicy.MILLIS_PER_DAY
        provider.mmsRows[providerId] =
            ProviderMmsRecord(
                pdu =
                    MmsPduHeader(
                        originalPduId = providerId,
                        originalThreadId = providerId,
                        msgBox = 1,
                        dateSeconds = ts / 1_000L,
                        dateSentSeconds = ts / 1_000L,
                        read = isRead,
                        seen = isRead,
                        subject = subject,
                    ),
                addresses = listOf(MmsAddressEntry(0, address, MmsAddressEntry.PDU_HEADER_FROM)),
                parts = parts,
            )
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = address,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = providerId,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = ts,
                    isRead = isRead,
                    displayTitle = address,
                    previewSummary = previewSummary,
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                ),
            )
        db.classificationAuditDao().upsertAll(
            listOf(
                ClassificationAuditEntity(
                    messageId = "mms:$providerId",
                    category = category.name,
                    customFolderName = null,
                    labelsCsv = "",
                    transactionScore = 0.2,
                    promotionScore = 0.8,
                    confidence = 0.9,
                    traiSuffix = "P",
                    traiPriorWeight = 0.5,
                    winningRuleId = "test",
                    rulePackVersion = "v1",
                    normalizedTemplateHash = "mms-$providerId",
                    phishingFlagged = false,
                    passbookEligible = false,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = nowMillis,
                ),
            ),
        )
        return metaId
    }

    private fun buildCoordinator(
        roleHeld: () -> Boolean,
        contactsResolver: ContactsResolver = EmptyContactsResolver,
    ): RetentionCleanupCoordinator =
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
            scopedMoveRuleDao = db.scopedMoveRuleDao(),
            keywordSortingRuleDao = db.keywordSortingRuleDao(),
            telephonyProviderGateway = provider,
            pinnedMessageDao = db.pinnedMessageDao(),
            threadAutoDeleteDao = db.threadAutoDeleteDao(),
            contactsResolver = contactsResolver,
            clockMillis = { nowMillis },
        )

    @Test
    @Suppress("LongMethod")
    fun `blocked retention spares saved contacts from body rules while enforcing SENDER rules and skipping lookups`() =
        runTest {
            retentionStore.setBlockedRetention(FolderRetentionWindow.DAYS_7)
            val savedAddress = "+919876543210"
            val explicitlyBlockedSavedAddress = "+919876543299"
            val unsavedAddress = "+919800000001"
            val batchCalls = AtomicInteger(0)
            val fakeContactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? =
                        if (address == savedAddress || address == explicitlyBlockedSavedAddress) {
                            ContactSummary(displayName = "Saved Contact", phoneNumber = address)
                        } else {
                            null
                        }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: android.net.Uri): List<ContactSummary> = emptyList()

                    override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> {
                        batchCalls.incrementAndGet()
                        return addresses.distinct().associateWith { addr ->
                            addr == savedAddress || addr == explicitlyBlockedSavedAddress
                        }
                    }
                }

            // Phase 1: sender-only rule -> must skip contact batch resolution and trash explicitly blocked saved contact
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk-sender-saved",
                    ruleType = BlockRuleType.SENDER.name,
                    pattern = explicitlyBlockedSavedAddress,
                    normalizedPattern = explicitlyBlockedSavedAddress,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val explicitBlockedId =
                seedSms(
                    providerId = 9001L,
                    address = explicitlyBlockedSavedAddress,
                    body = "Hello there",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )
            val savedKeywordId =
                seedSms(
                    providerId = 9002L,
                    address = savedAddress,
                    body = "Did you get an instant loan?",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )
            val unsavedKeywordId =
                seedSms(
                    providerId = 9003L,
                    address = unsavedAddress,
                    body = "Avail instant loan today",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                )

            val senderOnlyCoordinator = buildCoordinator(roleHeld = { true }, contactsResolver = fakeContactsResolver)
            senderOnlyCoordinator.runCleanup()
            assertEquals("Sender-only rules must not query ContactsResolver", 0, batchCalls.get())
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(explicitBlockedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(savedKeywordId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(unsavedKeywordId)!!.storageState)

            // Phase 2: add KEYWORD rule -> saved contact is spared, unsaved sender is moved to trash
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk-kw-loan",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "instant loan",
                    normalizedPattern = "instant loan",
                    createdAtEpochMillis = 2L,
                    updatedAtEpochMillis = 2L,
                ),
            )
            val bodyRuleCoordinator = buildCoordinator(roleHeld = { true }, contactsResolver = fakeContactsResolver)
            bodyRuleCoordinator.runCleanup()
            assertEquals(1, batchCalls.get())
            assertEquals(
                "Saved contact matching KEYWORD rule must be spared from blocked retention",
                MessageStorageState.PROVIDER_BACKED,
                db.vaultTrashDao().getMessageMetaById(savedKeywordId)!!.storageState,
            )
            assertEquals(
                "Unsaved sender matching KEYWORD rule must move to Trash",
                MessageStorageState.TRASH_OWNED,
                db.vaultTrashDao().getMessageMetaById(unsavedKeywordId)!!.storageState,
            )
        }

    @Test
    fun `spares pinned OTP and promotional messages while moving unpinned expired messages to Trash`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)

            val pinnedOtp = seedSms(801L, "AD-HDFCBK-S", "Your OTP is 789012", ageDays = 5, labelsCsv = MessageLabel.OTP.name)
            val unpinnedOtp = seedSms(802L, "AD-HDFCBK-S", "Your OTP is 456789", ageDays = 5, labelsCsv = MessageLabel.OTP.name)
            val pinnedPromo = seedSms(803L, "VM-SWIGGY-P", "Flat 50% off today", ageDays = 14, category = SmsCategory.PROMOTIONS)
            val unpinnedPromo = seedSms(804L, "VM-SWIGGY-P", "Weekend sale 40% off", ageDays = 14, category = SmsCategory.PROMOTIONS)

            db.pinnedMessageDao().pinMessages(
                listOf(
                    PinnedMessageEntity(801L, "sms:801", "Your OTP is 789012", nowMillis, nowMillis),
                    PinnedMessageEntity(803L, "sms:803", "Flat 50% off today", nowMillis, nowMillis),
                ),
            )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.skippedPinnedCount)
            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinnedOtp)?.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinnedPromo)?.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unpinnedOtp)?.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unpinnedPromo)?.storageState)
        }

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

    @Test
    @Suppress("LongMethod")
    fun `spares broad-block-matched messages with non-spam SingleMessageOverride while trashing unrescued matches`() =
        runTest {
            retentionStore.setBlockedRetention(FolderRetentionWindow.DAYS_7)
            db.blockRuleDao().upsertRules(
                listOf(
                    BlockRuleEntity("blk-kw", BlockRuleType.KEYWORD.name, "instant loan", "instant loan", 1L, 1L),
                    BlockRuleEntity("blk-pfx", BlockRuleType.PREFIX.name, "+919820", "+919820", 2L, 2L),
                    BlockRuleEntity("blk-wild", "WILDCARD", "+1800*", "+1800*", 3L, 3L),
                    BlockRuleEntity("blk-intl", "INTERNATIONAL_PREFIX", "+44", "+44", 4L, 4L),
                ),
            )

            val rescuedKeywordId = seedSms(101L, "+919811112222", "Your instant loan closure letter", 14, SmsCategory.PERSONAL)
            val rescuedPrefixId = seedSms(102L, "+919820123456", "Family dinner update", 14, SmsCategory.PERSONAL)
            val rescuedWildcardId = seedSms(103L, "+18005551234", "Support ticket confirmation", 14, SmsCategory.PERSONAL)
            val rescuedIntlId = seedSms(104L, "+447700900456", "London flight itinerary", 14, SmsCategory.PERSONAL)

            db.singleMessageOverrideDao().upsertOverrides(
                listOf("sms:101", "sms:102", "sms:103", "sms:104").map { msgId ->
                    SingleMessageOverrideEntity(msgId, SmsCategory.PERSONAL.name, null, nowMillis)
                },
            )

            val unrescuedKeywordId = seedSms(105L, "+919811113333", "Get instant loan today", 14, SmsCategory.PERSONAL)
            val unrescuedIntlId = seedSms(106L, "+447700900789", "Overseas marketing", 14, SmsCategory.PERSONAL)

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedKeywordId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedPrefixId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedWildcardId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedIntlId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unrescuedKeywordId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unrescuedIntlId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `spares messages moved out of PROMOTIONS or SPAM via single override, scoped rules, and enabled keyword rules`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            val singleRescuedPromoId = seedSms(201L, "VM-SALE-P", "Member receipt", 14, SmsCategory.PROMOTIONS)
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity("sms:201", SmsCategory.PERSONAL.name, null, nowMillis),
            )

            val similarSender = TraiHeaderParser.parse("AD-SHOP-S").normalizedSender
            val similarRescuedPromoId =
                seedSms(
                    providerId = 202L,
                    address = "AD-SHOP-S",
                    body = "Order delivered",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    labelsCsv = MessageLabel.DELIVERY.name,
                    normalizedTemplateHash = "tpl-order-delivery",
                )
            val nonMatchingSimilarPromoId =
                seedSms(
                    providerId = 203L,
                    address = "AD-SHOP-S",
                    body = "Weekend mega sale",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    labelsCsv = MessageLabel.OFFER.name,
                    normalizedTemplateHash = "tpl-promo-sale",
                )
            db.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity.fromModel(
                    ScopedMoveRule(
                        ruleId = "rule-similar-order",
                        normalizedSender = similarSender,
                        displaySender = "AD-SHOP-S",
                        scope = RuleScope.SIMILAR_MESSAGES,
                        targetCategory = SmsCategory.TRANSACTIONS,
                        normalizedTemplateHash = "tpl-order-delivery",
                        intentLabels = setOf(MessageLabel.DELIVERY),
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )

            val allNonOtpSender = TraiHeaderParser.parse("AX-CLUB-S").normalizedSender
            val allNonOtpRescuedSpamId = seedSms(204L, "AX-CLUB-S", "Monthly statement ready", 14, SmsCategory.SPAM)
            db.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity.fromModel(
                    ScopedMoveRule(
                        ruleId = "rule-all-non-otp",
                        normalizedSender = allNonOtpSender,
                        displaySender = "AX-CLUB-S",
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.PERSONAL,
                        normalizedTemplateHash = "",
                        intentLabels = emptySet(),
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )

            val keywordRescuedPromoId = seedSms(205L, "VM-HOTEL-P", "Your booking invoice is ready", 14, SmsCategory.PROMOTIONS)
            val disabledKeywordPromoId = seedSms(206L, "VM-HOTEL-P", "Special voucher code inside", 14, SmsCategory.PROMOTIONS)
            db.keywordSortingRuleDao().upsertAll(
                listOf(
                    KeywordSortingRuleEntity(
                        ruleId = "kw-invoice",
                        keyword = "invoice",
                        targetCategory = SmsCategory.TRANSACTIONS.name,
                        matchMode = KeywordMatchMode.WHOLE_WORD.name,
                        isEnabled = true,
                        priority = 10,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                    KeywordSortingRuleEntity(
                        ruleId = "kw-disabled",
                        keyword = "voucher",
                        targetCategory = SmsCategory.PERSONAL.name,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = false,
                        priority = 10,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(singleRescuedPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(similarRescuedPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(allNonOtpRescuedSpamId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(keywordRescuedPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(nonMatchingSimilarPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(disabledKeywordPromoId)!!.storageState)
        }

    @Test
    fun `verifies full provider body when previewSummary is truncated so rescuing keyword rule spares expired message`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-receipt",
                    keyword = "tax-receipt",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 5,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            val longPrefix = "Seasonal update from your merchant partner with account details and loyalty summary. ".repeat(2)
            val fullRescuedPromoBody = "${longPrefix}Download your official tax-receipt from the portal."
            val fullRescuedSpamBody = "${longPrefix}Reference tax-receipt attached for reimbursement."
            val fullUnrescuedPromoBody = "${longPrefix}Visit our store for weekend discounts."

            val rescuedPromoId =
                seedSms(
                    providerId = 301L,
                    address = "VM-MERCH-P",
                    body = fullRescuedPromoBody,
                    previewSummary = fullRescuedPromoBody.take(120),
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                )
            val rescuedSpamId =
                seedSms(
                    providerId = 302L,
                    address = "+919800001234",
                    body = fullRescuedSpamBody,
                    previewSummary = fullRescuedSpamBody.take(120),
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )
            val unrescuedPromoId =
                seedSms(
                    providerId = 303L,
                    address = "VM-MERCH-P",
                    body = fullUnrescuedPromoBody,
                    previewSummary = fullUnrescuedPromoBody.take(120),
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedSpamId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unrescuedPromoId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `moves Personal messages reclassified into PROMOTIONS or SPAM by user overrides or rules to Trash once expired`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            val overrideToPromoId = seedSms(401L, "+919800110001", "Personal moved to promo", 14, SmsCategory.PERSONAL)
            val overrideToSpamId = seedSms(402L, "+919800110002", "Personal moved to spam", 14, SmsCategory.PERSONAL)
            db.singleMessageOverrideDao().upsertOverrides(
                listOf(
                    SingleMessageOverrideEntity("sms:401", SmsCategory.PROMOTIONS.name, null, nowMillis),
                    SingleMessageOverrideEntity("sms:402", SmsCategory.SPAM.name, null, nowMillis),
                ),
            )

            val scopedPromoSender = TraiHeaderParser.parse("+919800110003").normalizedSender
            val scopedToPromoId =
                seedSms(
                    providerId = 403L,
                    address = "+919800110003",
                    body = "Newsletter digest",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                    normalizedTemplateHash = "tpl-digest",
                )
            val scopedSpamSender = TraiHeaderParser.parse("+919800110004").normalizedSender
            val scopedToSpamId = seedSms(404L, "+919800110004", "Cold outreach", 14, SmsCategory.PERSONAL)
            db.scopedMoveRuleDao().upsertRules(
                listOf(
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-personal-to-promo",
                            normalizedSender = scopedPromoSender,
                            displaySender = "+919800110003",
                            scope = RuleScope.SIMILAR_MESSAGES,
                            targetCategory = SmsCategory.PROMOTIONS,
                            normalizedTemplateHash = "tpl-digest",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-personal-to-spam",
                            normalizedSender = scopedSpamSender,
                            displaySender = "+919800110004",
                            scope = RuleScope.ALL_NON_OTP,
                            targetCategory = SmsCategory.SPAM,
                            normalizedTemplateHash = "",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                ),
            )

            val keywordToPromoId = seedSms(405L, "+919800110005", "Exclusive coupon inside", 14, SmsCategory.PERSONAL)
            val keywordToSpamId = seedSms(406L, "+919800110006", "Guaranteed jackpot winner", 14, SmsCategory.PERSONAL)
            val untouchedPersonalId = seedSms(407L, "+919800110007", "See you at 5pm", 14, SmsCategory.PERSONAL)
            db.keywordSortingRuleDao().upsertAll(
                listOf(
                    KeywordSortingRuleEntity(
                        ruleId = "kw-to-promo",
                        keyword = "coupon",
                        targetCategory = SmsCategory.PROMOTIONS.name,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = true,
                        priority = 1,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                    KeywordSortingRuleEntity(
                        ruleId = "kw-to-spam",
                        keyword = "jackpot",
                        targetCategory = SmsCategory.SPAM.name,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = true,
                        priority = 1,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(6, report.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(overrideToPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(overrideToSpamId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(scopedToPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(scopedToSpamId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(keywordToPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(keywordToSpamId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(untouchedPersonalId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `enforces JointSmsScorer override precedence and spares SingleMessageOverride rescues from OTP retention`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)

            val sender = TraiHeaderParser.parse("AX-BANK-S").normalizedSender
            db.scopedMoveRuleDao().upsertRules(
                listOf(
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-all-promo",
                            normalizedSender = sender,
                            displaySender = "AX-BANK-S",
                            scope = RuleScope.ALL_NON_OTP,
                            targetCategory = SmsCategory.PROMOTIONS,
                            normalizedTemplateHash = "",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-similar-personal",
                            normalizedSender = sender,
                            displaySender = "AX-BANK-S",
                            scope = RuleScope.SIMILAR_MESSAGES,
                            targetCategory = SmsCategory.PERSONAL,
                            normalizedTemplateHash = "tpl-keep",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                ),
            )
            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-promo-low",
                    keyword = "alert",
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 1,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            // 1. SingleMessageOverride(PERSONAL) beats ALL_NON_OTP(PROMOTIONS) -> spared
            val singleBeatsScopedId = seedSms(501L, "AX-BANK-S", "Account alert", 14, SmsCategory.PROMOTIONS)
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity("sms:501", SmsCategory.PERSONAL.name, null, nowMillis),
            )
            // 2. SIMILAR_MESSAGES(PERSONAL) beats ALL_NON_OTP(PROMOTIONS) and KeywordSortingRule(PROMOTIONS) -> spared
            val similarBeatsAllId =
                seedSms(502L, "AX-BANK-S", "Branch alert", 14, SmsCategory.PROMOTIONS, normalizedTemplateHash = "tpl-keep")
            // 3. Expired OTP-labeled message rescued to PERSONAL via SingleMessageOverride -> spared
            val rescuedOtpId =
                seedSms(
                    503L,
                    "AD-HDFCBK-S",
                    "Rs 5000 credited. Never share OTP.",
                    3,
                    SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.OTP.name,
                )
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity("sms:503", SmsCategory.PERSONAL.name, null, nowMillis),
            )
            // 4. Genuine non-overridden expired OTP -> still trashed under OTP retention
            val genuineExpiredOtpId =
                seedSms(504L, "AD-HDFCBK-S", "OTP 456789", 3, SmsCategory.TRANSACTIONS, labelsCsv = MessageLabel.OTP.name)

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(singleBeatsScopedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(similarBeatsAllId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedOtpId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(genuineExpiredOtpId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `skips OTP retention for passbookEligible, financial ledger labels, and rescued single overrides while trashing genuine OTPs`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)

            val passbookEligibleId =
                seedSms(
                    providerId = 601L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 5000 credited. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                    passbookEligible = true,
                )
            val debitLabeledId =
                seedSms(
                    providerId = 602L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 1200 debited. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.DEBIT.name}",
                )
            val creditLabeledId =
                seedSms(
                    providerId = 603L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 2500 credited. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.CREDIT.name}",
                )
            val refundLabeledId =
                seedSms(
                    providerId = 604L,
                    address = "AX-HDFCBK-S",
                    body = "Refund of Rs 999. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.REFUND.name}",
                )
            val financialTxnLabeledId =
                seedSms(
                    providerId = 605L,
                    address = "AX-HDFCBK-S",
                    body = "Card spend Rs 700. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.FINANCIAL_TRANSACTION.name}",
                )
            val rescuedToTxId =
                seedSms(
                    providerId = 606L,
                    address = "AX-HDFCBK-S",
                    body = "Legacy misclassified bank alert. Never share OTP.",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                )
            db.singleMessageOverrideDao().upsertOverride(
                SingleMessageOverrideEntity("sms:606", SmsCategory.TRANSACTIONS.name, null, nowMillis),
            )
            val genuineOtpId =
                seedSms(
                    providerId = 607L,
                    address = "AD-HDFCBK-T",
                    body = "849201 is your OTP for NetBanking login.",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(passbookEligibleId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(debitLabeledId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(creditLabeledId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(refundLabeledId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(financialTxnLabeledId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedToTxId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(genuineOtpId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `skips OTP retention for security alerts, mandates, balance updates, delivery, and travel while trashing standalone OTPs`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)

            val securityAlertId =
                seedSms(
                    providerId = 611L,
                    address = "AX-HDFCBK-S",
                    body = "Security alert: Card blocked. Do not share PIN.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.SECURITY_ALERT.name}",
                )
            val mandateId =
                seedSms(
                    providerId = 612L,
                    address = "AX-HDFCBK-S",
                    body = "e-Mandate UMN 998877 registered for Rs 1500.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.MANDATE.name}",
                )
            val balanceUpdateId =
                seedSms(
                    providerId = 613L,
                    address = "AX-HDFCBK-S",
                    body = "Available balance in A/c XX4829 is Rs 12500.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.BALANCE_UPDATE.name}",
                )
            val deliveryId =
                seedSms(
                    providerId = 614L,
                    address = "VM-BLUDRT-S",
                    body = "Package AWB 778899 out for delivery to PIN 560001.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.DELIVERY.name}",
                )
            val travelId =
                seedSms(
                    providerId = 615L,
                    address = "AX-IRCTCT-S",
                    body = "PNR 684920 confirmed for Train 12951.",
                    ageDays = 5,
                    labelsCsv = "${MessageLabel.OTP.name},${MessageLabel.TRAVEL.name}",
                )
            val standaloneOtpId =
                seedSms(
                    providerId = 616L,
                    address = "AD-HDFCBK-T",
                    body = "482915 is your OTP for NetBanking login.",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(1, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(securityAlertId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(mandateId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(balanceUpdateId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(deliveryId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(travelId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(standaloneOtpId)!!.storageState)
        }

    @Test
    fun `keepUnread spares expired message when message_meta is stale read but live TelephonyProvider is unread`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            retentionStore.setKeepUnread(true)

            // Seed expired OTP as read in message_meta, then flip live provider to unread (READ = 0)
            val staleReadProtectedId =
                seedSms(
                    providerId = 901L,
                    address = "AD-HDFCBK-S",
                    body = "OTP 111222",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                    isRead = true,
                )
            provider.smsRows[901L] = provider.smsRows[901L]!!.copy(read = false)

            // Seed expired OTP that is genuinely read in both message_meta and provider -> should move to trash
            val genuinelyReadId =
                seedSms(
                    providerId = 902L,
                    address = "AD-HDFCBK-S",
                    body = "OTP 333444",
                    ageDays = 5,
                    labelsCsv = MessageLabel.OTP.name,
                    isRead = true,
                )

            val coordinator = buildCoordinator(roleHeld = { true })
            val report = coordinator.runCleanup()

            assertEquals(1, report.movedToTrashCount)
            assertEquals(1, report.skippedUnreadCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(staleReadProtectedId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(genuinelyReadId)!!.storageState)
        }

    @Test
    fun `keepUnread cleans up expired message after read state is updated to read`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setKeepUnread(true)

            val promoMetaId =
                seedSms(
                    providerId = 905L,
                    address = "VM-SALE-P",
                    body = "Sale 50% off",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    isRead = false,
                )

            val coordinator = buildCoordinator(roleHeld = { true })
            val firstReport = coordinator.runCleanup()
            assertEquals(0, firstReport.movedToTrashCount)
            assertEquals(1, firstReport.skippedUnreadCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(promoMetaId)!!.storageState)

            // Simulate user reading the message (provider + write-through message_meta update)
            provider.smsRows[905L] = provider.smsRows[905L]!!.copy(read = true)
            db.vaultTrashDao().markProviderBackedThreadsAsRead(listOf(905L), nowMillis + 100L)

            val secondReport = coordinator.runCleanup()
            assertEquals(1, secondReport.movedToTrashCount)
            assertEquals(0, secondReport.skippedUnreadCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(promoMetaId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `per-thread auto-delete runs when all global buckets are Off and spares starred, pinned, vaulted, zero-ts, and unread`() =
        runTest {
            // All global retention buckets remain OFF (default). Enable keepUnread to verify unread protection.
            retentionStore.setKeepUnread(true)

            // Active 7-day auto-delete timer for thread 910 (by canonical thread key) and sender +919876500111
            db.threadAutoDeleteDao().upsert(
                ThreadAutoDeleteEntity(
                    threadKey = "thread:910",
                    retentionDays = 7,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
            db.threadAutoDeleteDao().upsert(
                ThreadAutoDeleteEntity(
                    threadKey = "sender:+919876500111",
                    retentionDays = 7,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            // 1. Expired read message in timed thread:910 -> TRASH_OWNED
            val expiredTimedId =
                seedSms(
                    providerId = 910L,
                    address = "+919800001001",
                    body = "Old timed chat message",
                    ageDays = 10,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )
            // 2. Fresh read message in timed sender thread -> PROVIDER_BACKED
            val freshTimedId =
                seedSms(
                    providerId = 911L,
                    address = "+919876500111",
                    body = "Recent timed chat message",
                    ageDays = 3,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )
            // 3. Starred expired message in timed sender thread -> spared
            val starredTimedId =
                seedSms(
                    providerId = 912L,
                    address = "+919876500111",
                    body = "Starred timed message",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )
            db.starredMessageDao().star(StarredMessageEntity("sms:912", nowMillis))
            // 4. Pinned expired message in timed sender thread -> spared
            val pinnedTimedId =
                seedSms(
                    providerId = 913L,
                    address = "+919876500111",
                    body = "Pinned timed message",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )
            db.pinnedMessageDao().pinMessages(
                listOf(PinnedMessageEntity(913L, "sms:913", "Pinned timed message", nowMillis, nowMillis)),
            )
            // 5. Unread expired message in timed sender thread (keepUnread=true) -> spared
            val unreadTimedId =
                seedSms(
                    providerId = 914L,
                    address = "+919876500111",
                    body = "Unread timed message",
                    ageDays = 14,
                    category = SmsCategory.PERSONAL,
                    isRead = false,
                )
            // 6. Zero-timestamp message in timed sender thread -> spared
            val zeroTsTimedId =
                seedSms(
                    providerId = 915L,
                    address = "+919876500111",
                    body = "Zero timestamp timed message",
                    ageDays = null,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )
            // 7. VAULT_OWNED message in timed sender thread -> untouched
            val vaultedTimedId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 916L,
                        address = "+919876500111",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 916L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = nowMillis - 20L * RetentionPolicy.MILLIS_PER_DAY,
                        isRead = true,
                        displayTitle = "+919876500111",
                        previewSummary = "Vaulted timed message",
                        createdAtMillis = nowMillis,
                        updatedAtMillis = nowMillis,
                    ),
                )
            // 8. Expired message in an untimed thread -> untouched
            val untimedId =
                seedSms(
                    providerId = 917L,
                    address = "+919800009999",
                    body = "Old untimed message",
                    ageDays = 40,
                    category = SmsCategory.PERSONAL,
                    isRead = true,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertFalse(report.skippedAllDisabled)
            assertEquals(1, report.movedToTrashCount)
            assertEquals(1, report.skippedStarredCount)
            assertEquals(1, report.skippedPinnedCount)
            assertEquals(1, report.skippedUnreadCount)

            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(expiredTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(freshTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(starredTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(pinnedTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(unreadTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(zeroTsTimedId)!!.storageState)
            assertEquals(MessageStorageState.VAULT_OWNED, db.vaultTrashDao().getMessageMetaById(vaultedTimedId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(untimedId)!!.storageState)

            // Once all per-thread timers are removed and global buckets are Off, cleanup skips cleanly
            db.threadAutoDeleteDao().deleteByThreadKeys(listOf("thread:910", "sender:+919876500111"))
            val afterDisableReport = buildCoordinator(roleHeld = { true }).runCleanup()
            assertTrue(afterDisableReport.skippedAllDisabled)
        }

    @Test
    fun `shortest active window wins between global category retention and per-thread auto-delete timer`() =
        runTest {
            // Global: Promotions = 30d, OTP = 1d
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_30)
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)

            // Per-thread timer = 7d on both threads
            db.threadAutoDeleteDao().upsert(
                ThreadAutoDeleteEntity(
                    threadKey = "thread:920",
                    retentionDays = 7,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
            db.threadAutoDeleteDao().upsert(
                ThreadAutoDeleteEntity(
                    threadKey = "thread:921",
                    retentionDays = 7,
                    updatedAtEpochMillis = nowMillis,
                ),
            )

            // Case A: Promo message is 10d old -> thread 7d < global 30d, so thread 7d wins -> TRASH_OWNED
            val promoThreadShorterId =
                seedSms(
                    providerId = 920L,
                    address = "VM-DEAL-P",
                    body = "Special promo offer",
                    ageDays = 10,
                    category = SmsCategory.PROMOTIONS,
                )
            // Case B: OTP message is 3d old -> global 1d < thread 7d, so global 1d wins -> TRASH_OWNED
            val otpGlobalShorterId =
                seedSms(
                    providerId = 921L,
                    address = "AD-BANK-T",
                    body = "884422 is your login OTP",
                    ageDays = 3,
                    labelsCsv = MessageLabel.OTP.name,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(promoThreadShorterId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(otpGlobalShorterId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `batches full-body keyword rescue lookups once per page across SMS and MMS messages`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-tax-batch",
                    keyword = "tax-receipt",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 5,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            val longPrefix = "Seasonal update from your merchant partner with account details and loyalty summary. ".repeat(2)
            val rescuedSms1 =
                seedSms(
                    providerId = 1001L,
                    address = "VM-MERCH-P",
                    body = "${longPrefix}Official tax-receipt enclosed.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                )
            val rescuedSms2 =
                seedSms(
                    providerId = 1002L,
                    address = "+919800001002",
                    body = "${longPrefix}Your tax-receipt is ready.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )
            val unrescuedSms =
                seedSms(
                    providerId = 1003L,
                    address = "VM-MERCH-P",
                    body = "${longPrefix}Weekend discount offer.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                )
            val rescuedMmsTextPart =
                seedMms(
                    providerId = 2001L,
                    address = "VM-MERCH-P",
                    previewSummary = "MMS preview",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    subject = "Monthly newsletter",
                    parts =
                        listOf(
                            ProviderMmsPartDescriptor(
                                partId = 1L,
                                seqOrder = 0,
                                seq = 0,
                                contentType = "text/plain; charset=utf-8",
                                textContent = "${longPrefix}Attached tax-receipt for filing.",
                            ),
                        ),
                )
            val rescuedMmsSubjectFallback =
                seedMms(
                    providerId = 2002L,
                    address = "VM-MERCH-P",
                    previewSummary = "MMS preview",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    subject = "Annual tax-receipt summary",
                    parts =
                        listOf(
                            ProviderMmsPartDescriptor(
                                partId = 2L,
                                seqOrder = 0,
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "   ",
                            ),
                        ),
                )
            val unrescuedMms =
                seedMms(
                    providerId = 2003L,
                    address = "VM-MERCH-P",
                    previewSummary = "Weekend sale flyer",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    subject = "Weekend sale flyer",
                    parts =
                        listOf(
                            ProviderMmsPartDescriptor(
                                partId = 3L,
                                seqOrder = 0,
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Weekend sale flyer",
                            ),
                        ),
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(0, provider.readSmsEnvelopeCalls.get())
            assertEquals(0, provider.readMmsRecordCalls.get())
            // First batch is the page-level full-body keyword rescue lookup; second batch is VaultTrashStateMachine.moveToTrash.
            assertEquals(
                listOf(listOf(1001L, 1002L, 1003L), listOf(1003L)),
                provider.readSmsEnvelopesByIdsBatches,
            )
            assertEquals(
                listOf(listOf(2001L, 2002L, 2003L), listOf(2003L)),
                provider.readMmsRecordsByIdsBatches,
            )

            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedSms1)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedSms2)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unrescuedSms)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(rescuedMmsTextPart)!!.storageState)
            assertEquals(
                MessageStorageState.PROVIDER_BACKED,
                db.vaultTrashDao().getMessageMetaById(rescuedMmsSubjectFallback)!!.storageState,
            )
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(unrescuedMms)!!.storageState)
        }

    @Test
    fun `skips batched keyword rescue provider lookups when ROLE_SMS is lost mid-run`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-role-lost",
                    keyword = "tax-receipt",
                    targetCategory = SmsCategory.TRANSACTIONS.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 5,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            val smsId =
                seedSms(
                    providerId = 1101L,
                    address = "VM-MERCH-P",
                    body = "Full body with tax-receipt",
                    previewSummary = "Truncated preview",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                )
            val mmsId =
                seedMms(
                    providerId = 2101L,
                    address = "VM-MERCH-P",
                    previewSummary = "Truncated MMS",
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    subject = "tax-receipt",
                )

            val roleChecks = AtomicInteger(0)
            val report =
                buildCoordinator(roleHeld = { roleChecks.incrementAndGet() == 1 }).runCleanup()

            assertFalse(report.skippedNoRole)
            assertEquals(0, report.movedToTrashCount)
            assertFalse(provider.anyCallMade.get())
            assertEquals(0, provider.readSmsEnvelopesByIdsCalls.get())
            assertEquals(0, provider.readMmsRecordsByIdsCalls.get())
            assertEquals(0, provider.readSmsEnvelopeCalls.get())
            assertEquals(0, provider.readMmsRecordCalls.get())
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(smsId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(mmsId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `preserves protected anchors under SIMILAR_MESSAGES and ALL_NON_OTP scoped rules targeting PROMOTIONS or SPAM`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            val promoSender = TraiHeaderParser.parse("AX-HDFCBK-S").normalizedSender
            val spamSender = TraiHeaderParser.parse("VM-ICICIB-S").normalizedSender
            db.scopedMoveRuleDao().upsertRules(
                listOf(
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-similar-promo",
                            normalizedSender = promoSender,
                            displaySender = "AX-HDFCBK-S",
                            scope = RuleScope.SIMILAR_MESSAGES,
                            targetCategory = SmsCategory.PROMOTIONS,
                            normalizedTemplateHash = "tpl-debit",
                            intentLabels = setOf(MessageLabel.DEBIT),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-all-promo",
                            normalizedSender = promoSender,
                            displaySender = "AX-HDFCBK-S",
                            scope = RuleScope.ALL_NON_OTP,
                            targetCategory = SmsCategory.PROMOTIONS,
                            normalizedTemplateHash = "",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-similar-spam",
                            normalizedSender = spamSender,
                            displaySender = "VM-ICICIB-S",
                            scope = RuleScope.SIMILAR_MESSAGES,
                            targetCategory = SmsCategory.SPAM,
                            normalizedTemplateHash = "tpl-security",
                            intentLabels = setOf(MessageLabel.SECURITY_ALERT),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                    ScopedMoveRuleEntity.fromModel(
                        ScopedMoveRule(
                            ruleId = "rule-all-spam",
                            normalizedSender = spamSender,
                            displaySender = "VM-ICICIB-S",
                            scope = RuleScope.ALL_NON_OTP,
                            targetCategory = SmsCategory.SPAM,
                            normalizedTemplateHash = "",
                            intentLabels = emptySet(),
                            createdAtEpochMs = nowMillis,
                            updatedAtEpochMs = nowMillis,
                        ),
                    ),
                ),
            )

            // Protected under SIMILAR_MESSAGES -> PROMOTIONS
            val similarDebitId =
                seedSms(
                    providerId = 1201L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 1500 debited from A/c XX1234",
                    ageDays = 14,
                    labelsCsv = MessageLabel.DEBIT.name,
                    normalizedTemplateHash = "tpl-debit",
                )
            // Protected under ALL_NON_OTP -> PROMOTIONS via passbookEligible, .safety_guard, and exempt labels
            val passbookId =
                seedSms(
                    providerId = 1202L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 4200 credited to A/c XX1234",
                    ageDays = 14,
                    passbookEligible = true,
                )
            val safetyGuardId =
                seedSms(
                    providerId = 1203L,
                    address = "AX-HDFCBK-S",
                    body = "Account alert kept by safety guard",
                    ageDays = 14,
                    winningRuleId = "anchor.debit.safety_guard",
                )
            val balanceId =
                seedSms(
                    providerId = 1204L,
                    address = "AX-HDFCBK-S",
                    body = "Available balance is Rs 12,500",
                    ageDays = 14,
                    labelsCsv = MessageLabel.BALANCE_UPDATE.name,
                )
            val mandateId =
                seedSms(
                    providerId = 1205L,
                    address = "AX-HDFCBK-S",
                    body = "AutoPay mandate registered for Rs 999",
                    ageDays = 14,
                    labelsCsv = MessageLabel.MANDATE.name,
                )
            // Protected under SIMILAR_MESSAGES and ALL_NON_OTP -> SPAM
            val similarSecurityId =
                seedSms(
                    providerId = 1206L,
                    address = "VM-ICICIB-S",
                    body = "Security alert: New device login detected",
                    ageDays = 14,
                    labelsCsv = MessageLabel.SECURITY_ALERT.name,
                    normalizedTemplateHash = "tpl-security",
                )
            val travelId =
                seedSms(
                    providerId = 1207L,
                    address = "VM-ICICIB-S",
                    body = "Flight PNR confirmed",
                    ageDays = 14,
                    labelsCsv = MessageLabel.TRAVEL.name,
                )
            val deliveryId =
                seedSms(
                    providerId = 1208L,
                    address = "VM-ICICIB-S",
                    body = "Card parcel out for delivery",
                    ageDays = 14,
                    labelsCsv = MessageLabel.DELIVERY.name,
                )
            // Non-protected messages from the same senders -> still move to TRASH_OWNED
            val nonProtectedPromoId =
                seedSms(
                    providerId = 1209L,
                    address = "AX-HDFCBK-S",
                    body = "Upgrade your credit card for festive rewards",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.OFFER.name,
                )
            val nonProtectedSpamId =
                seedSms(
                    providerId = 1210L,
                    address = "VM-ICICIB-S",
                    body = "Instant pre-approved personal loan offer",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.MARKETING.name,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(similarDebitId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(passbookId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(safetyGuardId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(balanceId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(mandateId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(similarSecurityId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(travelId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(deliveryId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(nonProtectedPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(nonProtectedSpamId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `preserves protected anchors under preview and full-body keyword rules targeting PROMOTIONS or SPAM`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            db.keywordSortingRuleDao().upsertAll(
                listOf(
                    KeywordSortingRuleEntity(
                        ruleId = "kw-offer-promo",
                        keyword = "cashback",
                        targetCategory = SmsCategory.PROMOTIONS.name,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = true,
                        priority = 10,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                    KeywordSortingRuleEntity(
                        ruleId = "kw-urgent-spam",
                        keyword = "jackpot",
                        targetCategory = SmsCategory.SPAM.name,
                        matchMode = KeywordMatchMode.CONTAINS.name,
                        isEnabled = true,
                        priority = 10,
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )

            // Preview keyword matches on protected messages -> spared
            val previewProtectedPromoId =
                seedSms(
                    providerId = 1221L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 750 refunded with cashback credit to A/c XX4829",
                    ageDays = 14,
                    labelsCsv = MessageLabel.REFUND.name,
                )
            val previewProtectedSpamId =
                seedSms(
                    providerId = 1222L,
                    address = "AX-HDFCBK-S",
                    body = "Security alert: jackpot scam link blocked on your account",
                    ageDays = 14,
                    winningRuleId = "anchor.security.safety_guard",
                )
            // Full-body keyword matches in resolveUnrescuedCandidates on protected messages with stale PROMOTIONS/SPAM audit
            val longPrefix = "Important banking notification with truncated preview text before the matching token. ".repeat(2)
            val fullBodyProtectedPromoId =
                seedSms(
                    providerId = 1223L,
                    address = "AX-HDFCBK-S",
                    body = "${longPrefix}Rs 2000 credited with cashback adjustment.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.PROMOTIONS,
                    labelsCsv = MessageLabel.CREDIT.name,
                )
            val fullBodyProtectedSpamId =
                seedSms(
                    providerId = 1224L,
                    address = "AX-HDFCBK-S",
                    body = "${longPrefix}Suspicious jackpot transaction blocked.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                    passbookEligible = true,
                )
            // Non-protected messages matching the same keywords -> move to TRASH_OWNED
            val nonProtectedPreviewPromoId =
                seedSms(
                    providerId = 1225L,
                    address = "AX-SHOP-S",
                    body = "Earn 20% cashback on weekend shopping",
                    ageDays = 14,
                    category = SmsCategory.GENERAL,
                )
            val nonProtectedFullBodySpamId =
                seedSms(
                    providerId = 1226L,
                    address = "AX-SHOP-S",
                    body = "${longPrefix}Claim your jackpot reward today.",
                    previewSummary = longPrefix.take(120),
                    ageDays = 14,
                    category = SmsCategory.SPAM,
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(previewProtectedPromoId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(previewProtectedSpamId)!!.storageState)
            assertEquals(
                MessageStorageState.PROVIDER_BACKED,
                db.vaultTrashDao().getMessageMetaById(fullBodyProtectedPromoId)!!.storageState,
            )
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(fullBodyProtectedSpamId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(nonProtectedPreviewPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(nonProtectedFullBodySpamId)!!.storageState)
        }

    @Test
    fun `honors explicit SingleMessageOverride to PROMOTIONS or SPAM even on protected messages`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            val protectedToPromoId =
                seedSms(
                    providerId = 1231L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 500 debited from A/c XX4829",
                    ageDays = 14,
                    labelsCsv = MessageLabel.DEBIT.name,
                    passbookEligible = true,
                )
            val protectedToSpamId =
                seedSms(
                    providerId = 1232L,
                    address = "AX-HDFCBK-S",
                    body = "Security alert: Unusual login attempt",
                    ageDays = 14,
                    labelsCsv = MessageLabel.SECURITY_ALERT.name,
                    winningRuleId = "anchor.security.safety_guard",
                )
            db.singleMessageOverrideDao().upsertOverrides(
                listOf(
                    SingleMessageOverrideEntity("sms:1231", SmsCategory.PROMOTIONS.name, null, nowMillis),
                    SingleMessageOverrideEntity("sms:1232", SmsCategory.SPAM.name, null, nowMillis),
                ),
            )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(protectedToPromoId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(protectedToSpamId)!!.storageState)
        }

    @Test
    fun `standalone OTP resists keyword demotion into PROMOTIONS while still obeying OTP retention window`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            // OTP retention starts OFF; Promotions retention is 7d
            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-otp-offer",
                    keyword = "offer",
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 10,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            val standaloneOtpId =
                seedSms(
                    providerId = 1241L,
                    address = "AD-HDFCBK-T",
                    body = "482915 is your OTP to verify your offer redemption",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.OTP.name,
                )

            // Phase 1: Promotions retention enabled, OTP retention OFF -> OTP must NOT be demoted or trashed
            val firstReport = buildCoordinator(roleHeld = { true }).runCleanup()
            assertEquals(0, firstReport.movedToTrashCount)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(standaloneOtpId)!!.storageState)

            // Phase 2: Enable OTP retention (1 day) -> standalone OTP now expires under OTP window
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            val secondReport = buildCoordinator(roleHeld = { true }).runCleanup()
            assertEquals(1, secondReport.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(standaloneOtpId)!!.storageState)
        }

    @Test
    @Suppress("LongMethod")
    fun `applies TraiSuffix P promotional cap so promotional senders do not trigger protected-anchor exemptions`() =
        runTest {
            retentionStore.setPromotionsRetention(FolderRetentionWindow.DAYS_7)
            retentionStore.setSpamRetention(FolderRetentionWindow.DAYS_7)

            val promoDltSender = TraiHeaderParser.parse("VM-BANKPR-P").normalizedSender
            db.scopedMoveRuleDao().upsertRule(
                ScopedMoveRuleEntity.fromModel(
                    ScopedMoveRule(
                        ruleId = "rule-p-all-promo",
                        normalizedSender = promoDltSender,
                        displaySender = "VM-BANKPR-P",
                        scope = RuleScope.ALL_NON_OTP,
                        targetCategory = SmsCategory.PROMOTIONS,
                        normalizedTemplateHash = "",
                        intentLabels = emptySet(),
                        createdAtEpochMs = nowMillis,
                        updatedAtEpochMs = nowMillis,
                    ),
                ),
            )
            db.keywordSortingRuleDao().upsert(
                KeywordSortingRuleEntity(
                    ruleId = "kw-p-spam",
                    keyword = "bonus",
                    targetCategory = SmsCategory.SPAM.name,
                    matchMode = KeywordMatchMode.CONTAINS.name,
                    isEnabled = true,
                    priority = 10,
                    createdAtEpochMs = nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )

            // -P sender with DEBIT label and passbookEligible=true -> promotional cap disables protected-anchor exemption
            val promoDltDebitId =
                seedSms(
                    providerId = 1251L,
                    address = "VM-BANKPR-P",
                    body = "Rs 500 debited promo spoof",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.DEBIT.name,
                    passbookEligible = true,
                    traiSuffix = "P",
                )
            // 140xxxx telemarketing sender (TraiSuffix.P) with .safety_guard and keyword match -> moves to TRASH_OWNED
            val promo140KeywordId =
                seedSms(
                    providerId = 1252L,
                    address = "1409876543",
                    body = "Claim your instant bonus reward now",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    winningRuleId = "anchor.credit.safety_guard",
                    traiSuffix = "P",
                )
            // Non-P transactional sender (-S) with same keyword and DEBIT label -> protected and spared
            val legitBankDebitId =
                seedSms(
                    providerId = 1253L,
                    address = "AX-HDFCBK-S",
                    body = "Rs 500 bonus credit posted to A/c XX4829",
                    ageDays = 14,
                    category = SmsCategory.TRANSACTIONS,
                    labelsCsv = MessageLabel.CREDIT.name,
                    traiSuffix = "S",
                )

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(2, report.movedToTrashCount)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(promoDltDebitId)!!.storageState)
            assertEquals(MessageStorageState.TRASH_OWNED, db.vaultTrashDao().getMessageMetaById(promo140KeywordId)!!.storageState)
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(legitBankDebitId)!!.storageState)
        }

    @Test
    fun `waveN1066 explain query plan for timestamp-bounded retention query uses composite index with no temp B-tree`() {
        val sql =
            BoundedMessageQueryDao.GET_PROVIDER_BACKED_PAGE_UP_TO_TIMESTAMP_SQL
                .replace(Regex(":[a-zA-Z0-9_]+"), "?")
        val args = arrayOf<Any?>(nowMillis - RetentionPolicy.MILLIS_PER_DAY, 0L, 0L, 0L, 250)
        val plan =
            buildString {
                db.openHelper.readableDatabase
                    .query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN $sql", args))
                    .use { cursor ->
                        while (cursor.moveToNext()) {
                            appendLine((0 until cursor.columnCount).joinToString(" | ") { cursor.getString(it).orEmpty() })
                        }
                    }
            }
        assertTrue(
            "Expected SEARCH message_meta USING INDEX index_message_meta_storage_state_timestamp_millis, got:\n$plan",
            plan.contains("index_message_meta_storage_state_timestamp_millis", ignoreCase = true) &&
                plan.contains("SEARCH", ignoreCase = true),
        )
        assertFalse(
            "Expected no USE TEMP B-TREE in retention keyset query plan, got:\n$plan",
            plan.contains("USE TEMP B-TREE", ignoreCase = true),
        )
    }

    @Test
    fun `waveN1066 equal-timestamp rows spanning 250-row page boundary are all processed without skips or duplicates`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            val totalRows = 300
            val insertedIds = ArrayList<Long>(totalRows)

            for (i in 1..totalRows) {
                insertedIds +=
                    seedSms(
                        providerId = 20_000L + i,
                        address = "AD-HDFCBK-S",
                        body = "Your OTP is ${100_000 + i}",
                        ageDays = 5,
                        category = SmsCategory.PERSONAL,
                        labelsCsv = MessageLabel.OTP.name,
                    )
            }

            val report = buildCoordinator(roleHeld = { true }).runCleanup()

            assertEquals(totalRows, report.scannedCount)
            assertEquals(totalRows, report.movedToTrashCount)
            assertTrue(
                insertedIds.all { id ->
                    db.vaultTrashDao().getMessageMetaById(id)?.storageState == MessageStorageState.TRASH_OWNED
                },
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `waveN1066 skips unexpired and non-positive timestamps and avoids audit or override queries for protected-only pages`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)

            // Unexpired rows + zero/negative timestamp rows must never be scanned or trigger audit/override lookups.
            for (i in 1..20) {
                seedSms(
                    providerId = 30_000L + i,
                    address = "AD-HDFCBK-S",
                    body = "Fresh OTP $i",
                    ageDays = 0,
                    labelsCsv = MessageLabel.OTP.name,
                )
            }
            for (i in 1..5) {
                seedSms(
                    providerId = 30_100L + i,
                    address = "AD-HDFCBK-S",
                    body = "Zero ts OTP $i",
                    ageDays = null,
                    labelsCsv = MessageLabel.OTP.name,
                )
            }
            val negativeTsMetaId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 30_200L,
                        address = "AD-HDFCBK-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 30_200L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = -500L,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-S",
                        previewSummary = "Negative ts OTP",
                        createdAtMillis = nowMillis,
                        updatedAtMillis = nowMillis,
                    ),
                )

            val countingAuditDao = CountingClassificationAuditDao(db.classificationAuditDao())
            val countingOverrideDao = CountingSingleMessageOverrideDao(db.singleMessageOverrideDao())
            val coordinator =
                RetentionCleanupCoordinator(
                    isSmsRoleHeld = { true },
                    retentionPreferencesStore = retentionStore,
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    classificationAuditDao = countingAuditDao,
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
                    vaultTrashStateMachine = stateMachine,
                    singleMessageOverrideDao = countingOverrideDao,
                    trustedSenderDao = db.trustedSenderDao(),
                    scopedMoveRuleDao = db.scopedMoveRuleDao(),
                    keywordSortingRuleDao = db.keywordSortingRuleDao(),
                    telephonyProviderGateway = provider,
                    pinnedMessageDao = db.pinnedMessageDao(),
                    threadAutoDeleteDao = db.threadAutoDeleteDao(),
                    clockMillis = { nowMillis },
                )

            val unexpiredReport = coordinator.runCleanup()
            assertEquals(0, unexpiredReport.scannedCount)
            assertEquals(0, unexpiredReport.movedToTrashCount)
            assertEquals(0, countingAuditDao.batchLookupCalls.get())
            assertEquals(0, countingOverrideDao.batchLookupCalls.get())
            assertEquals(MessageStorageState.PROVIDER_BACKED, db.vaultTrashDao().getMessageMetaById(negativeTsMetaId)!!.storageState)

            // Seed expired rows that are ALL starred or pinned: pre-filtering must avoid audit/override queries.
            seedSms(
                providerId = 30_301L,
                address = "AD-HDFCBK-S",
                body = "Starred expired OTP",
                ageDays = 5,
                labelsCsv = MessageLabel.OTP.name,
            )
            seedSms(
                providerId = 30_302L,
                address = "AD-HDFCBK-S",
                body = "Pinned expired OTP",
                ageDays = 5,
                labelsCsv = MessageLabel.OTP.name,
            )
            db.starredMessageDao().star(StarredMessageEntity("sms:30301", nowMillis))
            db.pinnedMessageDao().pinMessages(
                listOf(PinnedMessageEntity(30_302L, "sms:30302", "Pinned expired OTP", nowMillis, nowMillis)),
            )

            val protectedReport = coordinator.runCleanup()
            assertEquals(2, protectedReport.scannedCount)
            assertEquals(1, protectedReport.skippedStarredCount)
            assertEquals(1, protectedReport.skippedPinnedCount)
            assertEquals(0, protectedReport.movedToTrashCount)
            assertEquals(0, countingAuditDao.batchLookupCalls.get())
            assertEquals(0, countingOverrideDao.batchLookupCalls.get())
        }

    @Test
    @Suppress("LongMethod")
    fun `waveN1066 benchmark 10000-message corpus with 95 percent unexpired achieves at least 80 percent scan reduction`() =
        runTest {
            retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1)
            val totalMessages = 10_000
            val expiredCount = 500
            val unexpiredCount = totalMessages - expiredCount
            val expiredBaseTs = nowMillis - 5L * RetentionPolicy.MILLIS_PER_DAY
            val freshBaseTs = nowMillis - 60_000L

            for (i in 1..expiredCount) {
                val providerId = 40_000L + i
                val ts = expiredBaseTs + i
                provider.smsRows[providerId] =
                    SmsEnvelope(
                        originalProviderId = providerId,
                        originalThreadId = 40_000L + i,
                        address = "AD-HDFCBK-S",
                        body = "Expired OTP $i",
                        dateMillis = ts,
                        dateSentMillis = ts,
                        smsType = 1,
                        read = true,
                        seen = true,
                        status = -1,
                        locked = false,
                        subId = 1,
                        serviceCenter = null,
                    )
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 40_000L + i,
                        address = "AD-HDFCBK-S",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = providerId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = ts,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-S",
                        previewSummary = "Expired OTP $i",
                        createdAtMillis = ts,
                        updatedAtMillis = ts,
                    ),
                )
            }
            val expiredAudits =
                (1..expiredCount).map { i ->
                    val providerId = 40_000L + i
                    ClassificationAuditEntity(
                        messageId = "sms:$providerId",
                        category = SmsCategory.PERSONAL.name,
                        customFolderName = null,
                        labelsCsv = MessageLabel.OTP.name,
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
                    )
                }
            db.classificationAuditDao().upsertAll(expiredAudits)

            for (i in 1..unexpiredCount) {
                val providerId = 50_000L + i
                val ts = freshBaseTs + i
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 50_000L + i,
                        address = "+15550009999",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = providerId,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = ts,
                        isRead = true,
                        displayTitle = "+15550009999",
                        previewSummary = "Recent message $i",
                        createdAtMillis = ts,
                        updatedAtMillis = ts,
                    ),
                )
            }

            // Baseline full-scan measurement using legacy getProviderBackedPageById + per-page audit/override queries.
            val baselineStart = System.nanoTime()
            var baselineScanned = 0
            var baselineQueries = 0
            var lastId = 0L
            while (true) {
                val page = db.boundedMessageQueryDao().getProviderBackedPageById(lastId, 250)
                baselineQueries++
                if (page.isEmpty()) break
                baselineScanned += page.size
                val keys = page.map { "sms:${it.providerMessageId}" }
                db.classificationAuditDao().getByMessageIdsChunked(keys)
                db.singleMessageOverrideDao().getByMessageIdsChunked(keys)
                baselineQueries += 2
                lastId = page.last().messageMetaId
                if (page.size < 250) break
            }
            val baselineMs = (System.nanoTime() - baselineStart) / 1_000_000.0

            // Bounded retention cleanup measurement.
            val countingBoundedDao = CountingBoundedRetentionDao(db.boundedMessageQueryDao())
            val countingAuditDao = CountingClassificationAuditDao(db.classificationAuditDao())
            val countingOverrideDao = CountingSingleMessageOverrideDao(db.singleMessageOverrideDao())
            val coordinator =
                RetentionCleanupCoordinator(
                    isSmsRoleHeld = { true },
                    retentionPreferencesStore = retentionStore,
                    boundedMessageQueryDao = countingBoundedDao,
                    classificationAuditDao = countingAuditDao,
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()),
                    vaultTrashStateMachine = stateMachine,
                    singleMessageOverrideDao = countingOverrideDao,
                    trustedSenderDao = db.trustedSenderDao(),
                    scopedMoveRuleDao = db.scopedMoveRuleDao(),
                    keywordSortingRuleDao = db.keywordSortingRuleDao(),
                    telephonyProviderGateway = provider,
                    pinnedMessageDao = db.pinnedMessageDao(),
                    threadAutoDeleteDao = db.threadAutoDeleteDao(),
                    clockMillis = { nowMillis },
                )

            val boundedStart = System.nanoTime()
            val report = coordinator.runCleanup()
            val boundedMs = (System.nanoTime() - boundedStart) / 1_000_000.0
            val boundedQueries =
                countingBoundedDao.boundedPageCalls.get() +
                    countingAuditDao.batchLookupCalls.get() +
                    countingOverrideDao.batchLookupCalls.get()

            val scannedReductionPct = (1.0 - report.scannedCount.toDouble() / baselineScanned.toDouble()) * 100.0
            val queryReductionPct = (1.0 - boundedQueries.toDouble() / baselineQueries.toDouble()) * 100.0
            println(
                "WaveN1066 Retention Benchmark (10000 msgs, 95% unexpired): " +
                    "baseline=$baselineScanned rows / ${baselineQueries}q / ${"%.2f".format(baselineMs)}ms, " +
                    "bounded=${report.scannedCount} rows / ${boundedQueries}q / ${"%.2f".format(boundedMs)}ms " +
                    "(scanned reduction=${"%.1f".format(scannedReductionPct)}%, query reduction=${"%.1f".format(queryReductionPct)}%)",
            )

            assertEquals(expiredCount, report.scannedCount)
            assertEquals(expiredCount, report.movedToTrashCount)
            assertTrue("Expected >=80% scanned-row reduction, got $scannedReductionPct%", scannedReductionPct >= 80.0)
            assertTrue("Expected >=80% SQLite query reduction, got $queryReductionPct%", queryReductionPct >= 80.0)
        }

    private class CountingBoundedRetentionDao(
        private val delegate: BoundedMessageQueryDao,
    ) : BoundedMessageQueryDao by delegate {
        val boundedPageCalls = AtomicInteger(0)

        override suspend fun getProviderBackedPageUpToTimestamp(
            maxTimestampMillis: Long,
            cursorTimestampMillis: Long,
            cursorMessageMetaId: Long,
            limit: Int,
        ): List<MessageMetaEntity> {
            boundedPageCalls.incrementAndGet()
            return delegate.getProviderBackedPageUpToTimestamp(
                maxTimestampMillis = maxTimestampMillis,
                cursorTimestampMillis = cursorTimestampMillis,
                cursorMessageMetaId = cursorMessageMetaId,
                limit = limit,
            )
        }
    }

    private class CountingClassificationAuditDao(
        private val delegate: ClassificationAuditDao,
    ) : ClassificationAuditDao by delegate {
        val batchLookupCalls = AtomicInteger(0)

        override suspend fun getByMessageIds(messageIds: List<String>): List<ClassificationAuditEntity> {
            batchLookupCalls.incrementAndGet()
            return delegate.getByMessageIds(messageIds)
        }
    }

    private class CountingSingleMessageOverrideDao(
        private val delegate: SingleMessageOverrideDao,
    ) : SingleMessageOverrideDao by delegate {
        val batchLookupCalls = AtomicInteger(0)

        override suspend fun getByMessageIds(messageIds: List<String>): List<SingleMessageOverrideEntity> {
            batchLookupCalls.incrementAndGet()
            return delegate.getByMessageIds(messageIds)
        }
    }

    private class FakeProviderGateway : TelephonyProviderGateway {
        val smsRows = LinkedHashMap<Long, SmsEnvelope>()
        val mmsRows = LinkedHashMap<Long, ProviderMmsRecord>()
        val anyCallMade = AtomicBoolean(false)
        val readSmsEnvelopeCalls = AtomicInteger(0)
        val readMmsRecordCalls = AtomicInteger(0)
        val readSmsEnvelopesByIdsCalls = AtomicInteger(0)
        val readMmsRecordsByIdsCalls = AtomicInteger(0)
        val readSmsEnvelopesByIdsBatches = mutableListOf<List<Long>>()
        val readMmsRecordsByIdsBatches = mutableListOf<List<Long>>()

        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? {
            anyCallMade.set(true)
            readSmsEnvelopeCalls.incrementAndGet()
            return smsRows[providerSmsId]
        }

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? {
            anyCallMade.set(true)
            readMmsRecordCalls.incrementAndGet()
            return mmsRows[providerPduId]
        }

        override fun readSmsEnvelopesByIds(providerSmsIds: Collection<Long>): List<SmsEnvelope> {
            anyCallMade.set(true)
            readSmsEnvelopesByIdsCalls.incrementAndGet()
            val distinctIds = providerSmsIds.distinct()
            readSmsEnvelopesByIdsBatches += distinctIds
            return distinctIds.mapNotNull { smsRows[it] }
        }

        override fun readMmsRecordsByIds(providerPduIds: Collection<Long>): List<ProviderMmsRecord> {
            anyCallMade.set(true)
            readMmsRecordsByIdsCalls.incrementAndGet()
            val distinctIds = providerPduIds.distinct()
            readMmsRecordsByIdsBatches += distinctIds
            return distinctIds.mapNotNull { mmsRows[it] }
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
            return mmsRows.values.toList()
        }

        override fun deleteSms(providerSmsId: Long): Boolean {
            anyCallMade.set(true)
            return smsRows.remove(providerSmsId) != null
        }

        override fun deleteMms(providerPduId: Long): Boolean {
            anyCallMade.set(true)
            return mmsRows.remove(providerPduId) != null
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
        ): String =
            when (protocol) {
                MessageProtocol.SMS -> "content://sms/$providerId"
                MessageProtocol.MMS -> "content://mms/$providerId"
            }
    }
}
