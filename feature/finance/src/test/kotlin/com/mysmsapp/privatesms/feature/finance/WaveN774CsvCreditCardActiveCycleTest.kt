package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN774CsvCreditCardActiveCycleTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val createdViewModels = mutableListOf<PassbookViewModel>()
    private val mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "n774-main") }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val bgExecutor = Executors.newSingleThreadExecutor { Thread(it, "n774-bg") }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()

    private val refTimeNov20 = SamplePassbookCorpus.istEpochMillis(2026, 11, 20, 18, 0)
    private val refTimeOct20 = SamplePassbookCorpus.istEpochMillis(2026, 10, 20, 18, 0)

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        runBlocking {
            createdViewModels.forEach { vm ->
                vm.viewModelScope.cancel()
                vm.viewModelScope.coroutineContext[Job]?.join()
            }
        }
        createdViewModels.clear()
        Dispatchers.resetMain()
        database.close()
        mainDispatcher.close()
        mainExecutor.shutdownNow()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    @Test
    fun csvOnlyCreditCardAndRupayUpi_computesCycleTotalsAndStaysSynthesizedAcrossMonths() =
        runBlocking {
            val csvStore = InMemoryPassbookCsvImportStore(zoneId = ZoneId.of("Asia/Kolkata"))
            csvStore.commitImportBatch(
                fileName = "cards.csv",
                sourcePreset = CsvImportSourcePreset.CUSTOM_CSV,
                totalRows = 4,
                duplicateSkippedCount = 0,
                errorCount = 0,
                candidates = buildCsvOnlyCreditCardCandidates(),
            )
            val vm = createViewModel(csvStore = csvStore)
            val state =
                withTimeout(5_000L) {
                    vm.uiState.first { ui ->
                        ui.summary.accounts.any { it.accountId == "cc_axis_8899" && it.cycleTotalSpendPaise == 250_000L }
                    }
                }
            val axisCard = state.summary.accounts.first { it.accountId == "cc_axis_8899" }
            val rupayCard = state.summary.accounts.first { it.accountId == "rupay_hdfc_7766" }
            assertEquals(250_000L, axisCard.cycleTotalSpendPaise)
            assertEquals(0L, axisCard.cycleUpiSpendPaise)
            assertEquals(100_000L, rupayCard.cycleTotalSpendPaise)
            assertEquals(45_000L, rupayCard.cycleUpiSpendPaise)

            // Switch displayed month to Oct 2026; CSV-only active cycle cards must stay synthesized with live totals.
            vm.setReferenceTime(refTimeOct20, monthLabelOverride = "Oct 2026")
            val octState =
                withTimeout(5_000L) {
                    vm.uiState.first { it.summary.monthLabel == "Oct 2026" }
                }
            val octAxis = octState.summary.accounts.firstOrNull { it.accountId == "cc_axis_8899" }
            val octRupay = octState.summary.accounts.firstOrNull { it.accountId == "rupay_hdfc_7766" }
            assertNotNull(octAxis)
            assertNotNull(octRupay)
            assertEquals(250_000L, octAxis!!.cycleTotalSpendPaise)
            assertEquals(100_000L, octRupay!!.cycleTotalSpendPaise)
            assertEquals(45_000L, octRupay.cycleUpiSpendPaise)
        }

    @Test
    fun mixedSmsAndCsvCardTotals_combinesBothSourcesAndUpdatesOnBatchUndo() =
        runBlocking {
            val smsMessage =
                PassbookSmsRecord(
                    smsId = "SMS-CC-1",
                    senderAddress = "AD-HDFCBK-T",
                    body = "Spent Rs.1,200.00 on HDFC Bank Card XX4321 at Flipkart on 10-Nov-26. Avl Limit: Rs.85,000.00.",
                    timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 11, 0),
                )
            val engine = PassbookLedgerEngine()
            val smsSummary = engine.processCorpus(listOf(smsMessage), referenceTimeEpochMillis = refTimeNov20)
            repository.persistComputedLedger(listOf(smsMessage), smsSummary, nowMillis = refTimeNov20, clearExistingDerived = true)
            val smsCard = smsSummary.accounts.first { it.accountKind.isCreditCard }

            val csvStore = InMemoryPassbookCsvImportStore(zoneId = ZoneId.of("Asia/Kolkata"))
            val commit =
                csvStore.commitImportBatch(
                    fileName = "hdfc_extra.csv",
                    sourcePreset = CsvImportSourcePreset.CUSTOM_CSV,
                    totalRows = 1,
                    duplicateSkippedCount = 0,
                    errorCount = 0,
                    candidates = listOf(buildMatchingCardCsvCandidate(smsCard)),
                )

            val vm = createViewModel(csvStore = csvStore)
            val combinedState =
                withTimeout(5_000L) {
                    vm.uiState.first { ui ->
                        ui.summary.accounts.any { it.accountId == smsCard.accountId && it.cycleTotalSpendPaise == 200_000L }
                    }
                }
            val combinedCard = combinedState.summary.accounts.first { it.accountId == smsCard.accountId }
            assertEquals(200_000L, combinedCard.cycleTotalSpendPaise)

            // Undoing the CSV batch drops CSV spend while preserving SMS cycle spend.
            csvStore.undoImportBatch(commit.batch.batchId)
            val afterUndo =
                withTimeout(5_000L) {
                    vm.uiState.first { ui ->
                        ui.summary.accounts.any { it.accountId == smsCard.accountId && it.cycleTotalSpendPaise == 120_000L }
                    }
                }
            val undoneCard = afterUndo.summary.accounts.first { it.accountId == smsCard.accountId }
            assertEquals(120_000L, undoneCard.cycleTotalSpendPaise)
        }

    @Test
    fun userStateOverrideToInternalTransfer_andHiddenAccountFiltering_applyToCsvCreditCard() =
        runBlocking {
            val csvStore = InMemoryPassbookCsvImportStore(zoneId = ZoneId.of("Asia/Kolkata"))
            val commit =
                csvStore.commitImportBatch(
                    fileName = "override_card.csv",
                    sourcePreset = CsvImportSourcePreset.CUSTOM_CSV,
                    totalRows = 2,
                    duplicateSkippedCount = 0,
                    errorCount = 0,
                    candidates = buildOverrideCardCandidates(),
                )
            val localMetadataStore = InMemoryPassbookLocalMetadataStore()
            val vm = createViewModel(csvStore = csvStore, localMetadataStore = localMetadataStore)
            withTimeout(5_000L) {
                vm.uiState.first { ui ->
                    ui.summary.accounts.any { it.accountId == "cc_icici_5544" && it.cycleTotalSpendPaise == 400_000L }
                }
            }

            // Override second CSV row to INTERNAL_TRANSFER -> excluded from active cycle spend.
            val secondRowId = commit.importedTransactions[1].transaction.id
            vm.applyTransactionOverride(
                transactionId = secondRowId,
                newState = FinancialTransactionState.INTERNAL_TRANSFER,
                newMerchantName = null,
            )
            val afterOverride =
                withTimeout(5_000L) {
                    vm.uiState.first { ui ->
                        ui.summary.accounts.any { it.accountId == "cc_icici_5544" && it.cycleTotalSpendPaise == 300_000L }
                    }
                }
            assertEquals(
                300_000L,
                afterOverride.summary.accounts
                    .first { it.accountId == "cc_icici_5544" }
                    .cycleTotalSpendPaise,
            )

            // Hiding the account removes it from visible summary.accounts and places it in hiddenAccounts.
            localMetadataStore.setAccountHidden("cc_icici_5544", true)
            val afterHide =
                withTimeout(5_000L) {
                    vm.uiState.first { ui -> ui.hiddenAccounts.any { it.accountId == "cc_icici_5544" } }
                }
            assertFalse(afterHide.summary.accounts.any { it.accountId == "cc_icici_5544" })
            assertTrue(afterHide.hiddenAccounts.any { it.accountId == "cc_icici_5544" })
        }

    private fun createViewModel(
        csvStore: PassbookCsvImportStore,
        localMetadataStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): PassbookViewModel =
        PassbookViewModel(
            initialReferenceTimeMillis = refTimeNov20,
            repository = repository,
            localMetadataStore = localMetadataStore,
            csvImportStore = csvStore,
            defaultDispatcher = bgDispatcher,
            ioDispatcher = bgDispatcher,
        ).also { createdViewModels += it }
}

