package com.mysmsapp.privatesms.feature.reminders

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BillPassbookTransactionLinkTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "bill_passbook_link_${System.nanoTime()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi")
    fun completedProvenanceBadge_isClickableWith48dpTargetAndOpensPassbookTransaction() {
        val openedTransactionIds = mutableListOf<String>()
        val completedBill =
            ReminderCardUiModel(
                reminderId = "bill-auto-link",
                reminderType = ReminderType.BILL,
                title = "HDFC Credit Card Bill",
                subtitle = "HDFC Bank · Card XX4821",
                scheduleSummary = "Paid via Passbook · Nov 20",
                scheduleDisplay =
                    ReminderScheduleDisplay.Completed(
                        completedLabelRes = R.string.reminders_completed_paid_via_passbook,
                        formattedUpdatedDateTime = "Nov 20",
                    ),
                providerName = "HDFC Bank",
                amountPaise = 2_450_000L,
                eventEpochMillis = 1_795_500_000_000L,
                matchedTransactionId = "txn-cc-4821",
                isCompleted = true,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(completedReminders = listOf(completedBill)),
                    onOpenPassbookTransaction = { openedTransactionIds += it },
                )
            }
        }

        composeRule.selectReminderFilter(ReminderFilterCategory.COMPLETED)

        val expectedA11yLabel =
            ApplicationProvider
                .getApplicationContext<Application>()
                .getString(R.string.reminders_open_passbook_transaction_cd, "HDFC Credit Card Bill")
        composeRule
            .onNodeWithTag(RemindersTestTags.completedPassbookProvenanceBadge("bill-auto-link"))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(
                SemanticsMatcher("has open-in-Passbook content description") { node ->
                    node.config
                        .getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                        .any { it == expectedA11yLabel }
                },
            ).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("txn-cc-4821"), openedTransactionIds)
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentLedgerDialog_showsOpenInPassbookActionOnlyForLinkedPaymentsAndEnforcesFlagSecure() {
        val openedTransactionIds = mutableListOf<String>()
        val loggedCalls = mutableListOf<Triple<String, Long, String?>>()
        val bill =
            ReminderCardUiModel(
                reminderId = "bill-ledger-1",
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "BESCOM",
                scheduleSummary = "Due tomorrow",
                providerName = "BESCOM",
                amountPaise = 500_000L,
                eventEpochMillis = 1_795_500_000_000L,
                paidAmountPaise = 200_000L,
                remainingAmountPaise = 300_000L,
                payments =
                    listOf(
                        ReminderPaymentUiModel(
                            paymentId = "pay-linked",
                            amountPaise = 150_000L,
                            paidAtEpochMillis = 1_795_400_000_000L,
                            formattedPaidAt = "Nov 18",
                            isAutoReconciled = true,
                            note = null,
                            linkedTransactionId = "txn-linked-150",
                        ),
                        ReminderPaymentUiModel(
                            paymentId = "pay-unlinked",
                            amountPaise = 50_000L,
                            paidAtEpochMillis = 1_795_450_000_000L,
                            formattedPaidAt = "Nov 19",
                            isAutoReconciled = false,
                            note = "Cash",
                            linkedTransactionId = null,
                        ),
                    ),
            )
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-cand-300",
                merchantDisplayName = "BESCOM Online",
                amountPaise = 300_000L,
                formattedOccurredAt = "Nov 19",
                accountLabel = "HDFC Bank XX4821",
                occurredAtEpochMillis = 1_795_490_000_000L,
            )

        var hostWindow: android.view.Window? = null
        composeRule.setContent {
            val view = LocalView.current
            hostWindow = findHostActivity(view.context)?.window
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = bill,
                        passbookDebitCandidates = listOf(candidate),
                        onLogPayment = { _, _ -> },
                        onLogPaymentWithTransaction = { amountPaise, _, linkedTxnId ->
                            loggedCalls += Triple(bill.reminderId, amountPaise, linkedTxnId)
                        },
                        onDeletePayment = {},
                        onOpenPassbookTransaction = { openedTransactionIds += it },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(FlagSecureWindowController.isFlagSecureActive(requireNotNull(hostWindow)))

        composeRule
            .onNodeWithTag(RemindersTestTags.openPaymentPassbookButton("pay-unlinked"))
            .assertDoesNotExist()

        composeRule
            .onNodeWithTag(RemindersTestTags.openPaymentPassbookButton("pay-linked"))
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("txn-linked-150"), openedTransactionIds)

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-cand-300"))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(Triple("bill-ledger-1", 300_000L, "txn-cand-300")), loggedCalls)
    }

    @Test
    @Suppress("LongMethod")
    fun billPaymentLedgerDialog_hidesCandidatesWhenLockedAndRedactsAmountsWhenHideBalancesEnabled() {
        var unlockClicks = 0
        val loggedCalls = mutableListOf<Triple<String, Long, String?>>()
        val bill =
            ReminderCardUiModel(
                reminderId = "bill-privacy-1",
                reminderType = ReminderType.BILL,
                title = "Airtel Fiber",
                subtitle = "Airtel",
                scheduleSummary = "Due tomorrow",
                providerName = "Airtel",
                amountPaise = 120_000L,
                eventEpochMillis = 1_795_500_000_000L,
            )
        val candidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-secret-185",
                merchantDisplayName = "Airtel Payments",
                amountPaise = 185_000L,
                formattedOccurredAt = "Nov 19",
                accountLabel = "HDFC Bank XX4821",
                occurredAtEpochMillis = 1_795_490_000_000L,
            )

        var locked by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = bill,
                        isFinanceLocked = locked,
                        hidePassbookBalances = true,
                        passbookDebitCandidates = if (locked) emptyList() else listOf(candidate),
                        onUnlockFinanceClick = { unlockClicks += 1 },
                        onLogPayment = { _, _ -> },
                        onLogPaymentWithTransaction = { amountPaise, _, linkedTxnId ->
                            loggedCalls += Triple(bill.reminderId, amountPaise, linkedTxnId)
                        },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // While Finance Lock is active: candidate list hidden, unlock button shown
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_LOCKED_NOTICE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-secret-185")).assertDoesNotExist()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_UNLOCK_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, unlockClicks)

        // Unlock while hideBalances == true: expand picker, amount is redacted as ₹•••• and selecting does NOT leak into input
        locked = false
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-secret-185"))
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("₹••••", substring = true).fetchSemanticsNodes().size >= 2)
        composeRule.onNodeWithText("1,850", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-secret-185")).performClick()
        composeRule.waitForIdle()
        // Amount field must stay empty (not pre-filled with 1850)
        composeRule.onNodeWithText("1850").assertDoesNotExist()

        // User enters amount manually and saves -> linkedTransactionId is still attached
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performScrollTo().performTextInput("1200")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Triple("bill-privacy-1", 120_000L, "txn-secret-185")), loggedCalls)
    }

    @Test
    @Suppress("LongMethod")
    fun remindersViewModel_gatesCandidatesOnFinanceLock_observesHideBalances_andExcludesLinkedDebits() =
        runBlocking {
            Dispatchers.setMain(testDispatcher)
            try {
                val now = 1_795_000_000_000L
                val authSession =
                    FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                        configureFinancePin("2468".toCharArray())
                        setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                        lockSession()
                    }
                val privacyStore =
                    PassbookPrivacyPreferencesStore(database.appMetadataDao())
                privacyStore.setHideBalancesDefault(true)

                seedBillAndPassbookDebit(now = now)
                val viewModel = buildViewModel(financeAuthSessionManager = authSession, privacyStore = privacyStore)

                // While locked: candidates must remain empty
                val lockedState = viewModel.uiState.first { !it.isLoading && it.isFinanceLocked }
                assertTrue(lockedState.passbookDebitCandidates.isEmpty())
                assertTrue(lockedState.hidePassbookBalances)

                // After unlock while dialog is still closed: candidates remain empty (lazy-loaded)
                authSession.unlockWithBiometricSuccess()
                val unlockedClosedState =
                    viewModel.uiState.first { state ->
                        !state.isFinanceLocked
                    }
                assertTrue(unlockedClosedState.passbookDebitCandidates.isEmpty())

                // Opening the bill payment ledger dialog loads unlinked debit candidates
                viewModel.onBillPaymentLedgerDialogOpened("bill-vm-1")
                val unlockedState =
                    viewModel.uiState.first { state ->
                        !state.isFinanceLocked && state.passbookDebitCandidates.any { it.transactionId == "txn-debit-1" }
                    }
                assertEquals(1, unlockedState.passbookDebitCandidates.size)
                assertEquals("BESCOM", unlockedState.passbookDebitCandidates.single().merchantDisplayName)

                // Linking the candidate via onLogPartialPayment persists linkedTransactionId and removes it from unlinked candidates
                viewModel.onLogPartialPayment(
                    reminderId = "bill-vm-1",
                    amountPaise = 150_000L,
                    note = "Linked from picker",
                    linkedTransactionId = "txn-debit-1",
                )
                val afterLinkState =
                    viewModel.uiState.first { state ->
                        state.passbookDebitCandidates.isEmpty() &&
                            state.completedReminders.any { it.reminderId == "bill-vm-1" }
                    }
                val completedBill = afterLinkState.completedReminders.single { it.reminderId == "bill-vm-1" }
                assertEquals("txn-debit-1", completedBill.matchedTransactionId)
                assertEquals("txn-debit-1", completedBill.payments.single().linkedTransactionId)
                assertFalse(afterLinkState.isFinanceLocked)
                privacyStore.setHideBalancesDefault(false)
            } finally {
                Dispatchers.resetMain()
            }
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
    private suspend fun seedBillAndPassbookDebit(now: Long) {
        val dueAt = now + 86_400_000L
        database.reminderScheduleDao().upsertReminderWithSchedule(
            reminder =
                ReminderEntity(
                    reminderId = "bill-vm-1",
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
                    scheduleId = "sched-vm-1",
                    reminderId = "bill-vm-1",
                    triggerEpochMillis = dueAt,
                    snoozedUntilMillis = null,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
        )
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-debit-1",
                    senderAddress = "AX-HDFCBK-S",
                    previewBody = "Rs 1500 debited to BESCOM",
                    timestampEpochMillis = now - 10_000L,
                    simSlot = 0,
                    category = "FINANCE",
                    createdAt = now - 10_000L,
                    updatedAt = now - 10_000L,
                ),
            ),
        )
        database.passbookDao().upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "acct-hdfc-4821",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank XX4821",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4821",
                    reportedBalancePaise = 5_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now - 10_000L,
                    lastSmsId = "sms-debit-1",
                    createdAt = now - 10_000L,
                    updatedAt = now - 10_000L,
                ),
            ),
        )
        database.passbookDao().upsertTransactions(
            listOf(
                FinancialTransactionEntity(
                    id = "txn-debit-1",
                    sourceSmsId = "sms-debit-1",
                    pairedSourceSmsId = null,
                    accountId = "acct-hdfc-4821",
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
                    rrn = "501512345678",
                    merchantRaw = "BESCOM",
                    merchantNormalized = "bescom",
                    merchantDisplayName = "BESCOM",
                    amountPaise = 150_000L,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = now - 10_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = 5_000_000L,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = now - 10_000L,
                    updatedAt = now - 10_000L,
                ),
            ),
        )
    }

    @Suppress("LongMethod")
    private fun buildViewModel(
        financeAuthSessionManager: FinanceAuthSessionManager,
        privacyStore: PassbookPrivacyPreferencesStore,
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
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = dispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = financeAuthSessionManager,
            passbookPrivacyPreferencesStore = privacyStore,
            dispatcherProvider = testDispatchers,
        )
    }
}
