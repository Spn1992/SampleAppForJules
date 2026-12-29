package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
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
import kotlinx.coroutines.withTimeout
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1046BillPaymentLedgerSafeguardsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_900_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        application = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun deleteManualPayment_requiresConfirmationNamingAmount_andCancelDoesNotDelete() {
        var deletedId: String? = null
        val bill = sampleBillReminder()
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = bill,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = { deletedId = it },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual")).performScrollTo().performClick()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()

        val formattedManual = InrCurrencyFormatter.formatRupeesFromPaise(150_000L)
        composeRule
            .onNodeWithText(
                application.getString(R.string.reminder_bill_payment_delete_manual_confirm_body, formattedManual),
            ).assertIsDisplayed()

        // Cancelling keeps payment
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_DISMISS_BUTTON).performClick()
        assertNull(deletedId)

        // Confirming deletes payment
        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-manual")).performScrollTo().performClick()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_BUTTON).performClick()
        assertEquals("pay-manual", deletedId)
    }

    @Test
    fun deleteAutoReconciledPayment_warnsThatDeletingStopsAutomaticSmsMatching() {
        var deletedId: String? = null
        val bill = sampleBillReminder()
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = bill,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = { deletedId = it },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-auto")).performScrollTo().performClick()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()

        val formattedAuto = InrCurrencyFormatter.formatRupeesFromPaise(200_000L)
        val expectedWarning =
            application.getString(R.string.reminder_bill_payment_delete_auto_confirm_body, formattedAuto)
        assertTrue(expectedWarning.contains("stops automatic SMS matching"))
        composeRule.onNodeWithText(expectedWarning).assertIsDisplayed()
        assertNull(deletedId)

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_BUTTON).performClick()
        assertEquals("pay-auto", deletedId)
    }

    @Test
    fun asyncPaymentSave_disablesDuplicateSubmissions_preservesInputsOnFailure_andClearsOnlyOnSuccess() {
        var isSaving by mutableStateOf(false)
        var successToken by mutableStateOf(0L)
        var errorText by mutableStateOf<String?>(null)
        var submitCount = 0

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        onLogPayment = { _, _ ->
                            submitCount++
                            isSaving = true
                        },
                        onDeletePayment = {},
                        onDismiss = {},
                        isSavingPayment = isSaving,
                        paymentSaveSuccessToken = successToken,
                        paymentErrorMessage = errorText,
                        onClearPaymentFeedback = { errorText = null },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextInput("750")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_NOTE_INPUT).performTextInput("NEFT ref")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        // In flight: button disabled, inputs preserved
        assertEquals(1, submitCount)
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).assertTextContains("750")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_NOTE_INPUT).assertTextContains("NEFT ref")

        // Simulate failure: inputs remain preserved and failure message displays
        isSaving = false
        errorText = application.getString(R.string.reminders_error_save)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_ERROR_MESSAGE).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).assertTextContains("750")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_NOTE_INPUT).assertTextContains("NEFT ref")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).assertIsEnabled()

        // Simulate retry & success: inputs clear
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, submitCount)
        isSaving = false
        errorText = null
        successToken++
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).assertTextContains("")
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_NOTE_INPUT).assertTextContains("")
    }

    @Test
    fun viewModel_onLogPartialPayment_failurePreservesSuccessTokenAndEmitsError() =
        runBlocking {
            val reminderDao = database.reminderScheduleDao()
            val dueEpoch = nowMillis + 86_400_000L
            reminderDao.upsertRemindersWithSchedulesBatch(
                reminders =
                    listOf(
                        ReminderEntity(
                            reminderId = "bill-fail-1",
                            sourceMessageId = null,
                            reminderType = ReminderType.BILL.name,
                            title = "Gas Bill",
                            providerName = "IGL",
                            eventEpochMillis = dueEpoch,
                            amountPaise = 200_000L,
                            referenceCode = null,
                            status = ReminderStatus.ACTIVE.name,
                            recurrenceRule = null,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
                schedules =
                    listOf(
                        ReminderScheduleEntity(
                            scheduleId = "sched-fail-1",
                            reminderId = "bill-fail-1",
                            triggerEpochMillis = dueEpoch,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
            )

            // Locked device simulates coordinator failure during logManualBillPaymentWithOutcome
            val viewModel = buildViewModel(userUnlocked = false)
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.activeReminders.size == 1 } }

            viewModel.onLogPartialPayment(reminderId = "bill-fail-1", amountPaise = 100_000L, note = "UPI")

            val failedEvent = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertEquals(RemindersUiEvent.ReminderMutationFailed(R.string.reminders_error_save), failedEvent)
            val state =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.billPaymentErrorReminderId == "bill-fail-1" }
                }
            assertEquals(0L, state.billPaymentSaveSuccessToken)
            assertEquals(R.string.reminders_error_save, state.billPaymentErrorMessageRes)
            assertNull(state.savingBillPaymentReminderId)
        }

    @Test
    @Suppress("LongMethod")
    fun viewModel_onLogPartialPayment_settlingRecurringBillSurfacesNextDueDateConfirmation(): Unit =
        runBlocking {
            val reminderDao = database.reminderScheduleDao()
            val dueEpoch = nowMillis + 86_400_000L
            reminderDao.upsertRemindersWithSchedulesBatch(
                reminders =
                    listOf(
                        ReminderEntity(
                            reminderId = "bill-rec-vm",
                            sourceMessageId = null,
                            reminderType = ReminderType.BILL.name,
                            title = "Broadband Bill",
                            providerName = "ACT",
                            eventEpochMillis = dueEpoch,
                            amountPaise = 100_000L,
                            referenceCode = null,
                            status = ReminderStatus.ACTIVE.name,
                            recurrenceRule = "FREQ=MONTHLY",
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
                schedules =
                    listOf(
                        ReminderScheduleEntity(
                            scheduleId = "sched-rec-vm",
                            reminderId = "bill-rec-vm",
                            triggerEpochMillis = dueEpoch,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
            )

            val viewModel = buildViewModel(userUnlocked = true)
            viewModel.currentTimeMillisProvider = { nowMillis }
            withTimeout(5_000L) { viewModel.uiState.first { !it.isLoading && it.activeReminders.size == 1 } }

            viewModel.onLogPartialPayment(reminderId = "bill-rec-vm", amountPaise = 100_000L, note = "Paid full")

            val settledEvent = withTimeout(5_000L) { viewModel.uiEvents.first() }
            assertTrue(settledEvent is RemindersUiEvent.RecurringBillCycleSettled)
            val settled = settledEvent as RemindersUiEvent.RecurringBillCycleSettled
            assertEquals("bill-rec-vm", settled.reminderId)
            assertEquals("Broadband Bill", settled.title)
            assertTrue(settled.formattedNextDueDate.isNotBlank())

            val state =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.billPaymentSettlementReminderId == "bill-rec-vm" && it.billPaymentSaveSuccessToken == 1L
                    }
                }
            assertEquals(settled.formattedNextDueDate, state.billPaymentSettlementNextDueDate)

            // Verify dialog renders the settlement confirmation visibly
            val updatedReminder = state.activeReminders.single { it.reminderId == "bill-rec-vm" }
            val expectedNotice =
                application.getString(
                    R.string.reminder_bill_payment_cycle_settled_format,
                    settled.formattedNextDueDate,
                )
            composeRule.setContent {
                MySmsTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        BillPaymentLedgerDialog(
                            item = updatedReminder,
                            onLogPayment = { _, _ -> },
                            onDeletePayment = {},
                            onDismiss = {},
                            settlementNoticeMessage = expectedNotice,
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_SETTLEMENT_NOTICE).assertIsDisplayed()
            composeRule.onNode(hasText(expectedNotice)).assertIsDisplayed()
        }

    @Suppress("LongMethod")
    private fun buildViewModel(userUnlocked: Boolean): RemindersViewModel {
        val ioDispatcher = UnconfinedTestDispatcher()
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val wrappingKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                application,
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
            )
        val reminderDao = database.reminderScheduleDao()
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = application,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(application),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport =
                    object : SmsRadioTransport {
                        override fun sendSinglePart(
                            subId: Int?,
                            recipientAddress: String,
                            text: String,
                            sentIntent: android.app.PendingIntent,
                        ) = Unit

                        override fun sendMultipart(
                            subId: Int?,
                            recipientAddress: String,
                            parts: List<String>,
                            sentIntents: List<android.app.PendingIntent>,
                        ) = Unit
                    },
                providerStore =
                    TelephonySmsProviderStore(
                        application,
                        object : BackgroundInboxSorter {
                            override val sortingState: StateFlow<InboxSortingState> =
                                MutableStateFlow(InboxSortingState.UpToDate(0))

                            override fun syncAuthorizationState() = Unit

                            override fun startInitialSortIfAuthorized() = Unit

                            override fun refreshInboxIfAuthorized() = Unit
                        },
                    ),
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = application.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = ioDispatcher,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = application,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(application),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = userUnlocked
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { reminderDao },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = ioDispatcher,
            )
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            dispatcherProvider =
                object : DispatcherProvider {
                    override val main: CoroutineDispatcher = Dispatchers.Main
                    override val io: CoroutineDispatcher = ioDispatcher
                    override val default: CoroutineDispatcher = ioDispatcher
                },
        )
    }

    private fun sampleBillReminder(): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = "bill-hdfc",
            reminderType = ReminderType.BILL,
            title = "HDFC Credit Card",
            subtitle = "HDFC Bank",
            scheduleSummary = "Due Dec 20",
            amountPaise = 500_000L,
            paidAmountPaise = 350_000L,
            remainingAmountPaise = 150_000L,
            payments =
                listOf(
                    ReminderPaymentUiModel(
                        paymentId = "pay-manual",
                        amountPaise = 150_000L,
                        paidAtEpochMillis = 1_734_517_800_000L,
                        formattedPaidAt = "Dec 18, 10:30 AM",
                        isAutoReconciled = false,
                        note = "UPI partial",
                    ),
                    ReminderPaymentUiModel(
                        paymentId = "pay-auto",
                        amountPaise = 200_000L,
                        paidAtEpochMillis = 1_734_605_100_000L,
                        formattedPaidAt = "Dec 19, 4:15 PM",
                        isAutoReconciled = true,
                        linkedTransactionId = "txn-hdfc-9",
                    ),
                ),
        )
}