private fun buildCsvOnlyCreditCardCandidates(): List<CsvParsedRowCandidate> =
    listOf(
        csvCreditCardCandidate(
            line = 2,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 10, 0),
            merchant = "Amazon",
            amountPaise = 250_000L,
            accountKind = AccountKind.CREDIT_CARD,
            institution = "Axis Bank",
            last4 = "8899",
            accountId = "cc_axis_8899",
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.CARD,
        ),
        csvCreditCardCandidate(
            line = 3,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 12, 0),
            merchant = "Chai Point",
            amountPaise = 45_000L,
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            institution = "HDFC Bank",
            last4 = "7766",
            accountId = "rupay_hdfc_7766",
            state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND,
            paymentRail = PaymentRail.UPI,
        ),
        csvCreditCardCandidate(
            line = 4,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 13, 14, 0),
            merchant = "Swiggy",
            amountPaise = 55_000L,
            accountKind = AccountKind.RUPAY_CREDIT_CARD,
            institution = "HDFC Bank",
            last4 = "7766",
            accountId = "rupay_hdfc_7766",
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.CARD,
        ),
        csvCreditCardCandidate(
            line = 5,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 14, 15, 0),
            merchant = "Foreign Merchant",
            amountPaise = 99_000L,
            accountKind = AccountKind.CREDIT_CARD,
            institution = "Axis Bank",
            last4 = "8899",
            accountId = "cc_axis_8899",
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.CARD,
            currencyCode = "USD",
        ),
    )

