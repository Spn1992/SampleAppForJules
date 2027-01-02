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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
class WaveN1446PastCyclePaymentHistoryTest {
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
    fun `settling recurring bill exposes pastCycleGroups and deleting past row leaves active cycle intact`() =
        runBlocking {
            val now = 1_800_000_000_000L
            seedRecurringBill(reminderId = "bill-rec-hist", amountPaise = 250_000L, now = now)
            val viewModel = buildViewModel()

            withTimeout(5_000L) {
                viewModel.uiState.first { it.activeReminders.any { r -> r.reminderId == "bill-rec-hist" } }
            }

            viewModel.onLogPartialPayment(reminderId = "bill-rec-hist", amountPaise = 250_000L, note = "Paid in full")
            val settledState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.any { it.reminderId == "bill-rec-hist" && it.pastCycleGroups.isNotEmpty() }
                    }
                }
            val advancedCard = settledState.activeReminders.single { it.reminderId == "bill-rec-hist" }
            assertEquals(0L, advancedCard.paidAmountPaise)
            assertEquals(250_000L, advancedCard.remainingAmountPaise)
            assertTrue(advancedCard.payments.isEmpty())
            assertEquals(1, advancedCard.pastCycleGroups.size)
            assertEquals(250_000L, advancedCard.pastCycleGroups.single().totalPaidAmountPaise)

            val pastPaymentId =
                advancedCard.pastCycleGroups
                    .single()
                    .payments
                    .single()
                    .paymentId
            viewModel.onDeleteBillPayment(pastPaymentId)
            val afterDelete =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.activeReminders.any { it.reminderId == "bill-rec-hist" && it.pastCycleGroups.isEmpty() }
                    }
                }
            val remainingCard = afterDelete.activeReminders.single { it.reminderId == "bill-rec-hist" }
            assertEquals(0L, remainingCard.paidAmountPaise)
            assertEquals(250_000L, remainingCard.remainingAmountPaise)
            assertTrue(remainingCard.pastCycleGroups.isEmpty())
        }

    @Test
    fun `past cycles section collapses by default, expands with rows, links Passbook, and shows cycle-aware delete copy`() {
        val openedPassbookTxns = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        val item = sampleRecurringCardWithPastCycles()
        val app = ApplicationProvider.getApplicationContext<Application>()

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = item,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = { deletedIds += it },
                        onOpenPassbookTransaction = { openedPassbookTxns += it },
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.reminder_bill_payment_past_cycles_title)).performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onNodeWithTag(RemindersTestTags.paymentPastCycleGroup(PAST_CYCLE_ONE)).assertDoesNotExist()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(RemindersTestTags.paymentPastCycleGroup(PAST_CYCLE_ONE)).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag(RemindersTestTags.openPaymentPassbookButton("pay-past-1")).performScrollTo().performClick()
        assertEquals(listOf("txn-past-linked"), openedPassbookTxns)

        composeRule.onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-past-1")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("without changing your current billing cycle balance", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("pay-past-1"), deletedIds)
    }

    @Test
    fun `availableCandidates excludes Passbook transactions already linked in prior cycles`() {
        val pastLinkedCandidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-past-linked",
                merchantDisplayName = "BESCOM Old",
                amountPaise = 120_000L,
                formattedOccurredAt = "Feb 14",
                accountLabel = "HDFC ••••4821",
                occurredAtEpochMillis = PAST_CYCLE_ONE,
            )
        val freshCandidate =
            PassbookDebitCandidateUiModel(
                transactionId = "txn-fresh-1",
                merchantDisplayName = "BESCOM New",
                amountPaise = 120_000L,
                formattedOccurredAt = "Mar 14",
                accountLabel = "HDFC ••••4821",
                occurredAtEpochMillis = CURRENT_CYCLE,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleRecurringCardWithPastCycles(),
                        passbookDebitCandidates = listOf(pastLinkedCandidate, freshCandidate),
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-past-linked")).assertDoesNotExist()
        composeRule.onNodeWithTag(RemindersTestTags.paymentLinkCandidateRow("txn-fresh-1")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `hidePassbookBalances masks past cycle subtotals and rows with accessible spoken descriptions`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val hiddenCd = app.getString(R.string.reminder_bill_payment_amount_hidden_cd)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    BillPaymentLedgerDialog(
                        item = sampleRecurringCardWithPastCycles(),
                        hidePassbookBalances = true,
                        onLogPayment = { _, _ -> },
                        onDeletePayment = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1,200", substring = true).assertDoesNotExist()
        composeRule
            .onNodeWithText("Paid ₹•••••")
            .performScrollTo()
            .assertIsDisplayed()
            .assertContentDescriptionContains(hiddenCd, substring = true)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    fun `active card label indicates past cycle history and opens sheet`() {
        val item = sampleRecurringCardWithPastCycles()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedActionLabel =
            app.resources.getQuantityString(
                R.plurals.reminder_bill_payment_log_with_history_action,
                item.pastCycleGroups.size,
                item.pastCycleGroups.size,
            )

        composeRule.setContent {
            MySmsTheme {
                RemindersScreen(
                    state = RemindersUiState(activeReminders = listOf(item)),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.inlineLogPaymentAction(item.reminderId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains(expectedActionLabel, substring = true)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    fun `past cycles toggle and actions keep 48dp targets at 200 percent font scale`() {
        val item = sampleRecurringCardWithPastCycles()
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        BillPaymentLedgerDialog(
                            item = item,
                            onLogPayment = { _, _ -> },
                            onDeletePayment = {},
                            onOpenPassbookTransaction = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON)
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RemindersTestTags.openPaymentPassbookButton("pay-past-1"))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(RemindersTestTags.deletePaymentButton("pay-past-1"))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }

    private fun sampleRecurringCardWithPastCycles(): ReminderCardUiModel =
        ReminderCardUiModel(
            reminderId = "bill-past-ui-1",
            reminderType = ReminderType.BILL,
            title = "BESCOM Electricity",
            subtitle = "BESCOM",
            scheduleSummary = "Due Apr 15",
            providerName = "BESCOM",
            amountPaise = 120_000L,
            paidAmountPaise = 0L,
            remainingAmountPaise = 120_000L,
            payments = emptyList(),
            pastCycleGroups =
                listOf(
                    ReminderPaymentCycleGroupUiModel(
                        cycleEventEpochMillis = PAST_CYCLE_ONE,
                        formattedCycleDueDate = "Mar 15, 2026",
                        totalPaidAmountPaise = 120_000L,
                        payments =
                            listOf(
                                ReminderPaymentUiModel(
                                    paymentId = "pay-past-1",
                                    amountPaise = 120_000L,
                                    paidAtEpochMillis = PAST_CYCLE_ONE - 3_600_000L,
                                    formattedPaidAt = "Mar 14, 10:00 AM",
                                    isAutoReconciled = false,
                                    note = "March UPI",
                                    linkedTransactionId = "txn-past-linked",
                                ),
                            ),
                    ),
                ),
            eventEpochMillis = CURRENT_CYCLE,
            recurrenceRule = "FREQ=MONTHLY",
        )

    private suspend fun seedRecurringBill(
        reminderId: String,
        amountPaise: Long,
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
                recurrenceRule = "FREQ=MONTHLY",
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

    private fun buildViewModel(): RemindersViewModel {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore = DirectBootTriggerIndexStore(context, TestWrappingKeyProvider(wrappingKey))
        val exactAlarmCapability = TestExactAlarmCapability()
        lateinit var coordinator: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = TestSmsRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, TestInboxSorter()),
                smsRoleController = TestSmsRoleController(context.packageName),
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
                fallbackWorkScheduler = TestFallbackWorkScheduler(),
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return RemindersViewModel(
            reminderDao = database.reminderScheduleDao(),
            ledgerDao = database.scheduledMessageLedgerDao(),
            passbookDao = database.passbookDao(),
            coordinator = coordinator,
            radioDispatcher = radioDispatcher,
            exactAlarmCapability = exactAlarmCapability,
            financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
        )
    }

    private class TestWrappingKeyProvider(
        private val key: SecretKey,
    ) : DirectBootWrappingKeyProvider {
        override fun getOrCreateWrappingKey(): SecretKey = key
    }

    private class TestExactAlarmCapability : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = true

        override fun createRequestExactAlarmIntent(): Intent = Intent("TEST_EXACT_ALARM")
    }

    private class TestSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class TestInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

    private class TestSmsRadioTransport : SmsRadioTransport {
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

    private class TestFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }

    private companion object {
        const val CURRENT_CYCLE = 1_800_100_000_000L
        const val PAST_CYCLE_ONE = 1_797_508_000_000L
    }
}
