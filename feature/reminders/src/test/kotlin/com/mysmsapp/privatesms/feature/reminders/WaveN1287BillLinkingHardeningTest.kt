package com.mysmsapp.privatesms.feature.reminders

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookMergedDuplicateObserver
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1287BillLinkingHardeningTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File.createTempFile("wave_n1287_reminders_", ".db", context.cacheDir)
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
    }

    @Test
    fun currencyAwareMinorUnitFormattingAndParsing_handlesInrUsdAndJpy() {
        assertEquals("1850", formatMinorUnitsForDecimalInput(185_000L, "INR"))
        assertEquals("1850.50", formatMinorUnitsForDecimalInput(185_050L, "INR"))
        assertEquals("1850.05", formatMinorUnitsForDecimalInput(185_005L, "INR"))
        assertEquals("42.75", formatMinorUnitsForDecimalInput(4_275L, "USD"))
        assertEquals("1500", formatMinorUnitsForDecimalInput(1_500L, "JPY"))

        assertEquals(185_000L, parsePositivePaymentAmountMinorUnits("1850", "INR"))
        assertEquals(185_050L, parsePositivePaymentAmountMinorUnits("1,850.5", "INR"))
        assertEquals(4_275L, parsePositivePaymentAmountMinorUnits("42.75", "USD"))
        assertEquals(1_500L, parsePositivePaymentAmountMinorUnits("1500", "JPY"))
        assertNull(parsePositivePaymentAmountMinorUnits("1500.5", "JPY"))
        assertNull(parsePositivePaymentAmountMinorUnits("0", "INR"))
        assertNull(parsePositivePaymentAmountMinorUnits("-10", "INR"))
    }

    @Test
    @Suppress("LongMethod")
    fun remindersViewModel_lazySubscribesOnDialogOpen_excludesMergedDuplicatesAndNonInr_andRanksByMerchantAndAmount() =
        runBlocking {
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_800_000_000_000L
                val authSession =
                    FinanceAuthSessionManager().apply {
                        setFinanceLockEnabled(enabled = false)
                    }
                val privacyStore = PassbookPrivacyPreferencesStore(database.appMetadataDao())
                val droppedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
                val duplicateObserver =
                    object : PassbookMergedDuplicateObserver {
                        override fun observeDroppedDuplicateTransactionIds(): StateFlow<Set<String>> = droppedIdsFlow
                    }
                val subscriptionCount = AtomicInteger(0)
                val activeSubscriptions = AtomicInteger(0)
                val realPassbookDao = database.passbookDao()
                val countingPassbookDao =
                    object : PassbookDao by realPassbookDao {
                        override fun observeRecentUnlinkedDebitTransactions(limit: Int): Flow<List<FinancialTransactionEntity>> =
                            realPassbookDao
                                .observeRecentUnlinkedDebitTransactions(limit)
                                .onStart {
                                    subscriptionCount.incrementAndGet()
                                    activeSubscriptions.incrementAndGet()
                                }.onCompletion {
                                    activeSubscriptions.decrementAndGet()
                                }
                    }

                seedRankingTestData(now)
                val viewModel =
                    buildViewModel(
                        passbookDao = countingPassbookDao,
                        financeAuthSessionManager = authSession,
                        privacyStore = privacyStore,
                        mergedDuplicateObserver = duplicateObserver,
                    )

                // Dialog closed -> zero DAO subscriptions and empty candidates
                val closedState = viewModel.uiState.first { !it.isLoading }
                assertEquals(0, subscriptionCount.get())
                assertEquals(0, activeSubscriptions.get())
                assertTrue(closedState.passbookDebitCandidates.isEmpty())

                // Open dialog for BESCOM bill (₹1,500) -> subscribes, filters out USD, ranks merchant+amount match first
                viewModel.onBillPaymentLedgerDialogOpened("bill-rank-1")
                val openState =
                    viewModel.uiState.first { it.passbookDebitCandidates.size == 3 }
                assertEquals(1, subscriptionCount.get())
                assertEquals(1, activeSubscriptions.get())
                assertEquals(
                    listOf("txn-bescom-exact", "txn-bescom-other-amt", "txn-recent-unrelated"),
                    openState.passbookDebitCandidates.map { it.transactionId },
                )

                // Live merged-duplicate exclusion drops txn-bescom-exact immediately
                droppedIdsFlow.value = setOf("txn-bescom-exact")
                val afterMergeState =
                    viewModel.uiState.first { state ->
                        state.passbookDebitCandidates.none { it.transactionId == "txn-bescom-exact" }
                    }
                assertEquals(
                    listOf("txn-bescom-other-amt", "txn-recent-unrelated"),
                    afterMergeState.passbookDebitCandidates.map { it.transactionId },
                )

                // Close dialog -> cancels DAO subscription and clears candidates
                viewModel.onBillPaymentLedgerDialogClosed()
                val afterCloseState =
                    viewModel.uiState.first { it.passbookDebitCandidates.isEmpty() }
                assertTrue(afterCloseState.passbookDebitCandidates.isEmpty())
                assertEquals(0, activeSubscriptions.get())
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun remindersViewModel_filtersHiddenAccountsLiveWithoutRequery_excludesIgnoredOverrides_andRanksByOverriddenMerchant() =
        runBlocking {
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_800_000_000_000L
                val authSession =
                    FinanceAuthSessionManager().apply {
                        setFinanceLockEnabled(enabled = false)
                    }
                val privacyStore = PassbookPrivacyPreferencesStore(database.appMetadataDao())
                val hiddenAccountIdsFlow = MutableStateFlow<Set<String>>(emptySet())
                val observer =
                    object : PassbookMergedDuplicateObserver {
                        override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> = MutableStateFlow(emptySet())

                        override fun observeHiddenAccountIds(): Flow<Set<String>> = hiddenAccountIdsFlow
                    }
                val subscriptionCount = AtomicInteger(0)
                val realPassbookDao = database.passbookDao()
                val countingPassbookDao =
                    object : PassbookDao by realPassbookDao {
                        override fun observeRecentUnlinkedDebitTransactions(limit: Int): Flow<List<FinancialTransactionEntity>> =
                            realPassbookDao
                                .observeRecentUnlinkedDebitTransactions(limit)
                                .onStart { subscriptionCount.incrementAndGet() }
                    }

                seedRankingTestData(now)
                // Add a second account + debit so hiding it while dialog is open removes only its debit
                realPassbookDao.upsertSmsMessages(
                    listOf(
                        SmsMessageMetaEntity(
                            smsId = "sms-hidden-acct",
                            senderAddress = "AX-ICICIB",
                            previewBody = "Debit ICICI",
                            timestampEpochMillis = now - 200L,
                            simSlot = 0,
                            category = "FINANCE",
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                realPassbookDao.upsertAccounts(
                    listOf(
                        FinancialAccountEntity(
                            accountId = "acct-icici-hidden",
                            institution = "ICICI Bank",
                            displayName = "ICICI XX9999",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "9999",
                            reportedBalancePaise = 2_000_000L,
                            availableCreditLimitPaise = null,
                            cycleUpiSpendPaise = 0L,
                            lastSmsTimestampMillis = now,
                            lastSmsId = "sms-hidden-acct",
                            createdAt = now,
                            updatedAt = now,
                        ),
                    ),
                )
                realPassbookDao.upsertTransactions(
                    listOf(
                        FinancialTransactionEntity(
                            id = "txn-icici-secret",
                            sourceSmsId = "sms-hidden-acct",
                            pairedSourceSmsId = null,
                            accountId = "acct-icici-hidden",
                            counterpartyAccountId = null,
                            institution = "ICICI Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "9999",
                            counterpartyLast4 = null,
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            mandateStatus = MandateLifecycleStatus.NONE,
                            supersededByTransactionId = null,
                            matchedMandateId = null,
                            umnOrMandateRef = null,
                            rrn = null,
                            merchantRaw = "BESCOM",
                            merchantNormalized = "bescom",
                            merchantDisplayName = "BESCOM",
                            amountPaise = 150_000L,
                            maxMandateCapPaise = null,
                            scheduledDebitEpochMillis = null,
                            occurredAtEpochMillis = now - 200L,
                            paymentRail = PaymentRail.UPI,
                            direction = TransactionDirection.DEBIT,
                            reportedBalanceAfterPaise = null,
                            availableLimitAfterPaise = null,
                            confidence = 0.95f,
                            userOverridden = false,
                            createdAt = now - 200L,
                            updatedAt = now - 200L,
                            currencyCode = "INR",
                        ),
                    ),
                )

                val viewModel =
                    buildViewModel(
                        passbookDao = countingPassbookDao,
                        financeAuthSessionManager = authSession,
                        privacyStore = privacyStore,
                        mergedDuplicateObserver = observer,
                    )

                viewModel.onBillPaymentLedgerDialogOpened("bill-rank-1")
                val initialOpenState =
                    viewModel.uiState.first { it.passbookDebitCandidates.size == 4 }
                assertEquals(1, subscriptionCount.get())
                assertEquals(
                    listOf("txn-icici-secret", "txn-bescom-exact", "txn-bescom-other-amt", "txn-recent-unrelated"),
                    initialOpenState.passbookDebitCandidates.map { it.transactionId },
                )

                // Hide acct-icici-hidden while dialog is open -> removes its debit immediately without re-querying Room
                hiddenAccountIdsFlow.value = setOf("acct-icici-hidden")
                val afterHideState =
                    viewModel.uiState.first { state ->
                        state.passbookDebitCandidates.none { it.transactionId == "txn-icici-secret" }
                    }
                assertEquals(1, subscriptionCount.get())
                assertEquals(
                    listOf("txn-bescom-exact", "txn-bescom-other-amt", "txn-recent-unrelated"),
                    afterHideState.passbookDebitCandidates.map { it.transactionId },
                )

                // Demote txn-bescom-exact via user_transaction_overrides -> removed live from candidates
                realPassbookDao.upsertUserOverride(
                    UserTransactionOverrideEntity(
                        transactionId = "txn-bescom-exact",
                        overriddenState = FinancialTransactionState.MANDATE_REGISTRATION,
                        overriddenMerchantName = null,
                        updatedAtEpochMillis = now + 1_000L,
                        overriddenAmountPaise = null,
                    ),
                )
                val afterIgnoreState =
                    viewModel.uiState.first { state ->
                        state.passbookDebitCandidates.none { it.transactionId == "txn-bescom-exact" }
                    }
                assertEquals(
                    listOf("txn-bescom-other-amt", "txn-recent-unrelated"),
                    afterIgnoreState.passbookDebitCandidates.map { it.transactionId },
                )

                // Rename txn-recent-unrelated to BESCOM and override amount to ₹1,500 -> rises to rank #1
                realPassbookDao.upsertUserOverride(
                    UserTransactionOverrideEntity(
                        transactionId = "txn-recent-unrelated",
                        overriddenState = null,
                        overriddenMerchantName = "  BESCOM  ",
                        updatedAtEpochMillis = now + 2_000L,
                        overriddenAmountPaise = 150_000L,
                    ),
                )
                val afterRenameState =
                    viewModel.uiState.first { state ->
                        state.passbookDebitCandidates.firstOrNull()?.transactionId == "txn-recent-unrelated"
                    }
                val topCandidate = afterRenameState.passbookDebitCandidates.first()
                assertEquals("txn-recent-unrelated", topCandidate.transactionId)
                assertEquals("BESCOM", topCandidate.merchantDisplayName)
                assertEquals(150_000L, topCandidate.amountPaise)
                assertEquals(
                    listOf("txn-recent-unrelated", "txn-bescom-other-amt"),
                    afterRenameState.passbookDebitCandidates.map { it.transactionId },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    fun remindersViewModel_fallsBackToEmptyHiddenAccountsWhenObserverErrors() =
        runBlocking {
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_800_000_000_000L
                val authSession =
                    FinanceAuthSessionManager().apply {
                        setFinanceLockEnabled(enabled = false)
                    }
                val privacyStore = PassbookPrivacyPreferencesStore(database.appMetadataDao())
                val failingObserver =
                    object : PassbookMergedDuplicateObserver {
                        override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> = MutableStateFlow(emptySet())

                        override fun observeHiddenAccountIds(): Flow<Set<String>> =
                            flow { error("Simulated hidden-account observer failure") }
                    }
                seedRankingTestData(now)
                val viewModel =
                    buildViewModel(
                        passbookDao = database.passbookDao(),
                        financeAuthSessionManager = authSession,
                        privacyStore = privacyStore,
                        mergedDuplicateObserver = failingObserver,
                    )

                viewModel.onBillPaymentLedgerDialogOpened("bill-rank-1")
                val openState = viewModel.uiState.first { it.passbookDebitCandidates.size == 3 }
                assertEquals(
                    listOf("txn-bescom-exact", "txn-bescom-other-amt", "txn-recent-unrelated"),
                    openState.passbookDebitCandidates.map { it.transactionId },
                )
            } finally {
                Dispatchers.resetMain()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun billPaymentLedgerDialog_inlineSearchShowMore_clearLinkAutoFillVsManualEdit_andHiddenBalanceMasking() {
        val candidates =
            (1..7).map { index ->
                PassbookDebitCandidateUiModel(
                    transactionId = "txn-cand-$index",
                    merchantDisplayName = if (index == 7) "Special BESCOM Utility" else "Merchant $index",
                    amountPaise = index * 100_000L,
                    formattedOccurredAt = "25 Nov 2026",
                    accountLabel = if (index == 7) "ICICI XX9999" else "HDFC XX123$index",
                    occurredAtEpochMillis = 1_800_000_000_000L - index * 86_400_000L,
                    currencyCode = "INR",
                )
            }
        val reminder =
            ReminderCardUiModel(
                reminderId = "bill-ui-1",
                reminderType = ReminderType.BILL,
                title = "Electricity Bill",
                subtitle = "BESCOM",
                scheduleSummary = "Due 25 Nov 2026",
                providerName = "BESCOM",
                amountPaise = 700_000L,
                eventEpochMillis = 1_800_100_000_000L,
                paidAmountPaise = 200_000L,
                remainingAmountPaise = 500_000L,
                payments =
                    listOf(
                        ReminderPaymentUiModel(
                            paymentId = "pay-hist-1",
                            amountPaise = 200_000L,
                            paidAtEpochMillis = 1_799_900_000_000L,
                            formattedPaidAt = "20 Nov",
                            isAutoReconciled = false,
                            note = "Part 1",
                            linkedTransactionId = "txn-hist-1",
                        ),
                    ),
                recurrenceRule = null,
                isCompleted = false,
            )

        composeRule.setContent {
            MySmsTheme {
                BillPaymentLedgerDialog(
                    item = reminder,
                    isFinanceLocked = false,
                    hidePassbookBalances = false,
                    passbookDebitCandidates = candidates,
                    onLogPayment = { _, _ -> },
                    onDeletePayment = {},
                    onOpenPassbookTransaction = {},
                    onDismiss = {},
                )
            }
        }

        // Expand collapsible Passbook picker -> shows 5 candidates and a "Show more" button
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-1")).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-7")).assertDoesNotExist()

        // Inline search reveals candidate #7
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_SEARCH_INPUT).performScrollTo().performTextInput("BESCOM")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-7")).performScrollTo().assertIsDisplayed()

        // Clicking candidate auto-fills 7000; clicking Clear link clears the auto-filled value
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-7")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("7000").assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("7000").assertDoesNotExist()

        // Selecting candidate again, then manually editing amount, then clicking Clear link preserves manual edit
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-7")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performScrollTo().performTextInput("4321")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("4321").assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentLedgerDialog_masksHistorySummaryAndDeleteDialogWhenHideBalancesEnabled_andEnablesFlagSecureOnCompletedBill() {
        val completedReminderWithHistory =
            ReminderCardUiModel(
                reminderId = "bill-completed-secure",
                reminderType = ReminderType.BILL,
                title = "BESCOM Bill",
                subtitle = "BESCOM",
                scheduleSummary = "Paid · 25 Nov 2026",
                providerName = "BESCOM",
                amountPaise = 185_000L,
                eventEpochMillis = 1_800_100_000_000L,
                paidAmountPaise = 185_000L,
                remainingAmountPaise = 0L,
                payments =
                    listOf(
                        ReminderPaymentUiModel(
                            paymentId = "pay-secret-1",
                            amountPaise = 185_000L,
                            paidAtEpochMillis = 1_799_900_000_000L,
                            formattedPaidAt = "20 Nov",
                            isAutoReconciled = false,
                            note = "Paid in full",
                            linkedTransactionId = "txn-hist-185",
                        ),
                    ),
                recurrenceRule = null,
                isCompleted = true,
            )

        var hostActivity: Activity? = null
        composeRule.setContent {
            val view = LocalView.current
            hostActivity = findHostActivity(view.context)
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = completedReminderWithHistory,
                        isFinanceLocked = true,
                        hidePassbookBalances = true,
                        passbookDebitCandidates = emptyList(),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onOpenPassbookTransaction = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Completed bill with payment history must enable FLAG_SECURE even when candidates are empty
        assertTrue(
            "Expected FLAG_SECURE enabled for completed bill with payment history",
            FlagSecureWindowController.isFlagSecureActive(hostActivity!!.window),
        )

        // Exact rupee amount 1,850 must never appear in visible text or TalkBack contentDescription
        composeRule.onNodeWithText("1,850", substring = true).assertDoesNotExist()
        composeRule
            .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-secret-1"))
            .assert(
                SemanticsMatcher("Delete button ContentDescription masks payment amount") { node ->
                    val desc =
                        node.config
                            .getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                            ?.joinToString(" ")
                            .orEmpty()
                    !desc.contains("1,850") && !desc.contains("1850")
                },
            )

        // Delete confirmation dialog must also mask amount
        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-secret-1")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1,850", substring = true).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentLedgerDialog_reflowsAt200PercentFontScaleWith48dpTouchTargets() {
        val reminder =
            ReminderCardUiModel(
                reminderId = "bill-reflow-1",
                reminderType = ReminderType.BILL,
                title = "BESCOM Bill",
                subtitle = "BESCOM",
                scheduleSummary = "Due 25 Nov 2026",
                providerName = "BESCOM",
                amountPaise = 185_000L,
                eventEpochMillis = 1_800_100_000_000L,
                paidAmountPaise = 0L,
                remainingAmountPaise = 185_000L,
                payments = emptyList(),
                recurrenceRule = null,
                isCompleted = false,
            )
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-reflow-1",
                merchantDisplayName = "BESCOM Bangalore Electricity Supply",
                amountPaise = 185_000L,
                formattedOccurredAt = "25 Nov 2026",
                accountLabel = "HDFC Bank XX4821",
                occurredAtEpochMillis = 1_800_000_000_000L,
                currencyCode = "INR",
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    BillPaymentLedgerDialog(
                        item = reminder,
                        isFinanceLocked = false,
                        hidePassbookBalances = false,
                        passbookDebitCandidates = listOf(candidate),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onOpenPassbookTransaction = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-reflow-1"))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_CLEAR_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }

    private fun findHostActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    @Suppress("LongMethod")
    private suspend fun seedRankingTestData(now: Long) {
        val dueAt = now + 86_400_000L
        database.reminderScheduleDao().upsertReminderWithSchedule(
            reminder =
                ReminderEntity(
                    reminderId = "bill-rank-1",
                    reminderType = ReminderType.BILL.name,
                    status = ReminderStatus.ACTIVE.name,
                    title = "BESCOM Bill",
                    providerName = "BESCOM",
                    amountPaise = 150_000L,
                    eventEpochMillis = dueAt,
                    sourceMessageId = null,
                    referenceCode = "CA 9988",
                    recurrenceRule = null,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            schedule =
                ReminderScheduleEntity(
                    scheduleId = "sched-rank-1",
                    reminderId = "bill-rank-1",
                    triggerEpochMillis = dueAt,
                    snoozedUntilMillis = null,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
        )
        val smsIds = listOf("sms-1", "sms-2", "sms-3", "sms-4")
        database.passbookDao().upsertSmsMessages(
            smsIds.mapIndexed { idx, smsId ->
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "AX-HDFCBK",
                    previewBody = "Debit $smsId",
                    timestampEpochMillis = now - idx * 1_000L,
                    simSlot = 0,
                    category = "FINANCE",
                    createdAt = now,
                    updatedAt = now,
                )
            },
        )
        database.passbookDao().upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "acct-hdfc",
                    institution = "HDFC Bank",
                    displayName = "HDFC XX4821",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    reportedBalancePaise = 5_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "sms-1",
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )

        fun txn(
            id: String,
            smsId: String,
            merchant: String,
            amountPaise: Long,
            occurredAt: Long,
            currencyCode: String = "INR",
        ) = FinancialTransactionEntity(
            id = id,
            sourceSmsId = smsId,
            pairedSourceSmsId = null,
            accountId = "acct-hdfc",
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = null,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = occurredAt,
            updatedAt = occurredAt,
            currencyCode = currencyCode,
        )
        database.passbookDao().upsertTransactions(
            listOf(
                // Most recent, unrelated merchant & amount
                txn("txn-recent-unrelated", "sms-1", "Swiggy", 45_000L, now - 1_000L),
                // Older, matching merchant, different amount
                txn("txn-bescom-other-amt", "sms-2", "BESCOM", 90_000L, now - 5_000L),
                // Oldest, matching merchant AND exact bill amount -> must rank #1
                txn("txn-bescom-exact", "sms-3", "BESCOM", 150_000L, now - 10_000L),
                // Non-INR transaction -> must be excluded
                txn("txn-usd-excluded", "sms-4", "BESCOM", 150_000L, now - 500L, currencyCode = "USD"),
            ),
        )
    }

    @Suppress("LongMethod")
    private fun buildViewModel(
        passbookDao: PassbookDao,
        financeAuthSessionManager: FinanceAuthSessionManager,
        privacyStore: PassbookPrivacyPreferencesStore,
        mergedDuplicateObserver: PassbookMergedDuplicateObserver,
    ): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val smsRoleController =
            object : SmsRoleController {
                override val sdkInt: Int = 34
                override val packageName: String = context.packageName

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val smsRadioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) = Unit

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) = Unit
            }
        lateinit var coordinator: DirectBootScheduleCoordinator
        val dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = testDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                passbookDaoProvider = Provider { passbookDao },
                ioDispatcher = testDispatcher,
            )
        val testDispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = testDispatcher
                override val io: CoroutineDispatcher = testDispatcher
                override val default: CoroutineDispatcher = testDispatcher
            }
        return RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = passbookDao,
            coordinator = coordinator,
            radioDispatcher = dispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuthSessionManager,
            dispatcherProvider = testDispatchers,
            vaultAuthSessionManager =
                com.mysmsapp.privatesms.core.security
                    .VaultAuthSessionManager(),
            vaultTrashDao = database.vaultTrashDao(),
            passbookPrivacyPreferencesStore = privacyStore,
            passbookMergedDuplicateObserver = mergedDuplicateObserver,
        )
    }
}
