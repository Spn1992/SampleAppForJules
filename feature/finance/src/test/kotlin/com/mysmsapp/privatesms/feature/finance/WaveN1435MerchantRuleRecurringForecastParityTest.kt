package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RecurringCadenceDebitProjection
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1435MerchantRuleRecurringForecastParityTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val zone: ZoneId = PassbookForwardCashflowInput.INDIA_ZONE

    @Test
    fun resolveActionsForMerchantKey_matchesExactCanonicalAndContainsRules() {
        val index =
            CompiledMerchantRuleIndex.compile(
                patternRules =
                    listOf(
                        PassbookMerchantPatternRule(
                            pattern = "stream",
                            renameMerchantTo = "Stream General",
                        ),
                        PassbookMerchantPatternRule(
                            pattern = "streamflix",
                            renameMerchantTo = "StreamFlix",
                        ),
                    ),
                exactRuleActions =
                    mapOf(
                        "corp pass through" to PassbookMerchantRuleActions(excludeFromSpend = true),
                    ),
            )

        assertTrue(index.resolveActionsForMerchantKey("  Corp Pass Through ").let { it?.excludeFromSpend == true })
        assertEquals("StreamFlix", index.resolveActionsForMerchantKey("streamflix mumbai")?.normalizedRenameMerchantTo)
        assertEquals("Stream General", index.resolveActionsForMerchantKey("stream radio")?.normalizedRenameMerchantTo)
        assertNull(index.resolveActionsForMerchantKey("   "))
        assertNull(index.resolveActionsForMerchantKey("unmatched merchant"))
    }

    @Test
    fun recurringCommitmentsEngine_enforcesExcludeAndOptOutAcrossDebitsMandatesAndCadence() {
        val ruleIndex = buildExcludeAndOptOutRuleIndex()
        val debits =
            listOf(
                debitTxn("d-corp-1", "Corp PassThrough", 50_000L, epochAt(2026, 2, 10, zone), isAutoPay = true),
                debitTxn("d-corp-2", "Corp PassThrough", 50_000L, epochAt(2026, 3, 10, zone), isAutoPay = true),
                debitTxn("d-optout", "Corp PassThrough", 12_000L, epochAt(2026, 3, 15, zone), isAutoPay = true),
            )
        val mandates =
            listOf(
                mandateTxn("m-excluded", "Internal AutoTransfer 123", 80_000L, epochAt(2026, 3, 25, zone)),
                mandateTxn("m-optout", "Internal AutoTransfer 999", 25_000L, epochAt(2026, 3, 26, zone)),
            )
        val annotations =
            mapOf(
                "d-optout" to TransactionAnnotation(transactionId = "d-optout", excludeFromSpendOverride = false),
                "m-optout" to TransactionAnnotation(transactionId = "m-optout", excludeFromSpendOverride = false),
            )
        val cadenceHistory =
            listOf(
                RecurringCadenceDebitProjection("corp passthrough", ACCT_ID, epochAt(2026, 1, 10, zone), "cad-excl", "INR", 50_000L),
                RecurringCadenceDebitProjection("corp passthrough", ACCT_ID, epochAt(2026, 2, 15, zone), "d-optout", "INR", 12_000L),
            )

        assertFalse(isRecurringCadenceHistoryRowEligible(cadenceHistory[0], annotations, emptyMap(), emptyMap(), ruleIndex))
        assertTrue(isRecurringCadenceHistoryRowEligible(cadenceHistory[1], annotations, emptyMap(), emptyMap(), ruleIndex))

        val result =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = buildSummary(debits, mandates, epochAt(2026, 3, 20, zone)),
                periodBounds = null,
                selectedAccountId = null,
                categorizer = { PassbookResolvedCategory.ofBuiltIn(PassbookExpenseCategory.SUBSCRIPTIONS) },
                annotations = annotations,
                cadenceHistory = cadenceHistory,
                manualRecurringTemplates = listOf(buildManualCorpTemplate()),
                referenceTimeMillis = epochAt(2026, 3, 20, zone),
                compiledRuleIndex = ruleIndex,
            )

        val optOutDebitItem = result.items.firstOrNull { it.manualTemplateId == null && it.merchantKey == "corp passthrough" }
        assertNotNull(optOutDebitItem)
        assertEquals(12_000L, optOutDebitItem!!.amountPaise)
        assertEquals(25_000L, result.items.first { it.merchantKey == "internal autotransfer 999" }.amountPaise)
        assertNull(result.items.firstOrNull { it.merchantKey == "internal autotransfer 123" })
        assertNotNull(result.items.firstOrNull { it.manualTemplateId == "tpl-corp" })
    }

    @Test
    fun recurringCommitmentsEngine_mergesRenamedAliasesAndPassesOriginalAnchorTxnToCategorizer() {
        val ruleIndex =
            CompiledMerchantRuleIndex.compile(
                patternRules =
                    listOf(
                        PassbookMerchantPatternRule(
                            pattern = "streamflix",
                            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                            renameMerchantTo = "StreamFlix",
                        ),
                    ),
            )
        val febDebit = debitTxn("d-sf-1", "StreamFlix Mumbai", 64_900L, epochAt(2026, 2, 10, zone))
        val marDebit = debitTxn("d-sf-2", "StreamFlix Delhi", 64_900L, epochAt(2026, 3, 10, zone))
        val aprMandate = mandateTxn("m-sf-3", "StreamFlix AutoPay", 64_900L, epochAt(2026, 4, 10, zone))
        val cadenceHistory =
            listOf(
                RecurringCadenceDebitProjection("streamflix mumbai", ACCT_ID, epochAt(2026, 1, 10, zone), "d-sf-0", "INR", 64_900L),
            )
        val seenAnchorMerchants = mutableListOf<String>()

        val summary =
            PassbookRecurringCommitmentsEngine.computeSummary(
                summary = buildSummary(listOf(febDebit, marDebit), listOf(aprMandate), epochAt(2026, 3, 20, zone)),
                periodBounds = null,
                selectedAccountId = null,
                categorizer = { anchorTxn ->
                    seenAnchorMerchants.add(anchorTxn.merchantDisplayName)
                    val key = PassbookExpenseCategorizer.categorizeKey(anchorTxn, compiledRuleIndex = ruleIndex)
                    resolvePassbookCategory(key, emptyMap())
                },
                commitmentOverrides =
                    mapOf(
                        "streamflix delhi" to
                            PassbookRecurringCommitmentOverride(
                                merchantKey = "streamflix delhi",
                                lifecycleState = PassbookCommitmentLifecycleState.PAUSED,
                            ),
                    ),
                cadenceHistory = cadenceHistory,
                referenceTimeMillis = epochAt(2026, 3, 20, zone),
                compiledRuleIndex = ruleIndex,
            )

        assertEquals(1, summary.items.size)
        val merged = summary.items.single()
        assertEquals(PassbookMonthlyBudgetEntity.normalizeMerchantKey("StreamFlix"), merged.merchantKey)
        assertEquals("StreamFlix", merged.merchantDisplayName)
        assertEquals(PassbookRecurringCadence.MONTHLY, merged.cadence)
        assertEquals(PassbookExpenseCategory.SUBSCRIPTIONS, merged.category)
        assertEquals(PassbookCommitmentLifecycleState.PAUSED, merged.lifecycleState)
        assertEquals(listOf("StreamFlix Delhi"), seenAnchorMerchants)
    }

    @Test
    fun forwardCashflowCalculator_filtersExcludedMandatesAndDeduplicatesRenamedMandates() {
        val ruleIndex = buildStreamFlixAndCorpRuleIndex()
        val dueEpoch = epochAt(2026, 3, 25, zone)
        val refEpoch = epochAt(2026, 3, 20, zone)
        val mandates =
            listOf(
                mandateTxn("m-sf", "StreamFlix AutoPay", 64_900L, dueEpoch),
                mandateTxn("m-corp-excl", "Corp PassThrough", 50_000L, dueEpoch),
                mandateTxn("m-corp-optout", "Corp PassThrough", 10_000L, dueEpoch),
                mandateTxn("m-manual-excl", "Manual Excluded Bill", 30_000L, dueEpoch),
            )
        val annotations =
            mapOf(
                "m-corp-optout" to TransactionAnnotation(transactionId = "m-corp-optout", excludeFromSpendOverride = false),
                "m-manual-excl" to TransactionAnnotation(transactionId = "m-manual-excl", excludedFromSpend = true),
            )

        val forecast =
            PassbookForwardCashflowCalculator.computeForecast(
                PassbookForwardCashflowInput(
                    accounts = listOf(bankAccount(500_000L)),
                    openUpcomingMandates = mandates,
                    recurringBills = listOf(buildStreamFlixRecurringBill(dueEpoch)),
                    referenceTimeMillis = refEpoch,
                    zoneId = zone,
                    transactionAnnotations = annotations,
                    compiledRuleIndex = ruleIndex,
                ),
            )

        val bills = forecast.billsOnly30d.bills
        assertEquals(2, bills.size)
        assertEquals(74_900L, forecast.upcoming30dObligationsPaise)
        assertEquals(listOf("StreamFlix", "Corp PassThrough"), bills.map { it.title })
    }

    @Test
    fun viewModelRecurringForecastAndObligations_applyMerchantRulesAndInvalidateOnExactRuleEdit() {
        val refEpoch = epochAt(2026, 3, 20, zone)
        val dueEpoch = epochAt(2026, 3, 25, zone)
        val debits =
            listOf(
                debitTxn("d-sf-feb", "StreamFlix Mumbai", 64_900L, epochAt(2026, 2, 10, zone)),
                debitTxn("d-sf-mar", "StreamFlix Delhi", 64_900L, epochAt(2026, 3, 10, zone)),
                debitTxn("d-corp-mar", "Corp PassThrough", 50_000L, epochAt(2026, 3, 12, zone), isAutoPay = true),
            )
        val mandates =
            listOf(
                mandateTxn("m-sf-mar", "StreamFlix AutoPay", 64_900L, dueEpoch),
                mandateTxn("m-corp-mar", "Corp PassThrough", 50_000L, dueEpoch),
            )
        val patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "streamflix",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                    renameMerchantTo = "StreamFlix",
                ),
            )
        val stateBefore =
            PassbookUiState(
                messages = emptyList(),
                summary = buildSummary(debits, mandates, refEpoch),
                referenceTimeMillis = refEpoch,
                merchantPatternRules = patternRules,
                exactMerchantRuleActions = emptyMap(),
            )

        assertEquals(114_900L, stateBefore.forwardCashflowSummary.upcoming30dObligationsPaise)
        assertEquals(114_900L, stateBefore.derivedCache.visibleAccounts30dObligations(stateBefore).totalObligationsPaise)
        assertEquals(1, stateBefore.derivedCache.forwardCashflowSummaryComputeCount.get())

        // Repeated read hits memoized cache.
        assertEquals(114_900L, stateBefore.forwardCashflowSummary.upcoming30dObligationsPaise)
        assertEquals(1, stateBefore.derivedCache.forwardCashflowSummaryComputeCount.get())

        // Editing exactMerchantRuleActions invalidates forwardCashflowSummary and visibleAccounts30dObligations.
        val stateAfter =
            stateBefore.copy(
                exactMerchantRuleActions =
                    mapOf("corp passthrough" to PassbookMerchantRuleActions(excludeFromSpend = true)),
            )
        assertEquals(64_900L, stateAfter.forwardCashflowSummary.upcoming30dObligationsPaise)
        assertEquals(64_900L, stateAfter.derivedCache.visibleAccounts30dObligations(stateAfter).totalObligationsPaise)
        assertEquals(2, stateAfter.derivedCache.forwardCashflowSummaryComputeCount.get())
        assertEquals(listOf("StreamFlix"), stateAfter.recurringBillsSummary.items.map { it.merchantDisplayName })
    }

    @Test
    fun recurringRenewalEvaluationSupport_loadsMerchantRulesAndSkipsExcludedCommitments() =
        runBlocking {
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val repo = OfflinePassbookRepository(db.passbookDao())
                val metadataDao = db.appMetadataDao()
                val now = epochAt(2026, 3, 20, zone)
                seedRenewalEvaluationDatabase(db, repo, now, epochAt(2026, 3, 22, zone), zone)

                val outcome =
                    PassbookRecurringRenewalEvaluationSupport.evaluate(
                        daos =
                            PassbookRecurringRenewalEvaluationDaos(
                                appMetadataDao = metadataDao,
                                recurringCommitmentDao = db.passbookRecurringCommitmentDao(),
                                manualRecurringTemplateDao = db.passbookManualRecurringTemplateDao(),
                                offlinePassbookRepository = repo,
                            ),
                        nowEpochMillis = now,
                        zoneId = zone,
                    )

                assertFalse(outcome.skippedGlobalDisabled)
                val alertedNames =
                    outcome.evaluation.alertsToNotify
                        .map { it.merchantDisplayName }
                        .toSet()
                assertTrue("StreamFlix" in alertedNames)
                assertTrue("OptOut PassThrough" in alertedNames)
                assertFalse("Corp PassThrough" in alertedNames)
            } finally {
                db.close()
            }
        }
}