private fun buildOverrideCardCandidates(): List<CsvParsedRowCandidate> =
    listOf(
        csvCreditCardCandidate(
            line = 2,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 11, 9, 0),
            merchant = "Reliance Digital",
            amountPaise = 300_000L,
            accountKind = AccountKind.CREDIT_CARD,
            institution = "ICICI Bank",
            last4 = "5544",
            accountId = "cc_icici_5544",
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.CARD,
        ),
        csvCreditCardCandidate(
            line = 3,
            occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 12, 9, 0),
            merchant = "Self Card Payment",
            amountPaise = 100_000L,
            accountKind = AccountKind.CREDIT_CARD,
            institution = "ICICI Bank",
            last4 = "5544",
            accountId = "cc_icici_5544",
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.CARD,
        ),
    )

private fun buildMatchingCardCsvCandidate(card: com.mysmsapp.privatesms.core.model.FinancialAccountRef): CsvParsedRowCandidate =
    csvCreditCardCandidate(
        line = 2,
        occurredAtMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 15, 16, 0),
        merchant = "Zomato",
        amountPaise = 80_000L,
        accountKind = card.accountKind,
        institution = card.institution,
        last4 = card.last4,
        accountId = card.accountId,
        state = FinancialTransactionState.POSTED_EXPENSE,
        paymentRail = PaymentRail.CARD,
    )

@Suppress("LongParameterList")
private fun csvCreditCardCandidate(
    line: Int,
    occurredAtMillis: Long,
    merchant: String,
    amountPaise: Long,
    accountKind: AccountKind,
    institution: String,
    last4: String,
    accountId: String,
    state: FinancialTransactionState,
    paymentRail: PaymentRail,
    currencyCode: String = "INR",
): CsvParsedRowCandidate =
    CsvParsedRowCandidate(
        lineNumber = line,
        occurredAtEpochMillis = occurredAtMillis,
        merchantRaw = merchant,
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        direction = TransactionDirection.DEBIT,
        state = state,
        currencyCode = currencyCode,
        institution = institution,
        accountKind = accountKind,
        last4 = last4,
        accountId = accountId,
        paymentRail = paymentRail,
    )
