package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class WaveN208SelfTransferUnlinkViewModelTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "n208-main") }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val bgExecutor = Executors.newSingleThreadExecutor { Thread(it, "n208-bg") }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        Dispatchers.resetMain()
        database.close()
        mainDispatcher.close()
        mainExecutor.shutdownNow()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    @Test
    @Suppress("LongMethod")
    fun `reclassifying persisted bank self-transfer restores paired credit leg and updates income`() =
        runBlocking {
            val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 10, 0)
            val debitSms =
                PassbookSmsRecord(
                    smsId = "sms:2081",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 12,000.00 debited from HDFC Bank A/c XX1234 to SBI Self via UPI. " +
                            "UPI Ref 631400112233. Avl Bal: INR 88,000.00.",
                    timestampEpochMillis = baseTime,
                )
            val creditSms =
                PassbookSmsRecord(
                    smsId = "sms:2082",
                    senderAddress = "VM-SBIINB-T",
                    body =
                        "INR 12,000.00 credited to SBI A/c XX5678 via UPI. " +
                            "UPI Ref 631400112233. Avl Bal: INR 62,000.00.",
                    timestampEpochMillis = baseTime + 60_000L,
                )
            val engine = PassbookLedgerEngine()
            seedPairedLedger(engine, listOf(debitSms, creditSms), refTime = baseTime + 3_600_000L)

            // Verify only visible debit row is persisted in financial_transactions initially
            val initialPersisted = repository.getTransactionsSnapshot()
            assertEquals(1, initialPersisted.size)
            assertEquals("sms:2082", initialPersisted.single().pairedSourceSmsId)

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = baseTime + 3_600_000L,
                    engine = engine,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                ).also(viewModelTeardown::track)
            val initialState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.summary.allTransactions.size == 1 }
                }
            val pairedDebit = initialState.summary.allTransactions.single()
            assertEquals(0L, initialState.summary.netSpendPaise)
            assertEquals(0L, initialState.summary.totalIncomePaise)

            viewModel.applyTransactionOverride(
                transactionId = pairedDebit.id,
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = null,
            )

            val updatedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.summary.allTransactions.size == 2 &&
                            state.summary.totalIncomePaise == 1_200_000L
                    }
                }
            assertEquals(1_200_000L, updatedState.summary.netSpendPaise)
            assertEquals(1_200_000L, updatedState.summary.totalIncomePaise)

            val persistedAfter = awaitPersistedTransactionsCount(expectedCount = 2)
            val persistedDebit = persistedAfter.first { it.sourceSmsId == "sms:2081" }
            val persistedCredit = persistedAfter.first { it.sourceSmsId == "sms:2082" }
            assertEquals(FinancialTransactionState.POSTED_EXPENSE, persistedDebit.state)
            assertEquals(TransactionDirection.DEBIT, persistedDebit.direction)
            assertNull(persistedDebit.pairedSourceSmsId)
            assertNull(persistedDebit.counterpartyAccountId)
            assertNull(persistedDebit.counterpartyLast4)
            assertTrue(persistedDebit.userOverridden)

            assertEquals(FinancialTransactionState.POSTED_EXPENSE, persistedCredit.state)
            assertEquals(TransactionDirection.CREDIT, persistedCredit.direction)
            assertNull(persistedCredit.pairedSourceSmsId)
            assertNull(persistedCredit.counterpartyAccountId)
            assertNull(persistedCredit.counterpartyLast4)
        }

    @Test
    @Suppress("LongMethod")
    fun `reclassifying cross-month bank self-transfer restores next-month paired credit SMS`() =
        runBlocking {
            val nov30Time = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 23, 30)
            val dec1Time = SamplePassbookCorpus.istEpochMillis(2026, 12, 1, 0, 15)
            val debitSms =
                PassbookSmsRecord(
                    smsId = "sms:2091",
                    senderAddress = "AD-HDFCBK-T",
                    body =
                        "INR 8,000.00 debited from HDFC Bank A/c XX1234 to SBI Self via UPI. " +
                            "UPI Ref 633000112233. Avl Bal: INR 80,000.00.",
                    timestampEpochMillis = nov30Time,
                )
            val creditSms =
                PassbookSmsRecord(
                    smsId = "sms:2092",
                    senderAddress = "VM-SBIINB-T",
                    body =
                        "INR 8,000.00 credited to SBI A/c XX5678 via UPI. " +
                            "UPI Ref 633000112233. Avl Bal: INR 70,000.00.",
                    timestampEpochMillis = dec1Time,
                )
            val engine = PassbookLedgerEngine()
            seedPairedLedger(engine, listOf(debitSms, creditSms), refTime = dec1Time + 3_600_000L)

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = nov30Time,
                    engine = engine,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                ).also(viewModelTeardown::track)
            viewModel.setReferenceTime(nov30Time, monthLabelOverride = "Nov 2026")
            val novState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.summary.monthLabel == "Nov 2026" &&
                            it.summary.allTransactions.any { txn -> txn.sourceSmsId == "sms:2091" }
                    }
                }
            val pairedDebit = novState.summary.allTransactions.first { it.sourceSmsId == "sms:2091" }

            viewModel.applyTransactionOverride(
                transactionId = pairedDebit.id,
                newState = FinancialTransactionState.POSTED_EXPENSE,
                newMerchantName = null,
            )

            val persistedAfter = awaitPersistedTransactionsCount(expectedCount = 2)
            assertTrue(persistedAfter.any { it.sourceSmsId == "sms:2092" && it.direction == TransactionDirection.CREDIT })

            viewModel.setReferenceTime(dec1Time, monthLabelOverride = "Dec 2026")
            val decState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.summary.monthLabel == "Dec 2026" &&
                            it.summary.totalIncomePaise == 800_000L
                    }
                }
            assertEquals(800_000L, decState.summary.totalIncomePaise)
        }

    @Test
    @Suppress("LongMethod")
    fun `reclassifying skips credit restoration safely when paired SMS is absent vaulted trashed or ineligible`() =
        runBlocking {
            val baseTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 18, 10, 0)
            val engine = PassbookLedgerEngine()

            // Verify all 4 suppression / ineligibility cases
            val cases = listOf("absent", "vaulted", "trashed", "ineligible")
            for ((idx, mode) in cases.withIndex()) {
                val debitId = "sms:${3001 + idx * 10}"
                val creditProviderId = 3002L + idx * 10L
                val creditId = "sms:$creditProviderId"
                val rrn = "63180011223$idx"
                val debitSms =
                    PassbookSmsRecord(
                        smsId = debitId,
                        senderAddress = "AD-HDFCBK-T",
                        body =
                            "INR 5,000.00 debited from HDFC Bank A/c XX1234 to SBI Self via UPI. " +
                                "UPI Ref $rrn. Avl Bal: INR 50,000.00.",
                        timestampEpochMillis = baseTime + idx * 600_000L,
                    )
                val creditSms =
                    PassbookSmsRecord(
                        smsId = creditId,
                        senderAddress = "VM-SBIINB-T",
                        body =
                            "INR 5,000.00 credited to SBI A/c XX5678 via UPI. " +
                                "UPI Ref $rrn. Avl Bal: INR 35,000.00.",
                        timestampEpochMillis = baseTime + idx * 600_000L + 60_000L,
                    )

                database.clearAllTables()
                seedPairedLedger(
                    engine = engine,
                    messages = listOf(debitSms, creditSms),
                    refTime = baseTime + 3_600_000L,
                    creditPassbookEligible = mode != "ineligible",
                )
                when (mode) {
                    "absent" -> database.passbookDao().deleteSmsMessagesByIds(listOf(creditId))
                    "vaulted" -> insertSuppressionTombstone(creditProviderId, MessageStorageState.VAULT_OWNED, baseTime)
                    "trashed" -> insertSuppressionTombstone(creditProviderId, MessageStorageState.TRASH_OWNED, baseTime)
                }

                val viewModel =
                    PassbookViewModel(
                        initialReferenceTimeMillis = baseTime + 3_600_000L,
                        engine = engine,
                        repository = repository,
                        defaultDispatcher = bgDispatcher,
                        ioDispatcher = bgDispatcher,
                    ).also(viewModelTeardown::track)
                val initialState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { it.summary.allTransactions.size == 1 }
                    }
                val pairedDebit = initialState.summary.allTransactions.single()

                viewModel.applyTransactionOverride(
                    transactionId = pairedDebit.id,
                    newState = FinancialTransactionState.POSTED_EXPENSE,
                    newMerchantName = null,
                )

                val updatedState =
                    withTimeout(5_000L) {
                        viewModel.uiState.first { state ->
                            state.summary.allTransactions.any {
                                it.id == pairedDebit.id && it.state == FinancialTransactionState.POSTED_EXPENSE
                            }
                        }
                    }
                assertEquals("Mode=$mode must not fabricate a credit row", 1, updatedState.summary.allTransactions.size)
                assertEquals(500_000L, updatedState.summary.netSpendPaise)
                assertEquals(0L, updatedState.summary.totalIncomePaise)

                val persisted =
                    withTimeout(5_000L) {
                        var rows = repository.getTransactionsSnapshot()
                        while (rows.firstOrNull { it.id == pairedDebit.id }?.state != FinancialTransactionState.POSTED_EXPENSE) {
                            delay(25L)
                            rows = repository.getTransactionsSnapshot()
                        }
                        rows
                    }
                assertEquals("Mode=$mode must persist only the unlinked debit row", 1, persisted.size)
                assertNull(persisted.single().pairedSourceSmsId)
            }
        }

    private suspend fun seedPairedLedger(
        engine: PassbookLedgerEngine,
        messages: List<PassbookSmsRecord>,
        refTime: Long,
        creditPassbookEligible: Boolean = true,
    ) {
        val summary =
            engine.processCorpus(
                messages = messages,
                referenceTimeEpochMillis = refTime,
                alreadyGated = true,
            )
        repository.persistComputedLedger(
            messages = messages,
            summary = summary,
            nowMillis = refTime,
            clearExistingDerived = true,
        )
        database.classificationAuditDao().upsertAll(
            messages.mapIndexed { idx, sms ->
                ClassificationAuditEntity(
                    messageId = sms.smsId,
                    category = "TRANSACTIONS",
                    customFolderName = null,
                    labelsCsv = "BANK_ALERT",
                    transactionScore = 0.95,
                    promotionScore = 0.02,
                    confidence = 0.95,
                    traiSuffix = "T",
                    traiPriorWeight = 0.8,
                    winningRuleId = "rule-bank",
                    rulePackVersion = "1.0",
                    normalizedTemplateHash = "hash-${sms.smsId}",
                    phishingFlagged = false,
                    passbookEligible = if (idx == 1) creditPassbookEligible else true,
                    visibleInAllMessages = true,
                    evaluatedAtEpochMs = refTime,
                )
            },
        )
    }

    private suspend fun insertSuppressionTombstone(
        providerId: Long,
        state: MessageStorageState,
        nowMillis: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = providerId,
                    address = "VM-SBIINB-T",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = state,
                    timestampMillis = nowMillis,
                    isRead = true,
                    displayTitle = "VM-SBIINB-T",
                    previewSummary = "Suppressed credit SMS",
                    createdAtMillis = nowMillis,
                    updatedAtMillis = nowMillis,
                ),
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = providerId,
                suppressedProviderUri = "content://sms/$providerId",
                envelopeFingerprint = "fp-$providerId",
                ownershipState = state,
                createdAtMillis = nowMillis,
            ),
        )
    }

    private suspend fun awaitPersistedTransactionsCount(expectedCount: Int): List<FinancialTransaction> =
        withTimeout(5_000L) {
            var rows = repository.getTransactionsSnapshot()
            while (rows.size != expectedCount) {
                delay(25L)
                rows = repository.getTransactionsSnapshot()
            }
            rows
        }
}