private const val ACCT_ID = "acct-hdfc"

private fun buildExcludeAndOptOutRuleIndex(): CompiledMerchantRuleIndex =
    CompiledMerchantRuleIndex.compile(
        patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "internal autotransfer",
                    excludeFromSpend = true,
                ),
            ),
        exactRuleActions =
            mapOf(
                "corp passthrough" to PassbookMerchantRuleActions(excludeFromSpend = true),
            ),
    )

private fun buildStreamFlixAndCorpRuleIndex(): CompiledMerchantRuleIndex =
    CompiledMerchantRuleIndex.compile(
        patternRules =
            listOf(
                PassbookMerchantPatternRule(
                    pattern = "streamflix",
                    categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                    renameMerchantTo = "StreamFlix",
                ),
            ),
        exactRuleActions =
            mapOf(
                "corp passthrough" to PassbookMerchantRuleActions(excludeFromSpend = true),
            ),
    )

private fun buildManualCorpTemplate(): ManualRecurringTemplate =
    ManualRecurringTemplate(
        id = "tpl-corp",
        merchantName = "Corp PassThrough",
        amountPaise = 40_000L,
        cadence = PassbookRecurringCadence.MONTHLY,
        startDate = LocalDate.of(2026, 3, 25),
        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
    )

private fun buildStreamFlixRecurringBill(dueEpoch: Long): PassbookRecurringBillItem =
    PassbookRecurringBillItem(
        merchantKey = PassbookMonthlyBudgetEntity.normalizeMerchantKey("StreamFlix"),
        merchantDisplayName = "StreamFlix",
        amountPaise = 64_900L,
        category = PassbookExpenseCategory.SUBSCRIPTIONS,
        status = PassbookRecurringBillStatus.UPCOMING,
        dateEpochMillis = dueEpoch,
        accountLast4 = "1234",
        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
        cadence = PassbookRecurringCadence.MONTHLY,
        projectedNextDebitEpochMillis = dueEpoch,
        accountId = ACCT_ID,
    )

