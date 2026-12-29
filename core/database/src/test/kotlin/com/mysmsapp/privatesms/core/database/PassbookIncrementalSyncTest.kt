package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class PassbookIncrementalSyncTest {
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
    @Suppress("LongMethod")
    fun `getFinancialEligibleMessagesByIds filters eligibility, phishing, and vault or trash tombstones`() =
        runTest {
            val baseTime = 1_764_000_000_000L
            val messages =
                listOf(
                    smsMeta("sms:101", baseTime + 1_000L),
                    smsMeta("sms:102", baseTime + 2_000L),
                    smsMeta("sms:103", baseTime + 3_000L),
                    smsMeta("sms:104", baseTime + 4_000L),
                    smsMeta("sms:105", baseTime + 5_000L),
                    smsMeta("mms:201", baseTime + 6_000L),
                )
            database.passbookDao().upsertSmsMessages(messages)
            database.classificationAuditDao().upsertAll(
                listOf(
                    auditRecord("sms:101", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("sms:102", passbookEligible = false, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("sms:103", passbookEligible = true, phishingFlagged = true, evaluatedAt = baseTime),
                    auditRecord("sms:104", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("sms:105", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("mms:201", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                ),
            )
            val vaultMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 1L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-T",
                        previewSummary = "Vault alert",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = vaultMetaId,
                    protocol = MessageProtocol.SMS,
                    suppressedProviderId = 104L,
                    suppressedProviderUri = "content://sms/104",
                    envelopeFingerprint = "fp-104",
                    ownershipState = MessageStorageState.VAULT_OWNED,
                    createdAtMillis = baseTime,
                ),
            )
            val trashMetaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 2L,
                        address = "AD-HDFCBK-T",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = baseTime,
                        isRead = true,
                        displayTitle = "AD-HDFCBK-T",
                        previewSummary = "Trash alert",
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            database.vaultTrashDao().upsertSuppressionTombstone(
                SuppressionTombstoneEntity(
                    messageMetaId = trashMetaId,
                    protocol = MessageProtocol.MMS,
                    suppressedProviderId = 201L,
                    suppressedProviderUri = "content://mms/201",
                    envelopeFingerprint = "fp-201",
                    ownershipState = MessageStorageState.TRASH_OWNED,
                    createdAtMillis = baseTime,
                ),
            )

            val result =
                repository.getFinancialEligibleMessagesByIds(
                    listOf("sms:101", "sms:102", "sms:103", "sms:104", "mms:201", "sms:999"),
                )
            assertEquals(listOf("sms:101"), result.map { it.smsId })
            assertTrue(repository.getFinancialEligibleMessagesByIds(emptyList()).isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `getFinancialEligibleMessagesByIds correlated NOT EXISTS preserves exact id parity and avoids LIST SUBQUERY`() =
        runTest {
            val baseTime = 1_764_100_000_000L
            val allIds =
                listOf(
                    "sms:104",
                    "sms:0104",
                    "sms:104extra",
                    "sms:abc",
                    "SMS:104",
                    "104",
                    "legacy-104",
                    "mms:104",
                    "mms:201",
                    "mms:0201",
                    "sms:201",
                    "sms:0",
                    "sms:300",
                )
            database.passbookDao().upsertSmsMessages(
                allIds.mapIndexed { idx, id -> smsMeta(id, baseTime + idx * 1_000L) },
            )
            database.classificationAuditDao().upsertAll(
                allIds.map { id -> auditRecord(id, passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime) },
            )

            // Suppress SMS 104 (VAULT_OWNED), MMS 201 (TRASH_OWNED), and SMS 0 (VAULT_OWNED) to guard CAST('abc' AS INTEGER) == 0.
            // Also seed a PROVIDER_BACKED tombstone for SMS 300 to confirm only VAULT_OWNED / TRASH_OWNED suppress.
            val tombstones =
                listOf(
                    Triple(MessageProtocol.SMS, 104L, MessageStorageState.VAULT_OWNED),
                    Triple(MessageProtocol.MMS, 201L, MessageStorageState.TRASH_OWNED),
                    Triple(MessageProtocol.SMS, 0L, MessageStorageState.VAULT_OWNED),
                    Triple(MessageProtocol.SMS, 300L, MessageStorageState.PROVIDER_BACKED),
                )
            tombstones.forEachIndexed { idx, (protocol, providerId, state) ->
                val metaId =
                    database.vaultTrashDao().insertMessageMeta(
                        MessageMetaEntity(
                            threadId = 100L + idx,
                            address = "AD-HDFCBK-T",
                            protocol = protocol,
                            providerMessageId = null,
                            storageState = state,
                            timestampMillis = baseTime,
                            isRead = true,
                            displayTitle = "AD-HDFCBK-T",
                            previewSummary = "Alert",
                            createdAtMillis = baseTime,
                            updatedAtMillis = baseTime,
                        ),
                    )
                database.vaultTrashDao().upsertSuppressionTombstone(
                    SuppressionTombstoneEntity(
                        messageMetaId = metaId,
                        protocol = protocol,
                        suppressedProviderId = providerId,
                        suppressedProviderUri = "content://${protocol.name.lowercase()}/$providerId",
                        envelopeFingerprint = "fp-$protocol-$providerId",
                        ownershipState = state,
                        createdAtMillis = baseTime,
                    ),
                )
            }

            val visibleIds = repository.getFinancialEligibleMessagesByIds(allIds).map { it.smsId }.toSet()
            assertEquals(
                setOf(
                    "sms:0104",
                    "sms:104extra",
                    "sms:abc",
                    "SMS:104",
                    "104",
                    "legacy-104",
                    "mms:104",
                    "mms:0201",
                    "sms:201",
                    "sms:300",
                ),
                visibleIds,
            )

            val plan =
                explainQueryPlan(
                    database.openHelper.writableDatabase,
                    """
                    SELECT m.* FROM sms_message_meta AS m
                    INNER JOIN classification_audit_records AS a
                        ON a.messageId = m.smsId
                    WHERE m.smsId IN ('sms:104', 'sms:0104', 'mms:201')
                      AND a.passbookEligible = 1
                      AND a.phishingFlagged = 0
                      AND ${SuppressionSqlPredicates.SMS_MESSAGE_META_NOT_SUPPRESSED_SQL}
                    """.trimIndent(),
                )
            assertTrue("Expected CORRELATED SCALAR SUBQUERY, got: $plan", plan.contains("CORRELATED SCALAR SUBQUERY"))
            assertTrue(
                "Expected covering-index three-column seek on suppression_tombstone, got: $plan",
                plan.contains(
                    "USING COVERING INDEX index_suppression_tombstone_ownership_state_protocol_suppressed_provider_id " +
                        "(ownership_state=? AND protocol=? AND suppressed_provider_id=?)",
                ),
            )
            assertFalse("Must not materialize LIST SUBQUERY, got: $plan", plan.contains("LIST SUBQUERY"))
        }

    @Test
    @Suppress("LongMethod")
    fun `indexed candidate queries return matching rrn, 48h internal transfer, open mandate, and account rows`() =
        runTest {
            val baseTime = 1_764_000_000_000L
            val hourMs = 60L * 60L * 1000L
            database.passbookDao().upsertSmsMessages(
                (1..6).map { idx -> smsMeta("sms:$idx", baseTime + idx * hourMs) },
            )
            val seededTxns =
                listOf(
                    sampleTxn(
                        id = "txn_rrn",
                        sourceSmsId = "sms:1",
                        accountId = "acct_bank_1234",
                        rrn = "532100001111",
                        occurredAt = baseTime + hourMs,
                    ),
                    sampleTxn(
                        id = "txn_transfer_window",
                        sourceSmsId = "sms:2",
                        accountId = "acct_bank_1234",
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                        accountKind = AccountKind.BANK_ACCOUNT,
                        counterpartyLast4 = "8888",
                        occurredAt = baseTime + 10L * hourMs,
                    ),
                    sampleTxn(
                        id = "txn_transfer_cp_only",
                        sourceSmsId = "sms:3",
                        accountId = "acct_bank_1234",
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                        accountKind = AccountKind.BANK_ACCOUNT,
                        counterpartyLast4 = "9999",
                        occurredAt = baseTime - 120L * hourMs,
                    ),
                    sampleTxn(
                        id = "txn_transfer_card_ignored",
                        sourceSmsId = "sms:4",
                        accountId = "acct_card_9999",
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                        accountKind = AccountKind.RUPAY_CREDIT_CARD,
                        last4 = "9999",
                        counterpartyLast4 = "9999",
                        occurredAt = baseTime + 11L * hourMs,
                    ),
                    sampleTxn(
                        id = "txn_open_mandate",
                        sourceSmsId = "sms:5",
                        accountId = "acct_bank_5678",
                        last4 = "5678",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.OPEN,
                        occurredAt = baseTime + 12L * hourMs,
                    ),
                    sampleTxn(
                        id = "txn_superseded_mandate",
                        sourceSmsId = "sms:6",
                        accountId = "acct_bank_5678",
                        last4 = "5678",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                        occurredAt = baseTime + 13L * hourMs,
                    ),
                )
            repository.persistDerivedLedgerDelta(
                transactions = seededTxns,
                nowMillis = baseTime,
                pruneHiddenSuppressed = false,
            )

            assertEquals(listOf("txn_rrn"), repository.getTransactionsByRrns(listOf("532100001111")).map { it.id })
            assertEquals(
                listOf("txn_transfer_cp_only", "txn_transfer_window"),
                repository
                    .getInternalTransferBankCandidates(
                        deltaTimestampsMillis = listOf(baseTime + 20L * hourMs),
                        counterpartyLast4Values = listOf("9999"),
                    ).map { it.id },
            )
            assertEquals(listOf("txn_open_mandate"), repository.getOpenUpcomingMandates().map { it.id })
            assertEquals(
                listOf("txn_open_mandate", "txn_superseded_mandate"),
                repository.getTransactionsByAccountIds(listOf("acct_bank_5678")).map { it.id },
            )

            val sqliteDb = database.openHelper.writableDatabase
            val rrnPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE rrn IN ('532100001111')",
                )
            assertTrue("Expected rrn index seek, got: $rrnPlan", rrnPlan.contains("index_financial_transactions_rrn"))

            val mandatePlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE state = 'UPCOMING_MANDATE' AND mandateStatus = 'OPEN'",
                )
            assertTrue(
                "Expected state+mandateStatus index seek, got: $mandatePlan",
                mandatePlan.contains("index_financial_transactions_state_mandateStatus"),
            )

            val accountPlan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE accountId IN ('acct_bank_5678')",
                )
            assertTrue(
                "Expected accountId index seek, got: $accountPlan",
                accountPlan.contains("index_financial_transactions_accountId"),
            )
            assertFalse("Must not SCAN financial_transactions for accountId", accountPlan.contains("SCAN financial_transactions"))
        }

    @Test
    @Suppress("LongMethod")
    fun `persistDerivedLedgerDelta writes only changed rows, removes obsolete reminders, and avoids full snapshots`() =
        runTest {
            val t0 = 1_764_000_000_000L
            val t1 = t0 + 60_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    smsMeta("sms:1", t0),
                    smsMeta("sms:2", t0 + 1_000L),
                    smsMeta("sms:3", t1),
                ),
            )
            val acct1 = sampleAccount("acct_1", "1234", balancePaise = 500_000L, lastSmsId = "sms:1", ts = t0)
            val txn1 = sampleTxn("txn_1", "sms:1", "acct_1", occurredAt = t0)
            val txn2 =
                sampleTxn(
                    id = "txn_2",
                    sourceSmsId = "sms:2",
                    accountId = "acct_1",
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                    occurredAt = t0 + 1_000L,
                )
            val rem2 = sampleReminder("rem_2", "sms:2", "txn_2", dueAt = t0 + 86_400_000L)
            repository.persistDerivedLedgerDelta(
                accounts = listOf(acct1),
                transactions = listOf(txn1, txn2),
                reminders = listOf(rem2),
                nowMillis = t0,
                pruneHiddenSuppressed = false,
            )

            val fullSnapshotCalls = AtomicInteger(0)
            val clearCalls = AtomicInteger(0)
            val txnWrites = AtomicInteger(0)
            val accountWrites = AtomicInteger(0)
            val realDao = database.passbookDao()
            val spyDao =
                object : PassbookDao by realDao {
                    override suspend fun syncDerivedDelta(
                        accounts: List<FinancialAccountEntity>,
                        transactions: List<FinancialTransactionEntity>,
                        reminders: List<SmartReminderEntity>,
                        deletedTransactionIds: List<String>,
                        deletedAccountIds: List<String>,
                        deletedReminderIds: List<String>,
                        obsoleteReminderLinkedTransactionIds: List<String>,
                        pruneHiddenSuppressed: Boolean,
                    ) {
                        super.syncDerivedDelta(
                            accounts = accounts,
                            transactions = transactions,
                            reminders = reminders,
                            deletedTransactionIds = deletedTransactionIds,
                            deletedAccountIds = deletedAccountIds,
                            deletedReminderIds = deletedReminderIds,
                            obsoleteReminderLinkedTransactionIds = obsoleteReminderLinkedTransactionIds,
                            pruneHiddenSuppressed = pruneHiddenSuppressed,
                        )
                    }

                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                        fullSnapshotCalls.incrementAndGet()
                        return realDao.getTransactionsSnapshot()
                    }

                    override suspend fun getAccountsSnapshot(): List<FinancialAccountEntity> {
                        fullSnapshotCalls.incrementAndGet()
                        return realDao.getAccountsSnapshot()
                    }

                    override suspend fun getRemindersSnapshot(): List<SmartReminderEntity> {
                        fullSnapshotCalls.incrementAndGet()
                        return realDao.getRemindersSnapshot()
                    }

                    override suspend fun upsertTransactions(transactions: List<FinancialTransactionEntity>) {
                        txnWrites.addAndGet(transactions.size)
                        realDao.upsertTransactions(transactions)
                    }

                    override suspend fun upsertAccounts(accounts: List<FinancialAccountEntity>) {
                        accountWrites.addAndGet(accounts.size)
                        realDao.upsertAccounts(accounts)
                    }
                }
            val spyRepo = OfflinePassbookRepository(spyDao)

            // Delta supersedes txn_2, adds txn_3, updates acct_1, passes unchanged txn_1, and drops obsolete reminder for txn_2
            val supersededTxn2 = txn2.copy(mandateStatus = MandateLifecycleStatus.SUPERSEDED, supersededByTransactionId = "txn_3")
            val txn3 = sampleTxn("txn_3", "sms:3", "acct_1", rrn = "532100009999", occurredAt = t1)
            val updatedAcct1 = acct1.copy(reportedBalancePaise = 490_000L, lastSmsId = "sms:3", lastSmsTimestampMillis = t1)

            spyRepo.persistDerivedLedgerDelta(
                accounts = listOf(updatedAcct1),
                transactions = listOf(txn1, supersededTxn2, txn3),
                reminders = emptyList(),
                obsoleteReminderLinkedTransactionIds = listOf("txn_2"),
                nowMillis = t1,
                pruneHiddenSuppressed = false,
            )

            assertEquals("Delta sync must not load full derived snapshots", 0, fullSnapshotCalls.get())
            assertEquals("Delta sync must not clear derived tables", 0, clearCalls.get())
            assertEquals("Unchanged txn_1 must be skipped; only txn_2 + txn_3 written", 2, txnWrites.get())
            assertEquals("Only updated acct_1 written", 1, accountWrites.get())
            assertEquals(3, realDao.countTransactions())
            assertEquals(0, realDao.countReminders())

            val persistedTxn2 = realDao.getTransactionsByIds(listOf("txn_2")).single()
            assertEquals("Updated transaction must preserve initial createdAt", t0, persistedTxn2.createdAt)
            assertEquals(t1, persistedTxn2.updatedAt)
            assertEquals(MandateLifecycleStatus.SUPERSEDED, persistedTxn2.mandateStatus)

            val persistedAcct1 = realDao.getAccountsByIds(listOf("acct_1")).single()
            assertEquals("Updated account must preserve initial createdAt", t0, persistedAcct1.createdAt)
            assertEquals(490_000L, persistedAcct1.reportedBalancePaise)
        }

    @Test
    @Suppress("LongMethod")
    fun `getReconcilableUpcomingMandates returns OPEN and unsuperseded EXPIRED mandates using composite index`() =
        runTest {
            val baseTime = 1_764_000_000_000L
            val hourMs = 60L * 60L * 1000L
            database.passbookDao().upsertSmsMessages(
                (1..4).map { idx -> smsMeta("sms:m$idx", baseTime + idx * hourMs) },
            )
            val txns =
                listOf(
                    sampleTxn(
                        id = "txn_open",
                        sourceSmsId = "sms:m1",
                        accountId = "acct_1",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.OPEN,
                        occurredAt = baseTime + hourMs,
                    ),
                    sampleTxn(
                        id = "txn_expired_unsuperseded",
                        sourceSmsId = "sms:m2",
                        accountId = "acct_1",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.EXPIRED,
                        occurredAt = baseTime + 2 * hourMs,
                    ),
                    sampleTxn(
                        id = "txn_expired_superseded",
                        sourceSmsId = "sms:m3",
                        accountId = "acct_1",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.EXPIRED,
                        occurredAt = baseTime + 3 * hourMs,
                    ).copy(supersededByTransactionId = "txn_settled_1"),
                    sampleTxn(
                        id = "txn_superseded",
                        sourceSmsId = "sms:m4",
                        accountId = "acct_1",
                        state = FinancialTransactionState.UPCOMING_MANDATE,
                        mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                        occurredAt = baseTime + 4 * hourMs,
                    ).copy(supersededByTransactionId = "txn_settled_2"),
                )
            repository.persistDerivedLedgerDelta(
                transactions = txns,
                nowMillis = baseTime,
                pruneHiddenSuppressed = false,
            )

            assertEquals(listOf("txn_open"), repository.getOpenUpcomingMandates().map { it.id })
            assertEquals(
                listOf("txn_open", "txn_expired_unsuperseded"),
                repository.getReconcilableUpcomingMandates().map { it.id },
            )
            assertEquals(
                baseTime + 4 * hourMs,
                repository.getMaxPersistedTransactionTimestampMillis(),
            )
            assertEquals(
                baseTime + 2 * hourMs,
                repository.getMaxPersistedTransactionTimestampMillis(excludeSourceSmsIds = listOf("sms:m3", "sms:m4")),
            )

            val sqliteDb = database.openHelper.writableDatabase
            val plan =
                explainQueryPlan(
                    sqliteDb,
                    "SELECT * FROM financial_transactions " +
                        "WHERE state = 'UPCOMING_MANDATE' " +
                        "AND mandateStatus IN ('OPEN', 'EXPIRED') " +
                        "AND (mandateStatus = 'OPEN' OR supersededByTransactionId IS NULL)",
                )
            assertTrue(
                "Expected state+mandateStatus index seek, got: $plan",
                plan.contains("index_financial_transactions_state_mandateStatus"),
            )
            assertFalse("Must not SCAN financial_transactions, got: $plan", plan.contains("SCAN financial_transactions"))
        }

    /**
     * Wave D2 scope boundary: protects existing `app` module batch callers from overwriting
     * reconciled `financial_accounts` rows until the follow-up `app` PR wires
     * `persistDerivedLedger = false` in `SqlCipherTelephonySmsBatchIngestor`.
     */
    @Test
    fun `syncDerivedSnapshot with clearExistingDerived false does not overwrite existing financial_accounts`() =
        runTest {
            val t1 = 1_764_000_000_000L
            val t2 = t1 + 3_600_000L
            val t3 = t2 + 3_600_000L
            database.passbookDao().upsertSmsMessages(
                listOf(smsMeta("sms:1", t1), smsMeta("sms:2", t2), smsMeta("sms:3", t3)),
            )
            val reconciledAccount =
                sampleAccount(
                    accountId = "acct_1",
                    last4 = "1234",
                    balancePaise = 500_000L,
                    lastSmsId = "sms:2",
                    ts = t2,
                )
            repository.persistDerivedLedgerDelta(
                accounts = listOf(reconciledAccount),
                transactions = listOf(sampleTxn("txn_2", "sms:2", "acct_1", occurredAt = t2)),
                nowMillis = t2,
                pruneHiddenSuppressed = false,
            )

            // Unreconciled single-batch write with an older timestamp and stale balance must NOT overwrite acct_1
            val olderSingleBatchAccount =
                FinancialAccountEntity(
                    accountId = "acct_1",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = t1,
                    lastSmsId = "sms:1",
                    createdAt = t3,
                    updatedAt = t3,
                )
            database.passbookDao().syncDerivedSnapshot(
                messages = emptyList(),
                accounts = listOf(olderSingleBatchAccount),
                transactions = emptyList(),
                reminders = emptyList(),
                clearExistingDerived = false,
                pruneHiddenSuppressed = false,
            )

            val persisted = database.passbookDao().getAccountsByIds(listOf("acct_1")).single()
            assertEquals("Existing account balance must be preserved", 500_000L, persisted.reportedBalancePaise)
            assertEquals("Existing account lastSmsTimestampMillis must not regress", t2, persisted.lastSmsTimestampMillis)
            assertEquals("Existing account lastSmsId must be preserved", "sms:2", persisted.lastSmsId)
        }

    @Test
    @Suppress("LongMethod")
    fun `applyAddedEligibleSms with wired VaultMembershipResolver ignores vaulted senders without tombstones and persists public SMS`() =
        runTest {
            val baseTime = 1_764_500_000_000L
            val vaultResolver =
                VaultMembershipResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    appMetadataDao = database.appMetadataDao(),
                )
            val vaultAwareRepo =
                OfflinePassbookRepository(
                    dao = database.passbookDao(),
                    vaultMembershipResolver = vaultResolver,
                )
            val coordinator =
                PassbookIncrementalDeltaCoordinator(
                    passbookRepository = vaultAwareRepo,
                    ledgerEngine = PassbookLedgerEngine(),
                )

            val vaultedThreadSender = "+91 98765 43210"
            val preRegVaultSender = "+91 91234 56789"
            val publicBankSender = "AD-HDFCBK-T"

            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:501",
                        senderAddress = vaultedThreadSender,
                        previewBody = "Rs. 900.00 debited from HDFC Bank A/c XX4321 to MerchantA Ref 532100005001",
                        timestampEpochMillis = baseTime + 1_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = baseTime + 1_000L,
                        updatedAt = baseTime + 1_000L,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:502",
                        senderAddress = preRegVaultSender,
                        previewBody = "Rs. 750.00 debited from HDFC Bank A/c XX6789 to MerchantB Ref 532100005002",
                        timestampEpochMillis = baseTime + 2_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = baseTime + 2_000L,
                        updatedAt = baseTime + 2_000L,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:503",
                        senderAddress = publicBankSender,
                        previewBody = "Rs. 500.00 debited from HDFC Bank A/c XX1234 to StoreC Ref 532100005003",
                        timestampEpochMillis = baseTime + 3_000L,
                        simSlot = 0,
                        category = "TRANSACTIONS",
                        createdAt = baseTime + 3_000L,
                        updatedAt = baseTime + 3_000L,
                    ),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    auditRecord("sms:501", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("sms:502", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                    auditRecord("sms:503", passbookEligible = true, phishingFlagged = false, evaluatedAt = baseTime),
                ),
            )
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 42L,
                    normalizedAddressKey = SenderAddressNormalizer.DEFAULT.normalize(vaultedThreadSender),
                    lockedAtMillis = baseTime,
                ),
            )
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            assertTrue(
                preRegStore
                    .registerContact(
                        rawAddress = preRegVaultSender,
                        displayName = "Vault Contact",
                        nowMillis = baseTime,
                    ).isSuccess,
            )

            // Vaulted-only batch without tombstones must return NoOp and persist nothing.
            val vaultedOnlyResult =
                coordinator.applyAddedEligibleSms(
                    addedSmsIds = listOf("sms:501", "sms:502"),
                    existingAccounts = emptyList(),
                    nowMs = baseTime + 10_000L,
                )
            assertEquals(PassbookIncrementalDeltaResult.NoOp, vaultedOnlyResult)
            assertTrue(database.passbookDao().getTransactionsSnapshot().isEmpty())

            // Mixed batch must ignore both vaulted senders while persisting the public financial SMS.
            val mixedResult =
                coordinator.applyAddedEligibleSms(
                    addedSmsIds = listOf("sms:501", "sms:502", "sms:503"),
                    existingAccounts = emptyList(),
                    nowMs = baseTime + 20_000L,
                )
            assertTrue("Expected Applied result for mixed batch, got $mixedResult", mixedResult is PassbookIncrementalDeltaResult.Applied)
            val persistedTxns = database.passbookDao().getTransactionsSnapshot()
            assertEquals(listOf("sms:503"), persistedTxns.map { it.sourceSmsId })
        }

    private fun smsMeta(
        smsId: String,
        timestampMillis: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = "AD-HDFCBK-T",
            previewBody = "Alert for $smsId",
            timestampEpochMillis = timestampMillis,
            simSlot = 0,
            category = "TRANSACTIONS",
            createdAt = timestampMillis,
            updatedAt = timestampMillis,
        )

    private fun auditRecord(
        messageId: String,
        passbookEligible: Boolean,
        phishingFlagged: Boolean,
        evaluatedAt: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = "TRANSACTIONS",
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.9,
            promotionScore = 0.0,
            confidence = 0.95,
            traiSuffix = "T",
            traiPriorWeight = 1.0,
            winningRuleId = "rule-1",
            rulePackVersion = "v1",
            normalizedTemplateHash = "hash",
            phishingFlagged = phishingFlagged,
            passbookEligible = passbookEligible,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = evaluatedAt,
        )

    private fun sampleAccount(
        accountId: String,
        last4: String,
        balancePaise: Long,
        lastSmsId: String,
        ts: Long,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Bank ··$last4",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = last4,
            reportedBalancePaise = balancePaise,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = ts,
            lastSmsId = lastSmsId,
        )

    @Suppress("LongParameterList")
    private fun sampleTxn(
        id: String,
        sourceSmsId: String,
        accountId: String,
        state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
        accountKind: AccountKind = AccountKind.BANK_ACCOUNT,
        last4: String = "1234",
        counterpartyLast4: String? = null,
        rrn: String? = null,
        occurredAt: Long = 1_764_000_000_000L,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = sourceSmsId,
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = accountKind,
            last4 = last4,
            counterpartyLast4 = counterpartyLast4,
            state = state,
            mandateStatus = mandateStatus,
            rrn = rrn,
            merchantRaw = "MERCHANT",
            merchantNormalized = "merchant",
            merchantDisplayName = "Merchant",
            amountPaise = 10_000L,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            confidence = 0.95f,
        )

    private fun sampleReminder(
        reminderId: String,
        sourceSmsId: String,
        linkedTransactionId: String,
        dueAt: Long,
    ): SmartReminderItem =
        SmartReminderItem(
            reminderId = reminderId,
            sourceSmsId = sourceSmsId,
            linkedTransactionId = linkedTransactionId,
            title = "AutoPay ₹100",
            provider = "Netflix",
            amountPaise = 10_000L,
            dueAtEpochMillis = dueAt,
            umnOrMandateRef = "UMN123",
            accountLast4 = "1234",
            state = ReminderLifecycleState.ACTIVE,
        )

    private fun explainQueryPlan(
        db: SupportSQLiteDatabase,
        sql: String,
    ): String {
        val details = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailCol = cursor.getColumnIndex("detail")
            val index = if (detailCol >= 0) detailCol else cursor.columnCount - 1
            while (cursor.moveToNext()) {
                details +=
                    cursor
                        .getString(index)
                        .replace("SEARCH TABLE ", "SEARCH ")
                        .replace("SCAN TABLE ", "SCAN ")
            }
        }
        return details.joinToString(separator = " | ")
    }
}
