package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.designsystem.component.SchedulePreviewFixtures
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleStatusTestTags
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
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
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h920dp-xxhdpi")
class SchedulerQueueControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: SchedulerViewModel
    private var canScheduleExactAlarmsFlag: Boolean = true
    private var exactAlarmIntentThrows: Boolean = false

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "scheduler_controls_test_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = canScheduleExactAlarmsFlag

                override fun createRequestExactAlarmIntent(): Intent {
                    if (exactAlarmIntentThrows) {
                        throw ActivityNotFoundException("No exact alarm settings activity")
                    }
                    return Intent()
                }
            }
        val notificationHelper = ScheduleNotificationHelper(context)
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
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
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
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val testDispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
            }

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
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
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )

        viewModelStore = ViewModelStore()
        val viewModelFactory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        exactAlarmCapability = exactAlarmCapability,
                        radioDispatcher = dispatcher,
                        coordinator = coordinator,
                        appContext = ApplicationProvider.getApplicationContext(),
                        dispatcherProvider = testDispatcherProvider,
                    ) as T
            }
        viewModel = ViewModelProvider(viewModelStore, viewModelFactory)[SchedulerViewModel::class.java]
    }

    @After
    fun tearDown() {
        if (::viewModelStore.isInitialized) {
            viewModelStore.clear()
        }
        if (::database.isInitialized) {
            database.close()
        }
        if (::dbFile.isInitialized) {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
    }

    @Test
    @Suppress("LongMethod")
    fun `SchedulerRoute prompts confirmation dialog before canceling scheduled card and opens two-action sheet for Needs Attention`() {
        val now = System.currentTimeMillis()
        val scheduledUuid = "11111111-1111-4111-8111-111111111111"
        val attentionUuid = "22222222-2222-4222-8222-222222222222"

        runBlocking {
            dispatcher.scheduleMessage(
                scheduleUuid = scheduledUuid,
                conversationId = 1L,
                recipientAddress = "+919820144120",
                recipientDisplayName = "Rohan Sharma",
                bodyText = "See you tomorrow morning",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
            val attentionMsg =
                dispatcher.scheduleMessage(
                    scheduleUuid = attentionUuid,
                    conversationId = 2L,
                    recipientAddress = "+919820144121",
                    recipientDisplayName = "Maa",
                    bodyText = "Reached safely",
                    subId = 1,
                    simLabel = "Airtel SIM 1",
                    scheduledForEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                )
            database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
                attentionMsg.message.copy(state = ScheduledMessageState.NEEDS_ATTENTION.name),
                attentionMsg.orderedParts,
            )
        }

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            viewModel.uiState.value.scheduledItems
                .isNotEmpty() &&
                viewModel.uiState.value.needsAttentionItems
                    .isNotEmpty()
        }
        composeRule.waitForIdle()

        // 1. Tapping "Edit or cancel" on Needs Attention opens the two-action sheet instead of deleting immediately
        composeRule
            .onNodeWithTag("edit_or_cancel_button_$attentionUuid")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_needs_attention_action_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduler_attention_edit_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("scheduler_attention_cancel_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Message must still be NEEDS_ATTENTION (not canceled!)
        runBlocking {
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(attentionUuid)
                    ?.message
                    ?.state,
            )
        }

        // Dismiss the two-action sheet
        composeRule.onNodeWithText("Dismiss").performClick()
        composeRule.waitForIdle()

        // 2. ScheduledQueueCard omits inline Edit/Cancel buttons; tapping card -> Cancel opens confirmation dialog first
        composeRule.onNodeWithTag("scheduled_edit_$scheduledUuid").assertDoesNotExist()
        composeRule.onNodeWithTag("scheduled_cancel_$scheduledUuid").assertDoesNotExist()
        composeRule
            .onNodeWithTag("scheduled_queue_card_$scheduledUuid")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_cancel_confirm_dialog").assertIsDisplayed()
        // Dismissing keeps the scheduled item
        composeRule.onNodeWithTag("scheduler_cancel_keep_button").performClick()
        composeRule.waitForIdle()
        runBlocking {
            assertEquals(
                ScheduledMessageState.SCHEDULED.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(scheduledUuid)
                    ?.message
                    ?.state,
            )
        }

        // Confirming hides immediately and commits cancellation once snackbar dismisses
        composeRule
            .onNodeWithTag("scheduled_queue_card_$scheduledUuid")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scheduler_cancel_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            runBlocking {
                database.scheduledMessageLedgerDao().getWithParts(scheduledUuid) == null
            }
        }
        runBlocking {
            assertNull(database.scheduledMessageLedgerDao().getWithParts(scheduledUuid))
        }
    }

    @Test
    fun `SchedulerRoute deep-linked action sheet cancels via single route confirmation dialog`() {
        val now = System.currentTimeMillis()
        val scheduledUuid = "33333333-3333-4333-8333-333333333333"

        runBlocking {
            dispatcher.scheduleMessage(
                scheduleUuid = scheduledUuid,
                conversationId = 3L,
                recipientAddress = "+919820144122",
                recipientDisplayName = "Aarav",
                bodyText = "Deep linked scheduled SMS",
                subId = 1,
                simLabel = "Airtel SIM 1",
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )
        }

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                    initialSelectedScheduleUuid = scheduledUuid,
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            viewModel.uiState.value.scheduledItems
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_ROW).performClick()
        composeRule.waitForIdle()

        // Sheet closes and only the route-owned confirmation dialog is shown (no duplicate sheet dialog)
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.SHEET).assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag("scheduler_cancel_confirm_dialog").assertIsDisplayed()

        composeRule.onNodeWithTag("scheduler_cancel_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            runBlocking {
                database.scheduledMessageLedgerDao().getWithParts(scheduledUuid) == null
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scheduler_cancel_confirm_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag(ScheduledMessageActionSheetTestTags.CANCEL_CONFIRM_DIALOG).assertDoesNotExist()
    }

    @Test
    fun `SchedulerRoute displays dismissible error banner when exact alarm settings fail to open`() {
        canScheduleExactAlarmsFlag = false
        exactAlarmIntentThrows = true
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        coordinator.refreshExactAlarmCapabilityState()

        composeRule.setContent {
            MySmsTheme {
                SchedulerRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onScheduleSmsClick = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            !viewModel.uiState.value.isLoading && !viewModel.uiState.value.canScheduleExactAlarms
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ScheduleStatusTestTags.ALLOW_EXACT_TIMING_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = WAIT_UNTIL_TIMEOUT_MILLIS) {
            viewModel.uiState.value.errorMessage != null
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduler_error_banner").assertIsDisplayed()
        composeRule
            .onNodeWithText("Could not open Exact Alarm settings on this device.", substring = true)
            .assertIsDisplayed()

        composeRule.onNodeWithTag("scheduler_error_dismiss_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scheduler_error_banner").assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun `SchedulerScreen renders SIM badges on scheduled and sent cards, omits when blank, and updates accessibility`() {
        val scheduledWithSim = "44444444-4444-4444-8444-444444444444"
        val scheduledBlankSim = "55555555-5555-4555-8555-555555555555"
        val sentWithSim = "66666666-6666-4666-8666-666666666666"
        val sentNoSim = "77777777-7777-4777-8777-777777777777"

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            scheduledItems =
                                listOf(
                                    ScheduledQueueItemUiModel(
                                        scheduleUuid = scheduledWithSim,
                                        recipientTitle = "Rohan Sharma",
                                        timingSubtitle = "Tomorrow, 8:30 AM · Exact time",
                                        simBadgeLabel = "Airtel SIM 1",
                                    ),
                                    ScheduledQueueItemUiModel(
                                        scheduleUuid = scheduledBlankSim,
                                        recipientTitle = "Priya Nair",
                                        timingSubtitle = "Tomorrow, 9:00 AM · Exact time",
                                        simBadgeLabel = "   ",
                                    ),
                                ),
                            sentItems =
                                listOf(
                                    ScheduledQueueItemUiModel(
                                        scheduleUuid = sentWithSim,
                                        recipientTitle = "Aarav Patel",
                                        timingSubtitle = "Yesterday, 5:00 PM · Sent (1 SMS part)",
                                        simBadgeLabel = "Jio SIM 2",
                                        isEditable = false,
                                    ),
                                    ScheduledQueueItemUiModel(
                                        scheduleUuid = sentNoSim,
                                        recipientTitle = "Devika Rao",
                                        timingSubtitle = "Yesterday, 4:00 PM · Sent (1 SMS part)",
                                        simBadgeLabel = null,
                                        isEditable = false,
                                    ),
                                ),
                        ),
                    useInternalActionSheetOnCardTap = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("scheduled_queue_card_$scheduledWithSim").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduled_sim_badge_$scheduledWithSim", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Airtel SIM 1", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduled_sim_badge_$scheduledBlankSim", useUnmergedTree = true)
            .assertDoesNotExist()

        composeRule.onNodeWithTag("scheduled_queue_card_$sentWithSim").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduled_sim_badge_$sentWithSim", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("Jio SIM 2", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("scheduled_sim_badge_$sentNoSim", useUnmergedTree = true)
            .assertDoesNotExist()

        val cardSemantics =
            composeRule
                .onNodeWithTag("scheduled_queue_card_$scheduledWithSim")
                .fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription]
                .joinToString(" ")
        assertTrue(
            "Expected interactive card contentDescription to include SIM badge, got: $cardSemantics",
            cardSemantics.contains("Airtel SIM 1"),
        )
        composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode().assertNoNestedInteractiveNodes()
        composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode().assertNoNestedInteractiveNodes()
        composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode().assertClickableNodesHaveRole()
        composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode().assertClickableNodesHaveRole()
    }

    @Test
    fun `SchedulerScreen shows disabled retry button with progress indicator and retrying confirmation banner`() {
        val attentionItem = SchedulePreviewFixtures.threePartHindiNeedsAttentionMessage()

        composeRule.setContent {
            MySmsTheme {
                SchedulerScreen(
                    state =
                        SchedulerUiState(
                            isLoading = false,
                            needsAttentionItems = listOf(attentionItem),
                            retryingScheduleUuids = setOf(attentionItem.scheduleUuid),
                            statusMessage = "Retrying failed parts…",
                            statusMessageDisplay = SchedulerStatusMessage.RetryingFailedParts,
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SchedulerTestTags.SNACKBAR_HOST).assertIsDisplayed()
        composeRule
            .onNode(hasText("Retrying failed parts…") and hasAnyAncestor(hasTestTag(SchedulerTestTags.SNACKBAR_HOST)))
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_BUTTON_PREFIX}${attentionItem.scheduleUuid}")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertTextContains("Retrying failed parts…")
        composeRule
            .onNodeWithTag("${ScheduleStatusTestTags.RETRY_FAILED_PARTS_PROGRESS_TAG_PREFIX}${attentionItem.scheduleUuid}")
            .assertIsDisplayed()
    }

    private companion object {
        const val WAIT_UNTIL_TIMEOUT_MILLIS = 10_000L
    }
}
