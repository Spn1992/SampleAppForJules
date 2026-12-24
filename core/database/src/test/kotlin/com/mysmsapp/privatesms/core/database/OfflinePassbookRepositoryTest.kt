package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class OfflinePassbookRepositoryTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `persists messages, multi-state transactions, reminders, and local overrides cleanly`() =
        runTest {
            val sms =
                PassbookSmsRecord(
                    smsId = "SMS-06",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234",
                    timestampEpochMillis = 1_763_100_000_000L,
                )
            val account =
                FinancialAccountRef(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 4_085_100L,
                    availableCreditLimitPaise = null,
                    lastSmsTimestampMillis = 1_763_100_000_000L,
                    lastSmsId = "SMS-06",
                )
            val txn =
                FinancialTransaction(
                    id = "txn_SMS-06",
                    sourceSmsId = "SMS-06",
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                    umnOrMandateRef = "UMN5544",
                    merchantRaw = "Annual Gym Plan",
                    merchantNormalized = "annualgymplan",
                    merchantDisplayName = "Annual Gym Plan",
                    amountPaise = 149_900L,
                    scheduledDebitEpochMillis = 1_763_186_400_000L,
                    occurredAtEpochMillis = 1_763_100_000_000L,
                    paymentRail = PaymentRail.UPI_AUTOPAY,
                    direction = TransactionDirection.NOTICE,
                )
            val reminder =
                SmartReminderItem(
                    reminderId = "rem_txn_SMS-06",
                    sourceSmsId = "SMS-06",
                    linkedTransactionId = "txn_SMS-06",
                    title = "Annual Gym Plan AutoPay",
                    provider = "HDFC Bank ··1234",
                    amountPaise = 149_900L,
                    dueAtEpochMillis = 1_763_186_400_000L,
                    umnOrMandateRef = "UMN5544",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                )

            val summary =
                MonthlyPassbookSummary(
                    monthLabel = "Nov 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = 0,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = listOf(account),
                    openUpcomingMandates = listOf(txn),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = emptyList(),
                    allTransactions = listOf(txn),
                    syncedReminders = listOf(reminder),
                    spendChartBuckets = emptyList(),
                )

            repository.persistComputedLedger(listOf(sms), summary, nowMillis = 1_763_100_000_000L)
            repository.saveUserOverride(
                transactionId = "txn_SMS-06",
                newState = FinancialTransactionState.MANDATE_REGISTRATION,
                newMerchantName = "CultFit Gym",
                nowMillis = 1_763_100_100_000L,
            )

            val storedMessages = repository.observeAllMessages().first()
            val storedOverrides = repository.observeUserOverrides().first()
            val storedTxns = database.passbookDao().getTransactionsSnapshot()

            assertEquals(1, storedMessages.size)
            assertEquals("SMS-06", storedMessages.single().smsId)
            assertEquals(1, storedTxns.size)
            assertEquals(FinancialTransactionState.UPCOMING_MANDATE, storedTxns.single().state)
            assertEquals(
                FinancialTransactionState.MANDATE_REGISTRATION,
                storedOverrides["txn_SMS-06"]?.overriddenState,
            )
            assertEquals("CultFit Gym", storedOverrides["txn_SMS-06"]?.overriddenMerchantName)

            // Ensure unmasked PAN throws immediately at entity boundary
            assertThrows(IllegalArgumentException::class.java) {
                FinancialAccountEntity(
                    accountId = "bad",
                    institution = "SBI",
                    displayName = "SBI",
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                    last4 = "4321876509879012",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 94_000_00L,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = 0L,
                    lastSmsId = "SMS-08",
                    createdAt = 0L,
                    updatedAt = 0L,
                )
            }
        }

    @Test
    fun `pruneMissingTelephonyIds deletes missing SMS and MMS rows across sms_message_meta, transactions, accounts, and reminders`() =
        runTest {
            val financialSms =
                PassbookSmsRecord(
                    smsId = "sms:101",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Pre-debit notice: INR 1,499.00 will be debited on 15 Nov 2026 from HDFC Bank A/c XX1234",
                    timestampEpochMillis = 1_763_100_000_000L,
                    category = "TRANSACTIONS",
                )
            val personalSms =
                PassbookSmsRecord(
                    smsId = "sms:102",
                    senderAddress = "+919876543210",
                    body = "See you at dinner tonight!",
                    timestampEpochMillis = 1_763_100_050_000L,
                    category = "PERSONAL",
                )
            val mmsRow =
                PassbookSmsRecord(
                    smsId = "mms:201",
                    senderAddress = "+919800001111",
                    body = "MMS photo · Receipt",
                    timestampEpochMillis = 1_763_100_060_000L,
                    category = "PERSONAL",
                )
            val account =
                FinancialAccountRef(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 4_085_100L,
                    availableCreditLimitPaise = null,
                    lastSmsTimestampMillis = 1_763_100_000_000L,
                    lastSmsId = "sms:101",
                )
            val txn =
                FinancialTransaction(
                    id = "txn_sms_101",
                    sourceSmsId = "sms:101",
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                    umnOrMandateRef = "UMN5544",
                    merchantRaw = "Annual Gym Plan",
                    merchantNormalized = "annualgymplan",
                    merchantDisplayName = "Annual Gym Plan",
                    amountPaise = 149_900L,
                    scheduledDebitEpochMillis = 1_763_186_400_000L,
                    occurredAtEpochMillis = 1_763_100_000_000L,
                    paymentRail = PaymentRail.UPI_AUTOPAY,
                    direction = TransactionDirection.NOTICE,
                )
            val reminder =
                SmartReminderItem(
                    reminderId = "rem_txn_sms_101",
                    sourceSmsId = "sms:101",
                    linkedTransactionId = "txn_sms_101",
                    title = "Annual Gym Plan AutoPay",
                    provider = "HDFC Bank ··1234",
                    amountPaise = 149_900L,
                    dueAtEpochMillis = 1_763_186_400_000L,
                    umnOrMandateRef = "UMN5544",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                )
            val summary =
                MonthlyPassbookSummary(
                    monthLabel = "Nov 2026",
                    netSpendPaise = 0L,
                    settledExpenseCount = 0,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = listOf(account),
                    openUpcomingMandates = listOf(txn),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = emptyList(),
                    allTransactions = listOf(txn),
                    syncedReminders = listOf(reminder),
                    spendChartBuckets = emptyList(),
                )

            repository.persistComputedLedger(
                messages = listOf(financialSms, personalSms, mmsRow),
                summary = summary,
                nowMillis = 1_763_100_000_000L,
            )

            // Simulate external deletion of sms:101 (financial) and mms:201 (MMS), keeping sms:102
            val observedChunks = mutableListOf<List<String>>()
            val result =
                repository.pruneMissingTelephonyIds(pageSize = 2) { chunk ->
                    observedChunks += chunk
                    chunk.filter { it == "sms:102" }.toSet()
                }

            assertEquals(2, result.prunedMessageCount)
            assertEquals(1, result.prunedFinancialCount)
            assertEquals(setOf("sms:101", "mms:201"), result.prunedIds)
            assertEquals(2, observedChunks.size)

            // Verify sms:101 & mms:201 are gone from sms_message_meta and derived tables
            val remainingMessages = repository.getAllMessagesSnapshot()
            assertEquals(listOf("sms:102"), remainingMessages.map { it.smsId })
            assertEquals(0, database.passbookDao().getTransactionsSnapshot().size)
            assertEquals(0, database.passbookDao().getAccountsSnapshot().size)
            assertEquals(0, database.passbookDao().getRemindersSnapshot().size)
        }

    @Test
    fun `deleteMessagesByIds cascades reminders, user overrides, transactions, messages, and orphaned accounts`() =
        runTest {
            val sms1 =
                PassbookSmsRecord(
                    smsId = "sms:501",
                    senderAddress = "AD-HDFCBK-T",
                    body = "INR 1,499.00 will be debited from HDFC Bank A/c XX1234",
                    timestampEpochMillis = 1_763_100_000_000L,
                    category = "TRANSACTIONS",
                )
            val sms2 =
                PassbookSmsRecord(
                    smsId = "sms:502",
                    senderAddress = "+919876543210",
                    body = "Keep this visible message",
                    timestampEpochMillis = 1_763_100_010_000L,
                    category = "PERSONAL",
                )
            val account = buildSampleAccount("bank_hdfc_1234", "1234", "sms:501")
            val txn = buildSampleTxn("txn_sms_501", "sms:501", "bank_hdfc_1234", "1234")
            val reminder = buildSampleReminder("rem_txn_501", "sms:501", "txn_sms_501", "1234")
            repository.persistComputedLedger(
                messages = listOf(sms1, sms2),
                summary = buildSampleSummary(account, txn, reminder),
                nowMillis = 1_763_100_000_000L,
            )
            repository.saveUserOverride("txn_sms_501", FinancialTransactionState.POSTED_EXPENSE, "Gym", 1_763_100_020_000L)

            val deleted = repository.deleteMessagesByIds(listOf("sms:501"))

            assertEquals(1, deleted)
            assertEquals(listOf("sms:502"), repository.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(0, database.passbookDao().getTransactionsSnapshot().size)
            assertEquals(0, database.passbookDao().getAccountsSnapshot().size)
            assertEquals(0, database.passbookDao().getRemindersSnapshot().size)
            assertEquals(0, database.passbookDao().getOverridesSnapshot().size)
        }

    @Test
    fun `replaceDerivedSnapshot and pruneHiddenSuppressedMessages exclude VAULT_OWNED and TRASH_OWNED tombstones`() =
        runTest {
            val now = 1_763_100_000_000L
            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "AD-HDFCBK-T",
                        protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = com.mysmsapp.privatesms.core.model.MessageStorageState.VAULT_OWNED,
                        timestampMillis = now,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-T",
                        previewSummary = "Secret bank alert",
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = metaId,
                    protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.SMS,
                    suppressedProviderId = 777L,
                    suppressedProviderUri = "content://sms/777",
                    envelopeFingerprint = "fp-777",
                    ownershipState = com.mysmsapp.privatesms.core.model.MessageStorageState.VAULT_OWNED,
                    createdAtMillis = now,
                ),
            )
            val hiddenSms = PassbookSmsRecord("sms:777", "AD-HDFCBK-T", "Secret vault alert", now, category = "TRANSACTIONS")
            val visibleSms = PassbookSmsRecord("sms:778", "+919876543210", "Visible alert", now + 1, category = "PERSONAL")
            val account = buildSampleAccount("bank_hdfc_1234", "1234", "sms:777")
            val txn = buildSampleTxn("txn_sms_777", "sms:777", "bank_hdfc_1234", "1234")
            val reminder = buildSampleReminder("rem_txn_777", "sms:777", "txn_sms_777", "1234")

            repository.persistComputedLedger(
                messages = listOf(hiddenSms, visibleSms),
                summary = buildSampleSummary(account, txn, reminder),
                nowMillis = now,
            )

            assertEquals(listOf("sms:778"), repository.getAllMessagesSnapshot().map { it.smsId })
            assertEquals(0, database.passbookDao().getTransactionsSnapshot().size)
            assertEquals(0, database.passbookDao().getAccountsSnapshot().size)
            assertEquals(0, database.passbookDao().getRemindersSnapshot().size)
        }

    @Test
    @Suppress("LongMethod")
    fun `syncDerivedSnapshot deletes only removed IDs upserts only changed rows and preserves createdAt on unchanged rows`() =
        runTest {
            val t1 = 1_763_100_000_000L
            val t2 = t1 + 60_000L
            val sms1 = PassbookSmsRecord("sms:901", "AD-HDFCBK-T", "INR 100 debited", t1, category = "TRANSACTIONS")
            val sms2 = PassbookSmsRecord("sms:902", "AD-HDFCBK-T", "INR 200 debited", t1 + 1, category = "TRANSACTIONS")
            val sms3 = PassbookSmsRecord("sms:903", "AD-HDFCBK-T", "INR 300 debited", t2, category = "TRANSACTIONS")
            repository.upsertSmsMessages(listOf(sms1, sms2, sms3), nowMillis = t1)

            val accountKeep = buildSampleAccount("bank_hdfc_1234", "1234", "sms:901")
            val accountRemove = buildSampleAccount("bank_icici_5678", "5678", "sms:902")
            val txnUnchanged = buildSampleTxn("txn_keep", "sms:901", "bank_hdfc_1234", "1234")
            val txnRemoved = buildSampleTxn("txn_remove", "sms:902", "bank_icici_5678", "5678")
            val remUnchanged = buildSampleReminder("rem_keep", "sms:901", "txn_keep", "1234")
            val remRemoved = buildSampleReminder("rem_remove", "sms:902", "txn_remove", "5678")

            val initialSummary =
                MonthlyPassbookSummary(
                    monthLabel = "Nov 2025",
                    netSpendPaise = 149_900L,
                    settledExpenseCount = 2,
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    expiredOptOutMandatePaise = 0L,
                    supersededNoticeCount = 0,
                    expiredNoticeCount = 0,
                    accounts = listOf(accountKeep, accountRemove),
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = listOf(txnUnchanged, txnRemoved),
                    allTransactions = listOf(txnUnchanged, txnRemoved),
                    syncedReminders = listOf(remUnchanged, remRemoved),
                    spendChartBuckets = emptyList(),
                )
            repository.persistDerivedLedgerOnly(initialSummary, nowMillis = t1, clearExistingDerived = true)

            // Instrument DAO to count writes on the second sync
            var clearCalls = 0
            val upsertedAccountIds = mutableListOf<String>()
            val upsertedTxnIds = mutableListOf<String>()
            val upsertedReminderIds = mutableListOf<String>()
            val deletedAccountIds = mutableListOf<String>()
            val deletedTxnIds = mutableListOf<String>()
            val deletedReminderIds = mutableListOf<String>()
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun syncDerivedSnapshot(
                        messages: List<SmsMessageMetaEntity>,
                        accounts: List<FinancialAccountEntity>,
                        transactions: List<FinancialTransactionEntity>,
                        reminders: List<SmartReminderEntity>,
                        clearExistingDerived: Boolean,
                        pruneHiddenSuppressed: Boolean,
                    ) {
                        super.syncDerivedSnapshot(
                            messages = messages,
                            accounts = accounts,
                            transactions = transactions,
                            reminders = reminders,
                            clearExistingDerived = clearExistingDerived,
                            pruneHiddenSuppressed = pruneHiddenSuppressed,
                        )
                    }

                    override suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>) {
                        upsertedAccountIds += accounts.map { it.accountId }
                        realDao.upsertAccounts(accounts)
                    }

                    override suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>) {
                        upsertedTxnIds += transactions.map { it.id }
                        realDao.upsertTransactions(transactions)
                    }

                    override suspend fun upsertReminders(reminders: List<SmartReminderEntity>) {
                        upsertedReminderIds += reminders.map { it.reminderId }
                        realDao.upsertReminders(reminders)
                    }

                    override suspend fun deleteAccountsByIds(accountIds: List<String>): Int {
                        deletedAccountIds += accountIds
                        return realDao.deleteAccountsByIds(accountIds)
                    }

                    override suspend fun deleteTransactionsByIds(transactionIds: List<String>): Int {
                        deletedTxnIds += transactionIds
                        return realDao.deleteTransactionsByIds(transactionIds)
                    }

                    override suspend fun deleteRemindersByIds(reminderIds: List<String>): Int {
                        deletedReminderIds += reminderIds
                        return realDao.deleteRemindersByIds(reminderIds)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            // Second snapshot: keep txnUnchanged/remUnchanged/accountKeep unchanged, remove txnRemoved/remRemoved/accountRemove, add txnAdded
            val txnAdded = buildSampleTxn("txn_added", "sms:903", "bank_hdfc_1234", "1234")
            val nextSummary =
                initialSummary.copy(
                    accounts = listOf(accountKeep),
                    settledActivity = listOf(txnUnchanged, txnAdded),
                    allTransactions = listOf(txnUnchanged, txnAdded),
                    syncedReminders = listOf(remUnchanged),
                )
            spyRepo.persistDerivedLedgerOnly(nextSummary, nowMillis = t2, clearExistingDerived = true)

            assertEquals("syncDerivedSnapshot must never call full-table clear*", 0, clearCalls)
            assertEquals(listOf("bank_icici_5678"), deletedAccountIds)
            assertEquals(listOf("txn_remove"), deletedTxnIds)
            assertEquals(listOf("rem_remove"), deletedReminderIds)
            assertEquals(emptyList<String>(), upsertedAccountIds)
            assertEquals(listOf("txn_added"), upsertedTxnIds)
            assertEquals(emptyList<String>(), upsertedReminderIds)

            // Verify unchanged rows preserved their original createdAt AND updatedAt timestamps
            val keptAccount = realDao.getAccountsSnapshot().single { it.accountId == "bank_hdfc_1234" }
            val keptTxn = realDao.getTransactionsSnapshot().single { it.id == "txn_keep" }
            val addedTxn = realDao.getTransactionsSnapshot().single { it.id == "txn_added" }
            val keptRem = realDao.getRemindersSnapshot().single { it.reminderId == "rem_keep" }
            assertEquals(t1, keptAccount.createdAt)
            assertEquals(t1, keptTxn.createdAt)
            assertEquals(t1, keptTxn.updatedAt)
            assertEquals(t2, addedTxn.createdAt)
            assertEquals(t1, keptRem.createdAt)
        }

    @Test
    fun `pruneMissingTelephonyIds defers deleteOrphanedAccounts to once after all pages finish`() =
        runTest {
            val now = 1_763_100_000_000L
            val messages =
                (1..6).map { i ->
                    PassbookSmsRecord("sms:$i", "AD-HDFCBK-T", "INR 100 debited #$i", now + i, category = "TRANSACTIONS")
                }
            repository.upsertSmsMessages(messages, nowMillis = now)

            var orphanCleanupCalls = 0
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun deleteOrphanedAccounts(): Int {
                        orphanCleanupCalls++
                        return realDao.deleteOrphanedAccounts()
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            // Page size 2 across 6 messages = 3 pages, all missing from provider
            val result =
                spyRepo.pruneMissingTelephonyIds(
                    pageSize = 2,
                    findPresentIds = { emptySet() },
                )

            assertEquals(6, result.prunedMessageCount)
            assertEquals("deleteOrphanedAccounts must run exactly once after all pages finish", 1, orphanCleanupCalls)
        }

    @Test
    fun `pruneMissingTelephonyIds bounds pages per pass with resuming cursor and resets on end or probe failure`() =
        runTest {
            val now = 1_763_100_000_000L
            val messages =
                (1..6).map { i ->
                    PassbookSmsRecord(
                        smsId = "sms:0$i",
                        senderAddress = "AD-HDFCBK-T",
                        body = "INR 100 debited #$i",
                        timestampEpochMillis = now + i,
                        category = "TRANSACTIONS",
                    )
                }
            repository.upsertSmsMessages(messages, nowMillis = now)

            // Pass 1: maxPages = 1, pageSize = 2 -> only scans sms:01, sms:02 (prunes sms:02)
            val probedPass1 = mutableListOf<List<String>>()
            val pass1 =
                repository.pruneMissingTelephonyIds(
                    pageSize = 2,
                    afterSmsId = "",
                    maxPages = 1,
                ) { chunk ->
                    probedPass1 += chunk
                    chunk.filterNot { it == "sms:02" }.toSet()
                }
            assertEquals(listOf(listOf("sms:01", "sms:02")), probedPass1)
            assertEquals(1, pass1.prunedMessageCount)
            assertEquals(setOf("sms:02"), pass1.prunedIds)
            assertEquals("sms:02", pass1.nextAfterSmsId)
            assertFalse(pass1.reachedEnd)

            // Pass 2: probe fails -> resets cursor to "" without advancing
            val pass2Failed =
                repository.pruneMissingTelephonyIds(
                    pageSize = 2,
                    afterSmsId = pass1.nextAfterSmsId,
                    maxPages = 1,
                ) { null }
            assertEquals(0, pass2Failed.prunedMessageCount)
            assertEquals("", pass2Failed.nextAfterSmsId)
            assertFalse(pass2Failed.reachedEnd)

            // Pass 3: resume from pass1.nextAfterSmsId with maxPages = 2 -> scans remaining 4 rows (2 pages),
            // then Pass 4 reaches end and resets cursor to ""
            val pass3 =
                repository.pruneMissingTelephonyIds(
                    pageSize = 2,
                    afterSmsId = pass1.nextAfterSmsId,
                    maxPages = 2,
                ) { chunk ->
                    chunk.filterNot { it == "sms:06" }.toSet()
                }
            assertEquals(1, pass3.prunedMessageCount)
            assertEquals(setOf("sms:06"), pass3.prunedIds)
            assertEquals("sms:06", pass3.nextAfterSmsId)

            val pass4 =
                repository.pruneMissingTelephonyIds(
                    pageSize = 2,
                    afterSmsId = pass3.nextAfterSmsId,
                    maxPages = 2,
                ) { it.toSet() }
            assertEquals(0, pass4.prunedMessageCount)
            assertEquals("", pass4.nextAfterSmsId)
            assertTrue(pass4.reachedEnd)
        }

    @Test
    fun `findPreviouslyFinancialSmsIds returns empty without querying DAO for empty or blank inputs`() =
        runTest {
            var txnLookupCalls = 0
            var reminderLookupCalls = 0
            var smsLookupCalls = 0
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun getTransactionSourceSmsIdPairsBySmsIds(
                        smsIds: List<String>,
                    ): List<FinancialTransactionSmsIdPairProjection> {
                        txnLookupCalls++
                        return realDao.getTransactionSourceSmsIdPairsBySmsIds(smsIds)
                    }

                    override suspend fun getReminderSourceSmsIdsBySmsIds(smsIds: List<String>): List<String> {
                        reminderLookupCalls++
                        return realDao.getReminderSourceSmsIdsBySmsIds(smsIds)
                    }

                    override suspend fun getSmsIdsByIdsAndCategory(
                        smsIds: List<String>,
                        category: String,
                    ): List<String> {
                        smsLookupCalls++
                        return realDao.getSmsIdsByIdsAndCategory(smsIds, category)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            assertEquals(emptySet<String>(), spyRepo.findPreviouslyFinancialSmsIds(emptyList()))
            assertEquals(emptySet<String>(), spyRepo.findPreviouslyFinancialSmsIds(listOf("", "   ")))
            assertEquals(0, txnLookupCalls)
            assertEquals(0, reminderLookupCalls)
            assertEquals(0, smsLookupCalls)
        }

    @Test
    @Suppress("LongMethod")
    fun `findPreviouslyFinancialSmsIds matches sourceSmsId pairedSourceSmsId reminders and category without counterpart leakage`() =
        runTest {
            val now = 1_763_100_000_000L
            repository.upsertSmsMessages(
                messages =
                    listOf(
                        PassbookSmsRecord("sms:primary-only", "AD-HDFCBK-T", "Primary debit", now, category = "PERSONAL"),
                        PassbookSmsRecord("sms:unrequested-source", "AD-HDFCBK-T", "Unrequested src", now + 1, category = "PERSONAL"),
                        PassbookSmsRecord("sms:paired-only", "AD-HDFCBK-T", "Paired receipt", now + 2, category = "PERSONAL"),
                        PassbookSmsRecord("sms:reminder-only", "AD-HDFCBK-T", "Reminder alert", now + 3, category = "PERSONAL"),
                        PassbookSmsRecord("sms:meta-txn", "AD-HDFCBK-T", "Categorized txn", now + 4, category = "TRANSACTIONS"),
                        PassbookSmsRecord("sms:meta-personal", "+919876543210", "Personal msg", now + 5, category = "PERSONAL"),
                    ),
                nowMillis = now,
            )
            val account = buildSampleAccount("bank_hdfc_1234", "1234", "sms:primary-only")
            val txnPrimaryMatch =
                buildSampleTxn("txn_primary", "sms:primary-only", "bank_hdfc_1234", "1234")
                    .copy(pairedSourceSmsId = "sms:unrequested-paired")
            val txnPairedMatch =
                buildSampleTxn("txn_paired", "sms:unrequested-source", "bank_hdfc_1234", "1234")
                    .copy(pairedSourceSmsId = "sms:paired-only")
            val reminderOnly =
                buildSampleReminder("rem_only", "sms:reminder-only", "txn_unrelated", "1234")
            repository.persistDerivedLedgerOnly(
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "Nov 2026",
                        netSpendPaise = 0L,
                        settledExpenseCount = 0,
                        excludedInternalTransferPaise = 0L,
                        excludedMandateCapPaise = 0L,
                        expiredOptOutMandatePaise = 0L,
                        supersededNoticeCount = 0,
                        expiredNoticeCount = 0,
                        accounts = listOf(account),
                        openUpcomingMandates = emptyList(),
                        expiredMandates = emptyList(),
                        mandateRegistrations = emptyList(),
                        settledActivity = listOf(txnPrimaryMatch, txnPairedMatch),
                        allTransactions = listOf(txnPrimaryMatch, txnPairedMatch),
                        syncedReminders = listOf(reminderOnly),
                        spendChartBuckets = emptyList(),
                    ),
                nowMillis = now,
                clearExistingDerived = true,
            )

            val matched =
                repository.findPreviouslyFinancialSmsIds(
                    smsIds =
                        listOf(
                            "sms:primary-only",
                            "sms:paired-only",
                            "sms:reminder-only",
                            "sms:meta-txn",
                            "sms:meta-personal",
                            "sms:missing",
                            "sms:paired-only",
                        ),
                    financialCategory = "TRANSACTIONS",
                )

            assertEquals(
                setOf("sms:primary-only", "sms:paired-only", "sms:reminder-only", "sms:meta-txn"),
                matched,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `findPreviouslyFinancialSmsIds chunks batches above 500 IDs cleanly`() =
        runTest {
            val now = 1_763_100_000_000L
            val totalIds = 650
            val messages =
                (0 until totalIds).map { idx ->
                    val category = if (idx % 100 == 0) "TRANSACTIONS" else "PERSONAL"
                    PassbookSmsRecord("sms:bulk-$idx", "AD-HDFCBK-T", "Msg #$idx", now + idx, category = category)
                }
            repository.upsertSmsMessages(messages, nowMillis = now)
            val account = buildSampleAccount("bank_hdfc_1234", "1234", "sms:bulk-649")
            val txn = buildSampleTxn("txn_bulk_649", "sms:bulk-649", "bank_hdfc_1234", "1234")
            val reminder = buildSampleReminder("rem_bulk_501", "sms:bulk-501", "txn_bulk_unrelated", "1234")
            repository.persistDerivedLedgerOnly(
                summary = buildSampleSummary(account, txn, reminder),
                nowMillis = now,
                clearExistingDerived = true,
            )

            val observedChunkSizes = mutableListOf<Int>()
            var txnLookupCalls = 0
            var reminderLookupCalls = 0
            var smsLookupCalls = 0
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun getTransactionSourceSmsIdPairsBySmsIds(
                        smsIds: List<String>,
                    ): List<FinancialTransactionSmsIdPairProjection> {
                        txnLookupCalls++
                        observedChunkSizes += smsIds.size
                        return realDao.getTransactionSourceSmsIdPairsBySmsIds(smsIds)
                    }

                    override suspend fun getReminderSourceSmsIdsBySmsIds(smsIds: List<String>): List<String> {
                        reminderLookupCalls++
                        return realDao.getReminderSourceSmsIdsBySmsIds(smsIds)
                    }

                    override suspend fun getSmsIdsByIdsAndCategory(
                        smsIds: List<String>,
                        category: String,
                    ): List<String> {
                        smsLookupCalls++
                        return realDao.getSmsIdsByIdsAndCategory(smsIds, category)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            val matched =
                spyRepo.findPreviouslyFinancialSmsIds(
                    smsIds = (0 until totalIds).map { "sms:bulk-$it" },
                    financialCategory = "TRANSACTIONS",
                )

            assertEquals(3, txnLookupCalls)
            assertEquals(3, reminderLookupCalls)
            assertEquals(3, smsLookupCalls)
            assertEquals(listOf(250, 250, 150), observedChunkSizes)
            val expected =
                (0 until totalIds step 100).mapTo(HashSet()) { "sms:bulk-$it" } +
                    setOf("sms:bulk-649", "sms:bulk-501")
            assertEquals(expected, matched)
        }

    private fun buildSampleAccount(
        accountId: String,
        last4: String,
        smsId: String,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··$last4",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = 4_085_100L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = 1_763_100_000_000L,
            lastSmsId = smsId,
        )

    private fun buildSampleTxn(
        id: String,
        smsId: String,
        accountId: String,
        last4: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = smsId,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            umnOrMandateRef = "UMN5544",
            merchantRaw = "Annual Gym Plan",
            merchantNormalized = "annualgymplan",
            merchantDisplayName = "Annual Gym Plan",
            amountPaise = 149_900L,
            scheduledDebitEpochMillis = 1_763_186_400_000L,
            occurredAtEpochMillis = 1_763_100_000_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE,
        )

    private fun buildSampleReminder(
        reminderId: String,
        smsId: String,
        txnId: String,
        last4: String,
    ): SmartReminderItem =
        SmartReminderItem(
            reminderId = reminderId,
            sourceSmsId = smsId,
            linkedTransactionId = txnId,
            title = "Annual Gym Plan AutoPay",
            provider = "HDFC Bank ··$last4",
            amountPaise = 149_900L,
            dueAtEpochMillis = 1_763_186_400_000L,
            umnOrMandateRef = "UMN5544",
            accountLast4 = last4,
            state = ReminderLifecycleState.ACTIVE,
        )

    private fun buildSampleSummary(
        account: FinancialAccountRef,
        txn: FinancialTransaction,
        reminder: SmartReminderItem,
    ): MonthlyPassbookSummary =
        MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 0L,
            settledExpenseCount = 0,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            expiredOptOutMandatePaise = 0L,
            supersededNoticeCount = 0,
            expiredNoticeCount = 0,
            accounts = listOf(account),
            openUpcomingMandates = listOf(txn),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = emptyList(),
            allTransactions = listOf(txn),
            syncedReminders = listOf(reminder),
            spendChartBuckets = emptyList(),
        )

    @Test
    fun `getSmsByIds returns empty list and skips DAO for empty or blank-only inputs`() =
        runTest {
            val countingDao = CountingPassbookDao(database.passbookDao())
            val countingRepo = OfflinePassbookRepository(countingDao)

            assertEquals(emptyList<PassbookSmsRecord>(), countingRepo.getSmsByIds(emptyList()))
            assertEquals(emptyList<PassbookSmsRecord>(), countingRepo.getSmsByIds(listOf("", "   ", "\t")))
            assertEquals(0, countingDao.getSmsByIdsChunkCalls.get())
        }

    @Test
    fun `getSmsByIds filters blanks, deduplicates, ignores missing rows, and chunks inputs over 500 IDs`() =
        runTest {
            val now = 1_763_100_000_000L
            val messages =
                (1..600).map { index ->
                    SmsMessageMetaEntity(
                        smsId = "sms:$index",
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "Bill message $index",
                        timestampEpochMillis = now + index * 1_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = now,
                        updatedAt = now,
                    )
                }
            database.passbookDao().upsertSmsMessages(messages)

            val countingDao = CountingPassbookDao(database.passbookDao())
            val countingRepo = OfflinePassbookRepository(countingDao)

            val smallResult =
                countingRepo.getSmsByIds(
                    listOf("", " ", "sms:1", "sms:1", "sms:2", "sms:999999", "sms:2"),
                )
            assertEquals(setOf("sms:1", "sms:2"), smallResult.map { it.smsId }.toSet())
            assertEquals(2, smallResult.size)
            assertEquals(1, countingDao.getSmsByIdsChunkCalls.get())

            countingDao.getSmsByIdsChunkCalls.set(0)
            val largeQuery =
                (1..600).map { "sms:$it" } +
                    listOf("sms:1", "sms:600", "", "  ", "sms:999998")
            val largeResult = countingRepo.getSmsByIds(largeQuery)
            assertEquals(600, largeResult.size)
            assertEquals(now + 600_000L, largeResult.first { it.smsId == "sms:600" }.timestampEpochMillis)
            assertEquals(2, countingDao.getSmsByIdsChunkCalls.get())
        }

    @Test
    fun `getAccountsByIds skips DAO for empty or blank inputs and chunks queries over DEFAULT_QUERY_CHUNK_SIZE`() =
        runTest {
            val now = 1_763_200_000_000L
            val countingDao = CountingPassbookDao(database.passbookDao())
            val countingRepo = OfflinePassbookRepository(countingDao)

            assertEquals(emptyList<FinancialAccountRef>(), countingRepo.getAccountsByIds(emptyList()))
            assertEquals(emptyList<FinancialAccountRef>(), countingRepo.getAccountsByIds(listOf("", "  ")))
            assertEquals(0, countingDao.getAccountsByIdsCalls.get())

            val totalAccounts = OfflinePassbookRepository.DEFAULT_QUERY_CHUNK_SIZE + 10
            val accounts =
                (1..totalAccounts).map { index ->
                    FinancialAccountEntity(
                        accountId = "cc_acct_$index",
                        institution = "HDFC Bank",
                        displayName = "HDFC Card $index",
                        accountKind = AccountKind.CREDIT_CARD,
                        last4 = index.toString().padStart(4, '0'),
                        reportedBalancePaise = null,
                        availableCreditLimitPaise = 10_000_000L,
                        cycleUpiSpendPaise = 0L,
                        lastSmsTimestampMillis = now + index,
                        lastSmsId = "sms:$index",
                        createdAt = now,
                        updatedAt = now,
                        totalCreditLimitPaise = 20_000_000L,
                        cycleTotalSpendPaise = 500_000L,
                        billingCycleDay = 15,
                    )
                }
            database.passbookDao().upsertAccounts(accounts)

            val queryIds = (1..totalAccounts).map { "cc_acct_$it" } + listOf("cc_acct_1", "", " ", "cc_missing")
            val result = countingRepo.getAccountsByIds(queryIds)
            assertEquals(totalAccounts, result.size)
            assertEquals(2, countingDao.getAccountsByIdsCalls.get())
            val sample = result.single { it.accountId == "cc_acct_$totalAccounts" }
            assertEquals(20_000_000L, sample.totalCreditLimitPaise)
            assertEquals(15, sample.billingCycleDay)
        }

    @Test
    @Suppress("LongMethod")
    fun `observeCreditCardCycleTransactionsInWindow filters window, card kind, INR, and eligibility`() =
        runTest {
            val windowStart = 1_770_000_000_000L
            val inWindow = windowStart + 86_400_000L
            val beforeWindow = windowStart - 86_400_000L
            val windowEnd = windowStart + 60L * 86_400_000L

            fun sms(
                id: String,
                ts: Long,
            ) = SmsMessageMetaEntity(
                smsId = id,
                senderAddress = "AX-HDFCBK-T",
                previewBody = "msg $id",
                timestampEpochMillis = ts,
                simSlot = 0,
                category = "TRANSACTIONS",
                createdAt = ts,
                updatedAt = ts,
            )

            fun txn(
                id: String,
                smsId: String,
                accountId: String,
                kind: AccountKind,
                last4: String,
                state: FinancialTransactionState,
                direction: TransactionDirection,
                occurredAt: Long,
                currency: String = "INR",
            ) = FinancialTransactionEntity(
                id = id,
                sourceSmsId = smsId,
                pairedSourceSmsId = null,
                accountId = accountId,
                counterpartyAccountId = null,
                institution = "HDFC",
                accountKind = kind,
                last4 = last4,
                counterpartyLast4 = null,
                state = state,
                mandateStatus = MandateLifecycleStatus.NONE,
                supersededByTransactionId = null,
                matchedMandateId = null,
                umnOrMandateRef = null,
                rrn = null,
                merchantRaw = "MERCHANT",
                merchantNormalized = "merchant",
                merchantDisplayName = "Merchant",
                amountPaise = 100_000L,
                maxMandateCapPaise = null,
                scheduledDebitEpochMillis = null,
                occurredAtEpochMillis = occurredAt,
                paymentRail = PaymentRail.CARD,
                direction = direction,
                reportedBalanceAfterPaise = null,
                availableLimitAfterPaise = null,
                confidence = 0.95f,
                userOverridden = false,
                createdAt = occurredAt,
                updatedAt = occurredAt,
                currencyCode = currency,
            )

            database.passbookDao().upsertSmsMessages(
                listOf(
                    sms("sms-cc-in", inWindow),
                    sms("sms-rupay-in", inWindow + 1_000L),
                    sms("sms-cc-old", beforeWindow),
                    sms("sms-cc-usd", inWindow + 2_000L),
                    sms("sms-bank-in", inWindow + 3_000L),
                    sms("sms-cc-transfer", inWindow + 4_000L),
                    sms("sms-cc-overridden", inWindow + 5_000L),
                ),
            )
            database.passbookDao().upsertTransactions(
                listOf(
                    txn(
                        "tx-cc-in",
                        "sms-cc-in",
                        "cc_4821",
                        AccountKind.CREDIT_CARD,
                        "4821",
                        FinancialTransactionState.POSTED_EXPENSE,
                        TransactionDirection.DEBIT,
                        inWindow,
                    ),
                    txn(
                        "tx-rupay-in",
                        "sms-rupay-in",
                        "rupay_9012",
                        AccountKind.RUPAY_CREDIT_CARD,
                        "9012",
                        FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
                        TransactionDirection.DEBIT,
                        inWindow + 1_000L,
                    ),
                    txn(
                        "tx-cc-old",
                        "sms-cc-old",
                        "cc_4821",
                        AccountKind.CREDIT_CARD,
                        "4821",
                        FinancialTransactionState.POSTED_EXPENSE,
                        TransactionDirection.DEBIT,
                        beforeWindow,
                    ),
                    txn(
                        "tx-cc-usd",
                        "sms-cc-usd",
                        "cc_4821",
                        AccountKind.CREDIT_CARD,
                        "4821",
                        FinancialTransactionState.POSTED_EXPENSE,
                        TransactionDirection.DEBIT,
                        inWindow + 2_000L,
                        currency = "USD",
                    ),
                    txn(
                        "tx-bank-in",
                        "sms-bank-in",
                        "bank_1111",
                        AccountKind.BANK_ACCOUNT,
                        "1111",
                        FinancialTransactionState.POSTED_EXPENSE,
                        TransactionDirection.DEBIT,
                        inWindow + 3_000L,
                    ),
                    txn(
                        "tx-cc-transfer",
                        "sms-cc-transfer",
                        "cc_4821",
                        AccountKind.CREDIT_CARD,
                        "4821",
                        FinancialTransactionState.INTERNAL_TRANSFER,
                        TransactionDirection.NEUTRAL,
                        inWindow + 4_000L,
                    ),
                    txn(
                        "tx-cc-overridden",
                        "sms-cc-overridden",
                        "cc_4821",
                        AccountKind.CREDIT_CARD,
                        "4821",
                        FinancialTransactionState.INTERNAL_TRANSFER,
                        TransactionDirection.NEUTRAL,
                        inWindow + 5_000L,
                    ),
                ),
            )

            val beforeOverride =
                repository
                    .observeCreditCardCycleTransactionsInWindow(windowStart, windowEnd)
                    .first()
                    .map { it.id }
                    .toSet()
            assertEquals(setOf("tx-cc-in", "tx-rupay-in"), beforeOverride)

            repository.saveUserOverride(
                transactionId = "tx-cc-overridden",
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = null,
                nowMillis = inWindow + 6_000L,
            )

            val afterOverride =
                repository
                    .observeCreditCardCycleTransactionsInWindow(windowStart, windowEnd)
                    .first()
                    .map { it.id }
                    .toSet()
            assertEquals(setOf("tx-cc-in", "tx-rupay-in", "tx-cc-overridden"), afterOverride)
        }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val getSmsByIdsChunkCalls = AtomicInteger(0)
        val getAccountsByIdsCalls = AtomicInteger(0)

        override suspend fun getSmsByIds(smsIds: List<String>): List<SmsMessageMetaEntity> = super.getSmsByIds(smsIds)

        override suspend fun getSmsByIdsChunk(smsIds: List<String>): List<SmsMessageMetaEntity> {
            getSmsByIdsChunkCalls.incrementAndGet()
            return delegate.getSmsByIdsChunk(smsIds)
        }

        override suspend fun getAccountsByIds(accountIds: List<String>): List<FinancialAccountEntity> {
            getAccountsByIdsCalls.incrementAndGet()
            return delegate.getAccountsByIds(accountIds)
        }
    }
}
