package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassbookIncrementalLedgerTest {
    @Test
    fun `processIncrementalSms matches full processCorpus output across 15-SMS benchmark corpus`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

        val fullEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            fullEngine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )

        val incrementalEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        var runningSummary =
            incrementalEngine.processCorpus(
                messages = corpus.take(1),
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        for (i in 1 until corpus.size) {
            runningSummary =
                incrementalEngine.processIncrementalSms(
                    previousSummary = runningSummary,
                    newMessages = listOf(corpus[i]),
                    referenceTimeEpochMillis = refTime,
                    monthLabelOverride = "Nov 2026",
                )
        }

        assertEquals(expected.netSpendPaise, runningSummary.netSpendPaise)
        assertEquals(expected.settledExpenseCount, runningSummary.settledExpenseCount)
        assertEquals(expected.excludedMandateCapPaise, runningSummary.excludedMandateCapPaise)
        assertEquals(
            expected.expiredMandates.sumOf { it.amountPaise },
            runningSummary.expiredMandates.sumOf { it.amountPaise },
        )
        assertEquals(expected.expiredMandates.size, runningSummary.expiredMandates.size)
        assertEquals(expected.allTransactions.size, runningSummary.allTransactions.size)

        val expectedBySource = expected.allTransactions.associateBy { it.sourceSmsId }
        val actualBySource = runningSummary.allTransactions.associateBy { it.sourceSmsId }
        assertEquals(expectedBySource.keys, actualBySource.keys)
        for ((smsId, expectedTx) in expectedBySource) {
            val actualTx = requireNotNull(actualBySource[smsId])
            assertEquals("State mismatch for $smsId", expectedTx.state, actualTx.state)
            assertEquals("Amount mismatch for $smsId", expectedTx.amountPaise, actualTx.amountPaise)
            assertEquals("Mandate status mismatch for $smsId", expectedTx.mandateStatus, actualTx.mandateStatus)
            assertEquals("Spend flag mismatch for $smsId", expectedTx.countsTowardMonthlySpend, actualTx.countsTowardMonthlySpend)
        }

        val expectedBank = expected.accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        val actualBank = runningSummary.accounts.first { it.accountKind == AccountKind.BANK_ACCOUNT }
        assertEquals(expectedBank.reportedBalancePaise, actualBank.reportedBalancePaise)

        val expectedCard = expected.accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        val actualCard = runningSummary.accounts.first { it.accountKind == AccountKind.RUPAY_CREDIT_CARD }
        assertEquals(expectedCard.cycleUpiSpendPaise, actualCard.cycleUpiSpendPaise)
        assertEquals(expectedCard.availableCreditLimitPaise, actualCard.availableCreditLimitPaise)
    }

    @Test
    fun `processIncrementalSms applies user overrides consistently with processCorpus`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
        val baseEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val initialFull =
            baseEngine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        val sms03TxId = initialFull.allTransactions.first { it.sourceSmsId == "SMS-03" }.id
        val overrides =
            mapOf(
                sms03TxId to
                    UserTransactionOverride(
                        transactionId = sms03TxId,
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = "Manual Transfer",
                        updatedAtEpochMillis = refTime,
                    ),
            )

        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            engine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )

        val base =
            engine.processCorpus(
                messages = corpus.dropLast(3),
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )
        val incremental =
            engine.processIncrementalSms(
                existingTransactions = base.allTransactions,
                newMessages = corpus.takeLast(3),
                referenceTimeEpochMillis = refTime,
                userOverrides = overrides,
                monthLabelOverride = "Nov 2026",
            )

        assertEquals(expected.netSpendPaise, incremental.netSpendPaise)
        assertEquals(expected.settledExpenseCount, incremental.settledExpenseCount)
    }

    @Test
    fun `extraction memoization cache populates per-SMS entries and resets on clearExtractionCache`() {
        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

        assertEquals(0, engine.extractionCacheSize())

        engine.processCorpus(corpus.take(14), referenceTimeEpochMillis = refTime)
        assertEquals(14, engine.extractionCacheSize())

        // Appending 1 new SMS adds only 1 entry to the cache
        engine.processCorpus(corpus, referenceTimeEpochMillis = refTime)
        assertEquals(15, engine.extractionCacheSize())

        // Clearing cache empties it cleanly
        engine.clearExtractionCache()
        assertEquals(0, engine.extractionCacheSize())

        val extraRecord =
            PassbookSmsRecord(
                smsId = "SMS-CACHE-CHECK",
                senderAddress = "VM-HDFCBK",
                body = "Rs.250.00 debited from A/c XX4321 on 28-11-26 to SWIGGY. UPI Ref 999888777666.",
                timestampEpochMillis = refTime - 60_000L,
            )
        val singleSummary = engine.processCorpus(listOf(extraRecord), referenceTimeEpochMillis = refTime)
        assertEquals(1, engine.extractionCacheSize())
        assertTrue(singleSummary.allTransactions.isNotEmpty())
    }

    @Test
    @Suppress("LongMethod")
    fun `extractDeltaCandidates and reconcileIncrementalDelta match full processCorpus across 15-SMS benchmark corpus`() {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus().sortedBy { it.timestampEpochMillis }
        val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS

        val fullEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            fullEngine.processCorpus(
                messages = corpus,
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )

        val deltaEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val initialSummary =
            deltaEngine.processCorpus(
                messages = corpus.take(1),
                referenceTimeEpochMillis = corpus.first().timestampEpochMillis,
                monthLabelOverride = "Nov 2026",
            )
        val persistedTransactions = LinkedHashMap(initialSummary.allTransactions.associateBy { it.id })
        val persistedAccounts = LinkedHashMap(initialSummary.accounts.associateBy { it.accountId })
        val persistedReminders = LinkedHashMap(initialSummary.syncedReminders.associateBy { it.reminderId })

        for (i in 1 until corpus.size) {
            val sms = corpus[i]
            val extraction = deltaEngine.extractDeltaCandidates(listOf(sms), alreadyGated = false)
            if (extraction.extractedTransactions.isEmpty()) continue

            val candidates = selectIncrementalCandidates(persistedTransactions.values, extraction)
            val affectedAccountIds =
                (extraction.affectedAccountIds + candidates.map { it.accountId }).toSet()
            val accountTxns = persistedTransactions.values.filter { it.accountId in affectedAccountIds }
            val stepRefTime = if (i == corpus.lastIndex) refTime else sms.timestampEpochMillis

            val delta =
                deltaEngine.reconcileIncrementalDelta(
                    extractedTransactions = extraction.extractedTransactions,
                    reconciliationCandidates = candidates,
                    existingAccountTransactions = accountTxns,
                    existingAccounts = persistedAccounts.values.toList(),
                    referenceTimeEpochMillis = stepRefTime,
                )

            applyLedgerDeltaToMaps(delta, persistedTransactions, persistedAccounts, persistedReminders)
        }

        val expectedById = expected.allTransactions.associateBy { it.id }
        assertEquals(expectedById.keys, persistedTransactions.keys)
        for ((id, expectedTxn) in expectedById) {
            assertEquals("Transaction mismatch for $id", expectedTxn, persistedTransactions[id])
        }

        val expectedAccountsById = expected.accounts.associateBy { it.accountId }
        assertEquals(expectedAccountsById.keys, persistedAccounts.keys)
        for ((accountId, expectedAccount) in expectedAccountsById) {
            assertEquals("Account mismatch for $accountId", expectedAccount, persistedAccounts[accountId])
        }

        val expectedRemindersById = expected.syncedReminders.associateBy { it.reminderId }
        assertEquals(expectedRemindersById.keys, persistedReminders.keys)
        for ((reminderId, expectedReminder) in expectedRemindersById) {
            assertEquals("Reminder mismatch for $reminderId", expectedReminder, persistedReminders[reminderId])
        }
    }

    private fun selectIncrementalCandidates(
        persisted: Collection<com.mysmsapp.privatesms.core.model.FinancialTransaction>,
        extraction: PassbookDeltaExtraction,
    ): List<com.mysmsapp.privatesms.core.model.FinancialTransaction> {
        val rrnCandidates = persisted.filter { it.rrn != null && it.rrn in extraction.rrns }
        val transferCandidates =
            if (extraction.cardBillReceiptTimestampsMillis.isNotEmpty()) {
                persisted.filter { txn ->
                    txn.state == FinancialTransactionState.INTERNAL_TRANSFER &&
                        txn.accountKind == AccountKind.BANK_ACCOUNT &&
                        (
                            extraction.cardBillReceiptTimestampsMillis.any { ts ->
                                kotlin.math.abs(txn.occurredAtEpochMillis - ts) <= PassbookLedgerEngine.FORTY_EIGHT_HOURS_MS
                            } ||
                                txn.counterpartyLast4 in extraction.cardBillReceiptLast4Values
                        )
                }
            } else {
                emptyList()
            }
        val bankSelfTransferCandidates =
            if (extraction.bankSelfTransferTimestampsMillis.isNotEmpty()) {
                persisted.filter { txn ->
                    txn.state == FinancialTransactionState.POSTED_EXPENSE &&
                        txn.accountKind == AccountKind.BANK_ACCOUNT &&
                        txn.pairedSourceSmsId == null &&
                        extraction.bankSelfTransferTimestampsMillis.any { ts ->
                            kotlin.math.abs(txn.occurredAtEpochMillis - ts) <= PassbookLedgerEngine.TWENTY_FOUR_HOURS_MS
                        }
                }
            } else {
                emptyList()
            }
        val openMandates =
            persisted.filter {
                it.state == FinancialTransactionState.UPCOMING_MANDATE &&
                    it.mandateStatus == com.mysmsapp.privatesms.core.model.MandateLifecycleStatus.OPEN
            }
        return (rrnCandidates + transferCandidates + bankSelfTransferCandidates + openMandates).distinctBy { it.id }
    }

    private fun applyLedgerDeltaToMaps(
        delta: PassbookLedgerDelta,
        persistedTransactions: MutableMap<String, com.mysmsapp.privatesms.core.model.FinancialTransaction>,
        persistedAccounts: MutableMap<String, com.mysmsapp.privatesms.core.model.FinancialAccountRef>,
        persistedReminders: MutableMap<String, com.mysmsapp.privatesms.core.model.SmartReminderItem>,
    ) {
        for (txnId in delta.deletedTransactionIds) {
            persistedTransactions.remove(txnId)
        }
        for (txn in delta.upsertedTransactions) {
            persistedTransactions[txn.id] = txn
        }
        for (accountId in delta.deletedAccountIds) {
            persistedAccounts.remove(accountId)
        }
        for (account in delta.upsertedAccounts) {
            persistedAccounts[account.accountId] = account
        }
        for (linkedTxnId in delta.obsoleteReminderLinkedTransactionIds) {
            persistedReminders.values.removeAll { it.linkedTransactionId == linkedTxnId }
        }
        for (reminder in delta.upsertedReminders) {
            persistedReminders[reminder.reminderId] = reminder
        }
    }

    @Test
    fun `requiresFullRebuildForOutOfOrderDelta catches out-of-order mandates even when account timestamps are pre-mutated`() {
        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val baseTime = 1_793_500_000_000L
        val hourMs = 60L * 60L * 1000L
        val mandateRecord =
            PassbookSmsRecord(
                smsId = "sms:late-mandate",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                        "for Netflix AutoPay mandate. UMN: nf456@hdfcbank.",
                timestampEpochMillis = baseTime + hourMs,
            )
        val extraction = engine.extractDeltaCandidates(listOf(mandateRecord), alreadyGated = true)
        val mandateTxn = extraction.extractedTransactions.single()

        // 1. Even if a pre-mutated account timestamp was overwritten to match the mandate's own timestamp,
        //    the 2-arg guard (<=) still forces a full rebuild.
        assertTrue(
            engine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = listOf(mandateTxn),
                maxPersistedTimestampMillis = mandateTxn.occurredAtEpochMillis,
            ),
        )

        // 2. Account-aware overload with pre-mutated account (lastSmsId == mandateTxn.sourceSmsId)
        //    forces a full rebuild instead of trusting the mutated account timestamp.
        val preMutatedAccount =
            com.mysmsapp.privatesms.core.model.FinancialAccountRef(
                accountId = mandateTxn.accountId,
                institution = mandateTxn.institution,
                displayName = "${mandateTxn.institution} ··${mandateTxn.last4}",
                accountKind = mandateTxn.accountKind,
                last4 = mandateTxn.last4,
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = mandateTxn.occurredAtEpochMillis - 1_000L,
                lastSmsId = mandateTxn.sourceSmsId,
            )
        assertTrue(
            engine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = listOf(mandateTxn),
                persistedAccounts = listOf(preMutatedAccount),
            ),
        )

        // 3. Authoritative maxPersistedTransactionTimestampMillis (from financial_transactions)
        //    triggers rebuild for out-of-order mandates even when account watermark lags behind,
        //    and returns false for normal strictly newer in-order mandates.
        assertTrue(
            engine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = listOf(mandateTxn),
                persistedAccounts = listOf(preMutatedAccount.copy(lastSmsId = "sms:older", lastSmsTimestampMillis = baseTime)),
                maxPersistedTransactionTimestampMillis = baseTime + 5 * hourMs,
            ),
        )
        assertEquals(
            false,
            engine.requiresFullRebuildForOutOfOrderDelta(
                extractedTransactions = listOf(mandateTxn),
                persistedAccounts = listOf(preMutatedAccount.copy(lastSmsId = "sms:older", lastSmsTimestampMillis = baseTime)),
                maxPersistedTransactionTimestampMillis = baseTime,
            ),
        )
    }

    @Test
    fun `reconcileIncrementalDelta prunes phantom account when duplicate UPI debit merges into bank debit`() {
        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val baseTime = 1_793_500_000_000L
        val bankSms =
            PassbookSmsRecord(
                smsId = "sms:bank-1",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "INR 1,200.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                        "UPI Ref 634011220099. Avl Bal: INR 50,000.00.",
                timestampEpochMillis = baseTime,
            )
        val upiAppSms =
            PassbookSmsRecord(
                smsId = "sms:gpay-1",
                senderAddress = "QP-GPAYIN-S",
                body = "You paid INR 1,200.00 to Swiggy via UPI. UPI Ref 634011220099.",
                timestampEpochMillis = baseTime + 60_000L,
            )

        val initialSummary = engine.processCorpus(listOf(bankSms), referenceTimeEpochMillis = baseTime, alreadyGated = true)
        val bankTxn = initialSummary.allTransactions.single()
        val bankAccount = initialSummary.accounts.single()

        val extraction = engine.extractDeltaCandidates(listOf(upiAppSms), alreadyGated = true)
        val upiTxn = extraction.extractedTransactions.single()
        assertTrue("Expected distinct accountId for unmerged UPI app SMS", upiTxn.accountId != bankAccount.accountId)

        // Simulate a phantom account previously persisted for the unmerged UPI app debit
        val phantomUpiAccount =
            com.mysmsapp.privatesms.core.model.FinancialAccountRef(
                accountId = upiTxn.accountId,
                institution = upiTxn.institution,
                displayName = "${upiTxn.institution} ··${upiTxn.last4}",
                accountKind = upiTxn.accountKind,
                last4 = upiTxn.last4,
                reportedBalancePaise = null,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = upiTxn.occurredAtEpochMillis,
                lastSmsId = upiTxn.sourceSmsId,
            )

        val delta =
            engine.reconcileIncrementalDelta(
                extractedTransactions = extraction.extractedTransactions,
                reconciliationCandidates = listOf(bankTxn),
                existingAccountTransactions = listOf(bankTxn),
                existingAccounts = listOf(bankAccount, phantomUpiAccount),
                referenceTimeEpochMillis = upiSmsTime(upiTxn),
            )

        assertTrue("Duplicate UPI txn must be deleted", upiTxn.id in delta.deletedTransactionIds)
        assertTrue("Orphaned phantom UPI account must be deleted", phantomUpiAccount.accountId in delta.deletedAccountIds)
        assertTrue(
            "Phantom account must not be re-upserted",
            delta.upsertedAccounts.none { it.accountId == phantomUpiAccount.accountId },
        )
        assertEquals(bankTxn.id, delta.upsertedTransactions.single().id)
        assertEquals(upiTxn.sourceSmsId, delta.upsertedTransactions.single().pairedSourceSmsId)
    }

    @Test
    fun `reconcileIncrementalDelta re-opens unsuperseded EXPIRED upcoming mandate and supersedes within 48h window`() {
        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val baseTime = 1_793_500_000_000L // Nov 1 2026
        val hourMs = 60L * 60L * 1000L

        val mandateSms =
            PassbookSmsRecord(
                smsId = "sms:mandate-exp",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "INR 199.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                        "for Spotify India AutoPay mandate. UMN: sp123@hdfcbank.",
                timestampEpochMillis = baseTime,
            )
        // First expire the mandate using a later reference time (> 48h after scheduled debit)
        val expiredSummary =
            engine.processCorpus(
                messages = listOf(mandateSms),
                referenceTimeEpochMillis = baseTime + 120 * hourMs,
                alreadyGated = true,
            )
        val expiredMandate = expiredSummary.allTransactions.single()
        assertEquals(com.mysmsapp.privatesms.core.model.MandateLifecycleStatus.EXPIRED, expiredMandate.mandateStatus)

        // Late-arriving settled debit whose timestamp is within 48h of the mandate's scheduled debit
        val lateSettledDebitSms =
            PassbookSmsRecord(
                smsId = "sms:settled-late",
                senderAddress = "AX-HDFCBK-S",
                body =
                    "INR 199.00 debited from HDFC Bank A/c XX4821 to Spotify India via UPI. " +
                        "UPI Ref 634011220777. Avl Bal: INR 44,801.00.",
                timestampEpochMillis = baseTime + 24 * hourMs,
            )
        val extraction = engine.extractDeltaCandidates(listOf(lateSettledDebitSms), alreadyGated = true)
        val delta =
            engine.reconcileIncrementalDelta(
                extractedTransactions = extraction.extractedTransactions,
                reconciliationCandidates = listOf(expiredMandate),
                existingAccountTransactions = listOf(expiredMandate),
                existingAccounts = expiredSummary.accounts,
                referenceTimeEpochMillis = baseTime + 120 * hourMs,
            )

        val updatedMandate = delta.upsertedTransactions.first { it.id == expiredMandate.id }
        val settledTxn = delta.upsertedTransactions.first { it.sourceSmsId == "sms:settled-late" }
        assertEquals(com.mysmsapp.privatesms.core.model.MandateLifecycleStatus.SUPERSEDED, updatedMandate.mandateStatus)
        assertEquals(settledTxn.id, updatedMandate.supersededByTransactionId)
        assertEquals(expiredMandate.id, settledTxn.matchedMandateId)
        val updatedReminder = delta.upsertedReminders.single { it.linkedTransactionId == expiredMandate.id }
        assertEquals(com.mysmsapp.privatesms.core.model.ReminderLifecycleState.COMPLETED, updatedReminder.state)

        // Unmatched EXPIRED mandate in candidates must re-expire cleanly with zero spurious writes
        val noOpDelta =
            engine.reconcileIncrementalDelta(
                extractedTransactions = emptyList(),
                reconciliationCandidates = listOf(expiredMandate),
                existingAccountTransactions = listOf(expiredMandate),
                existingAccounts = expiredSummary.accounts,
                referenceTimeEpochMillis = baseTime + 120 * hourMs,
            )
        assertTrue("Unmatched expired mandate must not emit spurious delta writes", noOpDelta.isEmpty)
    }

    @Test
    @Suppress("LongMethod")
    fun `reconcileIncrementalDelta pairs bank self-transfers across batches in both forward and out-of-order delivery`() {
        val baseTime = 1_793_600_000_000L
        val minuteMs = 60L * 1000L
        val debitSms =
            PassbookSmsRecord(
                smsId = "sms:self-debit-1",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 15,000.00 debited from HDFC Bank A/c XX1234 to SBI Self via UPI. " +
                        "UPI Ref 631500112233. Avl Bal: INR 85,000.00.",
                timestampEpochMillis = baseTime,
            )
        val creditSms =
            PassbookSmsRecord(
                smsId = "sms:self-credit-1",
                senderAddress = "VM-SBIINB-T",
                body =
                    "INR 15,000.00 credited to SBI A/c XX5678 via UPI. " +
                        "UPI Ref 631500112233. Avl Bal: INR 55,000.00.",
                timestampEpochMillis = baseTime + 2 * minuteMs,
            )

        val fullEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val expected =
            fullEngine.processCorpus(
                messages = listOf(debitSms, creditSms),
                referenceTimeEpochMillis = baseTime + 10 * minuteMs,
                alreadyGated = true,
            )

        // Order A: Debit arrives in Batch 1, Credit arrives in Batch 2
        run {
            val deltaEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
            val initial =
                deltaEngine.processCorpus(
                    messages = listOf(debitSms),
                    referenceTimeEpochMillis = debitSms.timestampEpochMillis,
                    alreadyGated = true,
                )
            val persistedTxns = LinkedHashMap(initial.allTransactions.associateBy { it.id })
            val persistedAccounts = LinkedHashMap(initial.accounts.associateBy { it.accountId })
            val persistedReminders = LinkedHashMap(initial.syncedReminders.associateBy { it.reminderId })

            val extraction = deltaEngine.extractDeltaCandidates(listOf(creditSms), alreadyGated = true)
            val candidates = selectIncrementalCandidates(persistedTxns.values, extraction)
            val affectedIds = (extraction.affectedAccountIds + candidates.map { it.accountId }).toSet()
            val delta =
                deltaEngine.reconcileIncrementalDelta(
                    extractedTransactions = extraction.extractedTransactions,
                    reconciliationCandidates = candidates,
                    existingAccountTransactions = persistedTxns.values.filter { it.accountId in affectedIds },
                    existingAccounts = persistedAccounts.values.toList(),
                    referenceTimeEpochMillis = baseTime + 10 * minuteMs,
                )
            applyLedgerDeltaToMaps(delta, persistedTxns, persistedAccounts, persistedReminders)

            assertEquals(expected.allTransactions.associateBy { it.id }, persistedTxns)
            assertEquals(expected.accounts.associateBy { it.accountId }, persistedAccounts)
        }

        // Order B (out-of-order): Credit arrives in Batch 1, earlier-timestamp Debit arrives in Batch 2
        run {
            val deltaEngine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
            val initial =
                deltaEngine.processCorpus(
                    messages = listOf(creditSms),
                    referenceTimeEpochMillis = creditSms.timestampEpochMillis,
                    alreadyGated = true,
                )
            val persistedTxns = LinkedHashMap(initial.allTransactions.associateBy { it.id })
            val persistedAccounts = LinkedHashMap(initial.accounts.associateBy { it.accountId })
            val persistedReminders = LinkedHashMap(initial.syncedReminders.associateBy { it.reminderId })
            val persistedCreditId = initial.allTransactions.single().id

            val extraction = deltaEngine.extractDeltaCandidates(listOf(debitSms), alreadyGated = true)
            val candidates = selectIncrementalCandidates(persistedTxns.values, extraction)
            val affectedIds = (extraction.affectedAccountIds + candidates.map { it.accountId }).toSet()
            val delta =
                deltaEngine.reconcileIncrementalDelta(
                    extractedTransactions = extraction.extractedTransactions,
                    reconciliationCandidates = candidates,
                    existingAccountTransactions = persistedTxns.values.filter { it.accountId in affectedIds },
                    existingAccounts = persistedAccounts.values.toList(),
                    referenceTimeEpochMillis = baseTime + 10 * minuteMs,
                )
            assertTrue(
                "Previously persisted credit row must be hidden via deletedTransactionIds",
                persistedCreditId in delta.deletedTransactionIds,
            )
            applyLedgerDeltaToMaps(delta, persistedTxns, persistedAccounts, persistedReminders)

            assertEquals(expected.allTransactions.associateBy { it.id }, persistedTxns)
            assertEquals(expected.accounts.associateBy { it.accountId }, persistedAccounts)
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `reconcileIncrementalDelta does not re-pair unlinked bank self-transfer after user reclassification`() {
        val baseTime = 1_793_600_000_000L
        val minuteMs = 60L * 1000L
        val debitSms =
            PassbookSmsRecord(
                smsId = "sms:unlink-debit-1",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 9,000.00 debited from HDFC Bank A/c XX1234 to SBI Self via UPI. " +
                        "UPI Ref 631599887766. Avl Bal: INR 76,000.00.",
                timestampEpochMillis = baseTime,
            )
        val creditSms =
            PassbookSmsRecord(
                smsId = "sms:unlink-credit-1",
                senderAddress = "VM-SBIINB-T",
                body =
                    "INR 9,000.00 credited to SBI A/c XX5678 via UPI. " +
                        "UPI Ref 631599887766. Avl Bal: INR 64,000.00.",
                timestampEpochMillis = baseTime + 2 * minuteMs,
            )

        val engine = PassbookLedgerEngine(IndianFinancialSmsExtractor())
        val paired =
            engine.processCorpus(
                messages = listOf(debitSms, creditSms),
                referenceTimeEpochMillis = baseTime + 10 * minuteMs,
                alreadyGated = true,
            )
        val pairedDebit = paired.allTransactions.single()
        val overrides =
            mapOf(
                pairedDebit.id to
                    com.mysmsapp.privatesms.core.model.UserTransactionOverride(
                        transactionId = pairedDebit.id,
                        overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = baseTime + 15 * minuteMs,
                    ),
            )
        val unlinked =
            engine.processCorpus(
                messages = listOf(debitSms, creditSms),
                userOverrides = overrides,
                referenceTimeEpochMillis = baseTime + 20 * minuteMs,
                alreadyGated = true,
            )
        val unlinkedDebit = unlinked.allTransactions.first { it.sourceSmsId == debitSms.smsId }
        val restoredCredit = unlinked.allTransactions.first { it.sourceSmsId == creditSms.smsId }
        assertTrue(unlinkedDebit.userOverridden)
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, restoredCredit.state)

        // 1. Subsequent incremental sync where credit SMS is re-ingested against user-overridden debit
        val creditExtraction = engine.extractDeltaCandidates(listOf(creditSms), alreadyGated = true)
        val creditDelta =
            engine.reconcileIncrementalDelta(
                extractedTransactions = creditExtraction.extractedTransactions,
                reconciliationCandidates = listOf(unlinkedDebit),
                existingAccountTransactions = listOf(unlinkedDebit),
                existingAccounts = unlinked.accounts,
                userOverrides = overrides,
                referenceTimeEpochMillis = baseTime + 30 * minuteMs,
            )
        assertTrue(
            "Restored credit must not be hidden in deletedTransactionIds",
            restoredCredit.id !in creditDelta.deletedTransactionIds,
        )
        val syncedCredit = creditDelta.upsertedTransactions.first { it.sourceSmsId == creditSms.smsId }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, syncedCredit.state)
        assertEquals(com.mysmsapp.privatesms.core.model.TransactionDirection.CREDIT, syncedCredit.direction)
        assertEquals(null, syncedCredit.pairedSourceSmsId)

        // 2. Subsequent incremental sync where debit SMS is re-ingested against restored credit with user override
        val debitExtraction = engine.extractDeltaCandidates(listOf(debitSms), alreadyGated = true)
        val debitDelta =
            engine.reconcileIncrementalDelta(
                extractedTransactions = debitExtraction.extractedTransactions,
                reconciliationCandidates = listOf(restoredCredit),
                existingAccountTransactions = listOf(restoredCredit),
                existingAccounts = unlinked.accounts,
                userOverrides = overrides,
                referenceTimeEpochMillis = baseTime + 40 * minuteMs,
            )
        assertTrue(
            "Restored credit must not be hidden when debit re-ingests with override",
            restoredCredit.id !in debitDelta.deletedTransactionIds,
        )
        val syncedDebit = debitDelta.upsertedTransactions.first { it.sourceSmsId == debitSms.smsId }
        assertEquals(FinancialTransactionState.POSTED_EXPENSE, syncedDebit.state)
        assertEquals(com.mysmsapp.privatesms.core.model.TransactionDirection.DEBIT, syncedDebit.direction)
        assertEquals(null, syncedDebit.pairedSourceSmsId)
    }

    private fun upiSmsTime(txn: com.mysmsapp.privatesms.core.model.FinancialTransaction): Long = txn.occurredAtEpochMillis
}
