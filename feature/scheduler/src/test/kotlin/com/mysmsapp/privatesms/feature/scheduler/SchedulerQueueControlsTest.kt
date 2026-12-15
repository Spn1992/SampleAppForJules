package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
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
    private lateinit var viewModel: SchedulerViewModel

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "scheduler_controls_test.db").apply { delete() }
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
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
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

        lateinit var coordinator: DirectBootScheduleCoordinator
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
            )

        viewModel =
            SchedulerViewModel(
                ledgerDao = database.scheduledMessageLedgerDao(),
                exactAlarmCapability = exactAlarmCapability,
                radioDispatcher = dispatcher,
                coordinator = coordinator,
            )
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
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
        composeRule.waitUntil(timeoutMillis = 5_000L) {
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

        // 2. Tapping "Cancel" on ScheduledQueueCard shows confirmation dialog first
        composeRule
            .onNodeWithTag("scheduled_cancel_$scheduledUuid")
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

        // Confirming actually cancels the scheduled item
        composeRule
            .onNodeWithTag("scheduled_cancel_$scheduledUuid")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("scheduler_cancel_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                database.scheduledMessageLedgerDao().getWithParts(scheduledUuid) == null
            }
        }
        runBlocking {
            assertNull(database.scheduledMessageLedgerDao().getWithParts(scheduledUuid))
        }
    }
}
