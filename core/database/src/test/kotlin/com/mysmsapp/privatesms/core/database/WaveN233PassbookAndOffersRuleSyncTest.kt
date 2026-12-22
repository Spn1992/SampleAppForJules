package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@Suppress("LargeClass")
class WaveN233PassbookAndOffersRuleSyncTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var countingDao: CountingPassbookDao
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var repository: ScopedInboxRepository

    private val baseTime = 1_793_700_000_000L // Nov 2026
    private val hourMs = 60L * 60L * 1000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = CountingPassbookDao(db.passbookDao())
        passbookRepository = OfflinePassbookRepository(countingDao)
        repository =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepository,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `single-message move out of Transactions prunes txn, restores superseded AutoPay mandate, and deletes orphaned account`() =
        runTest {
            val mandateSms =
                IncomingSms(
                    messageId = "sms:mandate-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 04-Nov-2026 " +
                            "for Netflix AutoPay mandate. UMN: nf4821@hdfcbank.",
                    timestampEpochMs = baseTime,
                )
            val settledDebitSms =
                IncomingSms(
                    messageId = "sms:debit-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI. " +
                            "UPI Ref 634011229301. Avl Bal: INR 41,500.00.",
                    timestampEpochMs = baseTime + 24 * hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(mandateSms, settledDebitSms),
                nowEpochMs = baseTime + 24 * hourMs,
                persistDerivedLedger = true,
            )
            assertEquals(2, db.passbookDao().getTransactionsSnapshot().size)
            assertEquals(
                MandateLifecycleStatus.SUPERSEDED,
                db
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .first { it.sourceSmsId == mandateSms.messageId }
                    .mandateStatus,
            )
            assertEquals(
                ReminderLifecycleState.COMPLETED,
                db
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )

            // 1. Demote the settled debit -> immediately prunes debit and restores OPEN mandate + ACTIVE reminder
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = settledDebitSms,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 25 * hourMs,
            )

            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(SmsCategory.PROMOTIONS.name, db.passbookDao().getSmsById(settledDebitSms.messageId)?.category)
            val txnsAfterDebitDemotion = db.passbookDao().getTransactionsSnapshot()
            assertEquals(listOf(mandateSms.messageId), txnsAfterDebitDemotion.map { it.sourceSmsId })
            assertEquals(MandateLifecycleStatus.OPEN, txnsAfterDebitDemotion.single().mandateStatus)
            assertEquals(
                ReminderLifecycleState.ACTIVE,
                db
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )

            // 2. Demote the mandate too -> deletes remaining transaction, reminder, and orphaned account
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = mandateSms,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 26 * hourMs,
            )

            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.passbookDao().getRemindersSnapshot().isEmpty())
            assertTrue(db.passbookDao().getAccountsSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `single-message move into Transactions adds bank debit to Passbook while preserving TRAI -P cap and phishing guard`() =
        runTest {
            val validDebitSms =
                IncomingSms(
                    messageId = "sms:move-in-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 1,250.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                            "UPI Ref 634011229999. Avl Bal: INR 38,750.00.",
                    timestampEpochMs = baseTime,
                )
            // First move it out of Transactions so Passbook is empty
            repository.applyMoveDecision(
                anchorSms = validDebitSms,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + hourMs,
            )
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())

            // Move back into Transactions -> immediately adds transaction & account balance to Passbook
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = validDebitSms,
                targetCategory = SmsCategory.TRANSACTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 2 * hourMs,
            )
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(listOf(validDebitSms.messageId), db.passbookDao().getTransactionsSnapshot().map { it.sourceSmsId })
            assertEquals(
                3_875_000L,
                db
                    .passbookDao()
                    .getAccountsSnapshot()
                    .single()
                    .reportedBalancePaise,
            )

            // TRAI -P promotional header cannot enter Passbook even if moved to Transactions
            val promoCappedSms =
                IncomingSms(
                    messageId = "sms:trai-p-debit",
                    sender = "VM-HDFCBK-P",
                    body =
                        "INR 999.00 debited from HDFC Bank A/c XX4821 to PromoMerchant via UPI. " +
                            "UPI Ref 634011220001. Avl Bal: INR 37,751.00.",
                    timestampEpochMs = baseTime + 3 * hourMs,
                )
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = promoCappedSms,
                targetCategory = SmsCategory.TRANSACTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 3 * hourMs,
            )
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(listOf(validDebitSms.messageId), db.passbookDao().getTransactionsSnapshot().map { it.sourceSmsId })

            // Phishing-flagged debit cannot enter Passbook even if moved to Transactions
            val phishingDebitSms =
                IncomingSms(
                    messageId = "sms:phish-debit",
                    sender = "+919876543210",
                    body =
                        "INR 4,999.00 debited from HDFC Bank A/c XX4821 via UPI Ref 634011223344. " +
                            "Your bank account will be blocked today. Update KYC immediately at http://bit.ly/hdfc-kyc-fix",
                    timestampEpochMs = baseTime + 4 * hourMs,
                )
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = phishingDebitSms,
                targetCategory = SmsCategory.TRANSACTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 4 * hourMs,
            )
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(listOf(validDebitSms.messageId), db.passbookDao().getTransactionsSnapshot().map { it.sourceSmsId })
        }

    @Test
    @Suppress("LongMethod")
    fun `moving offer SMS via single-message move, scoped rule, and deleteScopedRule syncs extracted_offers`() =
        runTest {
            val offerSms1 =
                IncomingSms(
                    messageId = "sms:offer-1",
                    sender = "VM-SWIGGY-S",
                    body = "Flat Rs.150 off on Swiggy orders above Rs.399. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = baseTime,
                )
            val offerSms2 =
                IncomingSms(
                    messageId = "sms:offer-2",
                    sender = "VM-SWIGGY-S",
                    body = "Flat Rs.200 off on Swiggy orders above Rs.499. Use code SWIGGY200. Valid till tonight!",
                    timestampEpochMs = baseTime + hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(offerSms1, offerSms2),
                nowEpochMs = baseTime + hourMs,
            )
            assertEquals(
                setOf("sms:offer-1", "sms:offer-2"),
                db
                    .extractedOfferDao()
                    .getAllOffersSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )

            // 1. Move sms:offer-1 to SPAM -> removes its offer immediately, leaves sms:offer-2 intact
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = offerSms1,
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 2 * hourMs,
            )
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(listOf("sms:offer-2"), db.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })

            // 2. Move sms:offer-1 back to PROMOTIONS -> restores offer immediately
            repository.applyMoveDecision(
                anchorSms = offerSms1,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 3 * hourMs,
            )
            assertEquals(
                setOf("sms:offer-1", "sms:offer-2"),
                db
                    .extractedOfferDao()
                    .getAllOffersSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )

            // 3. Scoped ALL_NON_OTP move to SPAM prunes both offers in one pass
            val rule =
                repository.applyMoveDecision(
                    anchorSms = offerSms1,
                    targetCategory = SmsCategory.SPAM,
                    scope = RuleScope.ALL_NON_OTP,
                    nowEpochMs = baseTime + 4 * hourMs,
                )
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())

            // 4. Deleting the scoped rule restores both offers via rematerialization
            repository.deleteScopedRule(rule!!.ruleId, nowEpochMs = baseTime + 5 * hourMs)
            assertEquals(
                setOf("sms:offer-1", "sms:offer-2"),
                db
                    .extractedOfferDao()
                    .getAllOffersSnapshot()
                    .map { it.sourceSmsId }
                    .toSet(),
            )
        }

    @Test
    fun `persistNotSpamMessageRescues syncs sms_message_meta, extracted_offers, and removes stale Passbook rows`() =
        runTest {
            val debitSms =
                IncomingSms(
                    messageId = "sms:rescue-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 600.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                            "UPI Ref 634011229777. Avl Bal: INR 35,000.00.",
                    timestampEpochMs = baseTime,
                )
            val evaluated =
                repository
                    .evaluateAndPersistBatch(
                        messages = listOf(debitSms),
                        nowEpochMs = baseTime,
                        persistDerivedLedger = true,
                    ).single()
            assertEquals(1, db.passbookDao().getTransactionsSnapshot().size)

            repository.persistNotSpamMessageRescues(
                rescuedMessages = listOf(evaluated),
                nowEpochMs = baseTime + hourMs,
            )

            assertEquals(SmsCategory.PERSONAL.name, db.passbookDao().getSmsById(debitSms.messageId)?.category)
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.passbookDao().getAccountsSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `custom folder deletion restores Passbook and Offers while folder rename triggers zero Passbook rebuilds`() =
        runTest {
            val debitSms =
                IncomingSms(
                    messageId = "sms:folder-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 800.00 debited from HDFC Bank A/c XX4821 to Amazon via UPI. " +
                            "UPI Ref 634011229555. Avl Bal: INR 40,200.00.",
                    timestampEpochMs = baseTime,
                )
            val offerSms =
                IncomingSms(
                    messageId = "sms:folder-offer",
                    sender = "VM-MYNTRA-S",
                    body = "20% off up to Rs.400 on Myntra. Apply code MYNTRA20. Valid till 22 Dec.",
                    timestampEpochMs = baseTime + hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(debitSms, offerSms),
                nowEpochMs = baseTime + hourMs,
                persistDerivedLedger = true,
            )
            val folder =
                CustomFolderEntity(
                    folderId = "folder-1",
                    displayName = "Hold",
                    normalizedName = "hold",
                    createdAtEpochMillis = baseTime,
                    updatedAtEpochMillis = baseTime,
                )
            db.customFolderDao().upsertFolder(folder)

            // Move debit into custom folder (PERSONAL) -> removes from Passbook
            repository.applyMoveDecision(
                anchorSms = debitSms,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = folder.displayName,
                nowEpochMs = baseTime + 2 * hourMs,
            )
            // Move offer into custom folder (SPAM) -> removes from extracted_offers
            repository.applyMoveDecision(
                anchorSms = offerSms,
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = folder.displayName,
                nowEpochMs = baseTime + 2 * hourMs,
            )
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())

            // Rename custom folder -> Passbook eligibility does not change -> zero Passbook rebuilds
            countingDao.reset()
            val renamed =
                repository.renameCustomFolderAndRules(
                    folder = folder,
                    newDisplayName = "ArchiveHold",
                    nowEpochMs = baseTime + 3 * hourMs,
                )
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())

            // Delete custom folder -> reverts both overrides and restores Passbook transaction + offer
            countingDao.reset()
            repository.deleteCustomFolderAndRules(
                folderId = renamed.folderId,
                folderDisplayName = renamed.displayName,
                nowEpochMs = baseTime + 4 * hourMs,
            )
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(listOf(debitSms.messageId), db.passbookDao().getTransactionsSnapshot().map { it.sourceSmsId })
            assertEquals(listOf(offerSms.messageId), db.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })
        }

    @Test
    @Suppress("LongMethod")
    fun `multi-page keyword rematerialization batches Passbook rebuild to at most once and zero when eligibility unchanged`() =
        runTest {
            // Seed >200 messages (250 rows across 2 pages of 200) matching keyword "superdeal"
            val messages =
                (1..250).map { idx ->
                    val id = "sms:kw-${idx.toString().padStart(4, '0')}"
                    if (idx == 1) {
                        IncomingSms(
                            messageId = id,
                            sender = "VM-SWIGGY-S",
                            body = "superdeal Flat Rs.150 off on Swiggy. Use code SWIGGY150. Valid till tonight!",
                            timestampEpochMs = baseTime + idx * 1_000L,
                        )
                    } else {
                        IncomingSms(
                            messageId = id,
                            sender = "VM-NEWS-S",
                            body = "Weekly superdeal digest number $idx for your account.",
                            timestampEpochMs = baseTime + idx * 1_000L,
                        )
                    }
                }
            repository.evaluateAndPersistBatch(
                messages = messages,
                nowEpochMs = baseTime + 300_000L,
                persistDerivedLedger = true,
            )
            assertEquals(listOf("sms:kw-0001"), db.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })

            // 1. Add keyword rule moving "superdeal" to SPAM -> no Passbook eligibility change -> 0 Passbook rebuilds, offer pruned
            val kwRule =
                KeywordSortingRuleEntity(
                    ruleId = "kw-rule-1",
                    keyword = "superdeal",
                    matchMode = "CONTAINS",
                    targetCategory = SmsCategory.SPAM.name,
                    customFolderName = null,
                    priority = 10,
                    isEnabled = true,
                    createdAtEpochMs = baseTime + 400_000L,
                    updatedAtEpochMs = baseTime + 400_000L,
                )
            db.keywordSortingRuleDao().upsert(kwRule)
            countingDao.reset()
            val updatedCount =
                repository.rematerializeEffectiveCategories(
                    targetKeywordSpecs =
                        listOf(
                            KeywordRematerializationSpec(
                                ruleId = kwRule.ruleId,
                                keyword = kwRule.keyword,
                                matchMode = KeywordRematerializationMatchMode.CONTAINS,
                            ),
                        ),
                    nowEpochMs = baseTime + 400_000L,
                )
            assertEquals(250, updatedCount)
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().isEmpty())

            // 2. Seed two bank debits on different pages (>200 rows apart) and demote via broad rematerialization -> 1 rebuild total
            val firstDebit =
                IncomingSms(
                    messageId = "sms:aa-page1-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 300.00 debited from HDFC Bank A/c XX4821 to Uber via UPI. " +
                            "UPI Ref 634011220101. Avl Bal: INR 50,000.00.",
                    timestampEpochMs = baseTime + 500_000L,
                )
            val secondDebit =
                IncomingSms(
                    messageId = "sms:zz-page2-debit",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 400.00 debited from HDFC Bank A/c XX4821 to Ola via UPI. " +
                            "UPI Ref 634011220102. Avl Bal: INR 49,600.00.",
                    timestampEpochMs = baseTime + 600_000L,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(firstDebit, secondDebit),
                nowEpochMs = baseTime + 600_000L,
                persistDerivedLedger = true,
            )
            assertEquals(2, db.passbookDao().getTransactionsSnapshot().size)

            // Persist single-message overrides directly and run broad multi-page rematerialization
            db.singleMessageOverrideDao().upsertOverrides(
                listOf(
                    SingleMessageOverrideEntity(firstDebit.messageId, SmsCategory.PERSONAL.name, null, baseTime + 700_000L),
                    SingleMessageOverrideEntity(secondDebit.messageId, SmsCategory.PERSONAL.name, null, baseTime + 700_000L),
                ),
            )
            countingDao.reset()
            repository.rematerializeEffectiveCategories(nowEpochMs = baseTime + 700_000L)
            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(db.passbookDao().getAccountsSnapshot().isEmpty())
        }

    @Test
    fun `synthetic thread_anchor and blank IDs are never persisted to override, audit, Passbook, or offer tables`() =
        runTest {
            val syntheticSms =
                IncomingSms(
                    messageId = "thread_anchor:sender_swiggy",
                    sender = "VM-SWIGGY-P",
                    body = "Flat Rs.150 off on Swiggy. Use code SWIGGY150. Valid till tonight!",
                    timestampEpochMs = baseTime,
                )
            val blankSms = syntheticSms.copy(messageId = "   ")

            repository.applyMoveDecisions(
                anchorMessages = listOf(syntheticSms, blankSms),
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime,
            )
            assertTrue(db.singleMessageOverrideDao().getAllOverrides().isEmpty())
            assertEquals(0, db.classificationAuditDao().countAll())
            assertEquals(0, db.passbookDao().countMessages())
            assertEquals(0, db.extractedOfferDao().countAll())

            // Scoped move with synthetic ID still creates the rule without writing synthetic audit/meta/offer rows
            repository.applyMoveDecision(
                anchorSms = syntheticSms,
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.ALL_NON_OTP,
                nowEpochMs = baseTime + hourMs,
            )
            assertEquals(1, db.scopedMoveRuleDao().countAll())
            assertNull(db.classificationAuditDao().getByMessageId(syntheticSms.messageId))
            assertNull(db.passbookDao().getSmsById(syntheticSms.messageId))
            assertEquals(0, db.extractedOfferDao().countAll())
        }

    @Test
    fun `suppressed Vault or Trash messages remain excluded from sms_message_meta, extracted_offers, and Passbook`() =
        runTest {
            val hiddenDebit =
                IncomingSms(
                    messageId = "sms:9001",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 750.00 debited from HDFC Bank A/c XX4821 to Zomato via UPI. " +
                            "UPI Ref 634011229888. Avl Bal: INR 30,000.00.",
                    timestampEpochMs = baseTime,
                )
            val metaId =
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 9001L,
                        address = hiddenDebit.sender,
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 9001L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "HDFC Bank",
                        previewSummary = hiddenDebit.body,
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            db.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 9001L,
                    suppressedProviderUri = "content://sms/9001",
                    envelopeFingerprint = "fp-9001",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            repository.applyMoveDecision(
                anchorSms = hiddenDebit,
                targetCategory = SmsCategory.TRANSACTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + hourMs,
            )

            assertNull(db.passbookDao().getSmsById(hiddenDebit.messageId))
            assertTrue(db.passbookDao().getTransactionsSnapshot().isEmpty())
            assertFalse(db.extractedOfferDao().getAllOffersSnapshot().any { it.sourceSmsId == hiddenDebit.messageId })
        }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val fullSnapshotCalls = AtomicInteger(0)
        val syncDerivedSnapshotCalls = AtomicInteger(0)

        fun reset() {
            fullSnapshotCalls.set(0)
            syncDerivedSnapshotCalls.set(0)
        }

        override suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity> {
            fullSnapshotCalls.incrementAndGet()
            return delegate.getFinancialEligibleMessagesSnapshot()
        }

        override suspend fun syncDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
            pruneHiddenSuppressed: Boolean,
        ) {
            syncDerivedSnapshotCalls.incrementAndGet()
            delegate.syncDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }
    }
}
