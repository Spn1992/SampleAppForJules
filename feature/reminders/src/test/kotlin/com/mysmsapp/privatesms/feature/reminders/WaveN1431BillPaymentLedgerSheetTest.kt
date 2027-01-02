package com.mysmsapp.privatesms.feature.reminders

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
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
import org.junit.Assert.assertNotNull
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
class WaveN1431BillPaymentLedgerSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
    }

    @Test
    fun billPaymentLedgerSheet_placesFormAboveCollapsiblePassbookLinkSectionAndExpandsOnToggle() {
        val candidate = sampleCandidate()
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        passbookDebitCandidates = listOf(candidate),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LEDGER_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LEDGER_CLOSE_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Form controls appear above the collapsible Passbook link toggle
        val amountBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val toggleBounds =
            composeRule
                .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected payment amount input ($amountBounds) above Passbook link toggle ($toggleBounds)",
            amountBounds.bottom <= toggleBounds.top + 1f,
        )

        // Candidates are collapsed initially
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow(candidate.transactionId)).assertDoesNotExist()

        // Expanding reveals candidates
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow(candidate.transactionId))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun billPaymentLedgerSheet_showsCircularProgressAndSavingLabelWhileSaving() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val savingLabel = app.getString(R.string.reminder_bill_payment_saving_cta)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        isSavingPayment = true,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_PROGRESS, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText(savingLabel).assertIsDisplayed()
    }

    @Test
    fun billPaymentLedgerSheet_displaysPoliteConfirmationBannerAndClearsOnInputEdit() {
        var clearedCount = 0
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleBillReminder(),
                        confirmationNoticeMessage = "Payment logged.",
                        onClearPaymentFeedback = { clearedCount += 1 },
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_CONFIRMATION_NOTICE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT).performTextInput("500")
        composeRule.waitForIdle()
        assertEquals(1, clearedCount)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    fun billPaymentLedgerSheet_preserves48dpTargetsAt200PercentFontScale() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        BillPaymentLedgerDialog(
                            item = sampleBillReminder(),
                            passbookDebitCandidates = listOf(sampleCandidate()),
                            onLogPayment = { _, _ -> },
                            onDeletePayment = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LEDGER_CLOSE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_SAVE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `RemindersViewModel emits inline confirmation on non-recurring save and delete and inline error on delete failure`() =
        runBlocking {
            val now = 1_800_000_000_000L
            seedBillReminder(reminderId = "bill-inline-1", amountPaise = 500_000L, recurrenceRule = null, now = now)
            val viewModel = buildViewModel()
            viewModel.onBillPaymentLedgerDialogOpened("bill-inline-1")

            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.reminderId == "bill-inline-1" }
                }
            }

            // Partial non-recurring save -> inline confirmation notice
            viewModel.onLogPartialPayment(reminderId = "bill-inline-1", amountPaise = 100_000L, note = "Part 1")
            val savedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.billPaymentConfirmationReminderId == "bill-inline-1" }
                }
            assertEquals(R.string.reminder_bill_payment_saved_notice, savedState.billPaymentConfirmationMessageRes)
            assertNull(savedState.billPaymentSettlementReminderId)

            val paymentId =
                savedState.activeReminders
                    .single { it.reminderId == "bill-inline-1" }
                    .payments
                    .single()
                    .paymentId

            // Delete while ledger is open -> inline deletion confirmation notice
            viewModel.onDeleteBillPayment(paymentId)
            val deletedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.billPaymentConfirmationReminderId == "bill-inline-1" &&
                            it.billPaymentConfirmationMessageRes == R.string.reminder_bill_payment_deleted_notice
                    }
                }
            assertNull(deletedState.billPaymentErrorReminderId)

            // Failing delete while ledger is open -> inline error inside sheet (billPaymentErrorReminderId)
            val failingDao =
                object : ReminderScheduleDao by database.reminderScheduleDao() {
                    override suspend fun getPaymentById(paymentId: String): com.mysmsapp.privatesms.core.database.ReminderPaymentEntity? =
                        error("Simulated payment delete failure")
                }
            val failingViewModel = buildViewModel(reminderDao = failingDao)
            failingViewModel.onBillPaymentLedgerDialogOpened("bill-inline-1")
            failingViewModel.onDeleteBillPayment("pay-failing-1")

            val failedState =
                withTimeout(5_000L) {
                    failingViewModel.uiState.first { it.billPaymentErrorReminderId == "bill-inline-1" }
                }
            assertEquals(R.string.reminders_error_delete, failedState.billPaymentErrorMessageRes)
            assertNull(failedState.billPaymentConfirmationReminderId)
        }

    @Test
    fun `RemindersViewModel recurring bill settlement keeps settlement notice without duplicate confirmation`() =
        runBlocking {
            val now = 1_800_000_000_000L
            seedBillReminder(
                reminderId = "bill-recurring-1",
                amountPaise = 200_000L,
                recurrenceRule = "FREQ=MONTHLY",
                now = now,
            )
            val viewModel = buildViewModel()
            viewModel.onBillPaymentLedgerDialogOpened("bill-recurring-1")

            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.activeReminders.any { it.reminderId == "bill-recurring-1" }
                }
            }

            viewModel.onLogPartialPayment(reminderId = "bill-recurring-1", amountPaise = 200_000L, note = "Paid in full")
            val settledState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.billPaymentSettlementReminderId == "bill-recurring-1" }
                }
            assertNotNull(settledState.billPaymentSettlementNextDueDate)
            assertNull(settledState.billPaymentConfirmationReminderId)
        }

    private suspend fun seedBillReminder(
        reminderId: String,
        amountPaise: Long,
        recurrenceRule: String?,
        now: Long,
    ) {
        val dueAt = now + 86_400_000L
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                reminderType = ReminderType.BILL.name,
                status = ReminderStatus.ACTIVE.name,
                title = "BESCOM Bill",
                providerName = "BESCOM",
                amountPaise = amountPaise,
                eventEpochMillis = dueAt,
                recurrenceRule = recurrenceRule,
                createdAtEpochMillis = now - 60_000L,
                updatedAtEpochMillis = now - 60_000L,
            ),
        )
        database.reminderScheduleDao().upsertSchedules(
            listOf(
                ReminderScheduleEntity(
                    scheduleId = "sched-$reminderId",
                    reminderId = reminderId,
                    triggerEpochMillis = dueAt,
                    snoozedUntilMillis = null,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            ),
        )
    }

    private fun sampleBillReminder(): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = "bill-sheet-1",
            reminderType = ReminderType.BILL,
            title = "BESCOM Electricity",
            subtitle = "BESCOM",
            scheduleSummary = "Due tomorrow",
            providerName = "BESCOM",
            amountPaise = 500_000L,
            paidAmountPaise = 100_000L,
            remainingAmountPaise = 400_000L,
            eventEpochMillis = 1_800_100_000_000L,
        )

    private fun sampleCandidate(): PassbookDebitCandidateUiModel =
        PassbookDebitCandidateUiModel(
            transactionId = "txn-sheet-cand-1",
            merchantDisplayName = "BESCOM Online",
            amountPaise = 400_000L,
            formattedOccurredAt = "Nov 19",
            accountLabel = "HDFC Bank ••••4821",
            occurredAtEpochMillis = 1_800_050_000_000L,
        )

    @Suppress("LongMethod")
    private fun buildViewModel(reminderDao: ReminderScheduleDao = database.reminderScheduleDao()): RemindersViewModel {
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
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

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
        val radioTransport =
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
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = radioTransport,
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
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
                ioDispatcher = Dispatchers.Unconfined,
            )
        return RemindersViewModel(
            reminderDao = reminderDao,
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
        )
    }
}