private suspend fun seedRenewalEvaluationDatabase(
    db: PrivateSmsDatabase,
    repo: OfflinePassbookRepository,
    now: Long,
    dueSoon: Long,
    zone: ZoneId,
) {
    val txns =
        listOf(
            debitTxn("r-sf-feb", "StreamFlix Mumbai", 64_900L, epochAt(2026, 2, 22, zone)),
            mandateTxn("r-sf-mar", "StreamFlix AutoPay", 64_900L, dueSoon),
            mandateTxn("r-corp-excl", "Corp PassThrough", 50_000L, dueSoon),
            mandateTxn("r-corp-optout", "OptOut PassThrough", 15_000L, dueSoon),
        )
    db.passbookDao().upsertSmsMessages(
        txns.map { txn ->
            SmsMessageMetaEntity(
                smsId = txn.sourceSmsId,
                senderAddress = "AD-HDFCBK-T",
                previewBody = "INR debit for ${txn.merchantDisplayName}",
                timestampEpochMillis = txn.occurredAtEpochMillis,
                simSlot = 0,
                category = "TRANSACTIONS",
                createdAt = txn.occurredAtEpochMillis,
                updatedAt = txn.occurredAtEpochMillis,
            )
        },
    )
    repo.persistDerivedLedgerDelta(
        accounts = listOf(bankAccount(500_000L)),
        transactions = txns,
        nowMillis = now,
    )

    val rulesJson =
        PassbookCustomCategoryCodec.encodeMerchantRules(
            rules = emptyMap(),
            patternRules =
                listOf(
                    PassbookMerchantPatternRule(
                        pattern = "streamflix",
                        categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                        renameMerchantTo = "StreamFlix",
                    ),
                ),
            exactRuleActions =
                mapOf(
                    "corp passthrough" to PassbookMerchantRuleActions(excludeFromSpend = true),
                    "optout passthrough" to PassbookMerchantRuleActions(excludeFromSpend = true),
                ),
        )
    val metadataDao = db.appMetadataDao()
    metadataDao.upsertValue(PassbookCustomCategoryCodec.METADATA_KEY_MERCHANT_CATEGORY_RULES, rulesJson, now)
    metadataDao.upsertValue(
        RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS,
        PassbookLocalMetadataCodec.encodeAnnotations(
            mapOf("r-corp-optout" to TransactionAnnotation("r-corp-optout", excludeFromSpendOverride = false)),
        ),
        now,
    )
}

private fun epochAt(
    year: Int,
    month: Int,
    day: Int,
    zone: ZoneId,
): Long =
    LocalDate
        .of(year, month, day)
        .atTime(10, 0)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

private fun bankAccount(balancePaise: Long): FinancialAccountRef =
    FinancialAccountRef(
        accountId = ACCT_ID,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        displayName = "HDFC Bank ••1234",
        reportedBalancePaise = balancePaise,
        availableCreditLimitPaise = null,
        lastSmsTimestampMillis = 0L,
        lastSmsId = "sms-acct",
    )

private fun debitTxn(
    id: String,
    merchant: String,
    amountPaise: Long,
    epochMillis: Long,
    isAutoPay: Boolean = false,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms-$id",
        accountId = ACCT_ID,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        merchantRaw = merchant.uppercase(Locale.ROOT),
        merchantNormalized = merchant.lowercase(Locale.ROOT),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = epochMillis,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        matchedMandateId = if (isAutoPay) "mandate-$id" else null,
    )

private fun mandateTxn(
    id: String,
    merchant: String,
    amountPaise: Long,
    scheduledEpochMillis: Long,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms-$id",
        accountId = ACCT_ID,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.UPCOMING_MANDATE,
        mandateStatus = MandateLifecycleStatus.OPEN,
        merchantRaw = merchant.uppercase(Locale.ROOT),
        merchantNormalized = merchant.lowercase(Locale.ROOT),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = scheduledEpochMillis - 86_400_000L,
        scheduledDebitEpochMillis = scheduledEpochMillis,
        paymentRail = PaymentRail.UPI_AUTOPAY,
        direction = TransactionDirection.DEBIT,
    )

private fun buildSummary(
    debits: List<FinancialTransaction>,
    mandates: List<FinancialTransaction>,
    referenceEpochMillis: Long,
): MonthlyPassbookSummary =
    MonthlyPassbookSummary(
        monthLabel = SmsDateFormatter.formatMonthYear(referenceEpochMillis),
        netSpendPaise = debits.sumOf { it.amountPaise },
        settledExpenseCount = debits.size,
        excludedInternalTransferPaise = 0L,
        excludedMandateCapPaise = 0L,
        accounts = listOf(bankAccount(500_000L)),
        openUpcomingMandates = mandates,
        expiredMandates = emptyList(),
        mandateRegistrations = emptyList(),
        settledActivity = debits,
        allTransactions = debits + mandates,
        syncedReminders = emptyList(),
        spendChartBuckets = emptyList(),
    )
