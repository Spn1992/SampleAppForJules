package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeRoute
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import com.mysmsapp.privatesms.feature.compose.ComposeViewModel
import com.mysmsapp.privatesms.feature.compose.SchedulePresetOption
import com.mysmsapp.privatesms.feature.scheduler.SchedulerDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeExitConfirmationNavigationTest {
    private var openDb: PrivateSmsDatabase? = null

    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }

            override fun finished(description: Description) {
                openDb?.close()
                openDb = null
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun composeExit_sendMessagePropagatesConfirmationBannerToInbox() {
        val viewModel = buildComposeViewModel()
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Hello from Compose")

        composeRule.setContent {
            TestInboxComposeNavHost(viewModel = viewModel)
        }

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).performClick()
        composeRule.waitForIdle()

        viewModel.onSendClicked()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(InboxTestTags.NEW_MESSAGE_FAB))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag(InboxTestTags.VAULT_STATUS_BANNER).assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER)) and
                    hasText("sending", substring = true, ignoreCase = true),
            ).assertIsDisplayed()
    }

    @Test
    fun composeExit_scheduleMessagePropagatesConfirmationBannerToInbox() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
        val viewModel = buildComposeViewModel(scheduleDb = db)
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Remind me tomorrow morning")
        viewModel.onSelectSchedulePreset(SchedulePresetOption.TOMORROW_MORNING)

        composeRule.setContent {
            TestInboxComposeNavHost(viewModel = viewModel)
        }

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).performClick()
        composeRule.waitForIdle()

        viewModel.onConfirmScheduleClicked(nowEpochMillis = 1_796_500_000_000L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(InboxTestTags.NEW_MESSAGE_FAB))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag(InboxTestTags.VAULT_STATUS_BANNER).assertIsDisplayed()
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER)) and
                    hasText("Scheduled", substring = true, ignoreCase = true),
            ).assertIsDisplayed()
    }

    @Test
    fun composeExit_backNavigationDoesNotDisplayStatusBannerOnInbox() {
        val viewModel = buildComposeViewModel()

        composeRule.setContent {
            TestInboxComposeNavHost(viewModel = viewModel)
        }

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.BACK_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue(
            composeRule
                .onAllNodes(hasText("Sent", substring = true))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun composeExit_fromConversationDeliversImmediatelyToConversationWithoutReplayingOnInbox() {
        val viewModel = buildComposeViewModel()
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Forwarded from conversation")

        composeRule.setContent {
            TestMultiDestinationComposeNavHost(
                viewModel = viewModel,
                intermediateRoute = AppRoutes.Conversation(senderAddress = "+919876543210"),
            )
        }

        composeRule.onNodeWithTag("open_intermediate_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("intermediate_open_compose_button").performClick()
        composeRule.waitForIdle()

        viewModel.onSendClicked()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag("intermediate_confirmation_text"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag("intermediate_confirmation_text").assertIsDisplayed()

        // Navigate back to Inbox and verify the confirmation does NOT replay late on Inbox.
        composeRule.onNodeWithTag("intermediate_back_to_inbox_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun composeExit_fromSchedulerDeliversImmediatelyToSchedulerWithoutReplayingOnInbox() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context).also { openDb = it }
        val viewModel = buildComposeViewModel(scheduleDb = db)
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Scheduled from scheduler")
        viewModel.onSelectSchedulePreset(SchedulePresetOption.TOMORROW_MORNING)

        composeRule.setContent {
            TestMultiDestinationComposeNavHost(
                viewModel = viewModel,
                intermediateRoute = SchedulerDestination(),
            )
        }

        composeRule.onNodeWithTag("open_intermediate_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("intermediate_open_compose_button").performClick()
        composeRule.waitForIdle()

        viewModel.onConfirmScheduleClicked(nowEpochMillis = 1_796_500_000_000L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag("intermediate_confirmation_text"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag("intermediate_confirmation_text").assertIsDisplayed()

        composeRule.onNodeWithTag("intermediate_back_to_inbox_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.NEW_MESSAGE_FAB).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(InboxTestTags.VAULT_STATUS_BANNER))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Composable
    private fun TestMultiDestinationComposeNavHost(
        viewModel: ComposeViewModel,
        intermediateRoute: Any,
    ) {
        MySmsTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = AppRoutes.Inbox,
            ) {
                composable<AppRoutes.Inbox> { inboxBackStackEntry ->
                    var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                    ConsumeComposeExitConfirmationEffect(
                        backStackEntry = inboxBackStackEntry,
                        onConfirmation = { confirmation -> inboxStatusBanner = confirmation },
                    )
                    Column {
                        TextButton(
                            onClick = { navController.navigate(intermediateRoute) },
                            modifier = Modifier.testTag("open_intermediate_button"),
                        ) {
                            Text("Open Intermediate")
                        }
                        InboxHomeScreen(
                            appName = "MySMSApp",
                            isSmsRoleHeld = true,
                            sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                            threads = emptyList(),
                            vaultTrashInventory =
                                VaultTrashInventory(
                                    vaultConversationCount = 0,
                                    vaultMessageCount = 0,
                                    vaultMmsPhotoCount = 0,
                                    isVaultBiometricLocked = true,
                                    recycleBinMessageCount = 0,
                                    recycleBinMmsCount = 0,
                                    recycleBinLeadItemTitle = null,
                                    hiddenThreads = emptyList(),
                                ),
                            statusBannerMessage = inboxStatusBanner,
                            onDismissStatusBanner = { inboxStatusBanner = null },
                            onOpenSettingsClick = {},
                            onOpenComposeClick = { navController.navigate(ComposeDestination()) },
                            onOpenVaultAndRecycleBinClick = {},
                        )
                    }
                }
                composable<AppRoutes.Conversation> { intermediateEntry ->
                    IntermediateStubScreen(
                        backStackEntry = intermediateEntry,
                        onOpenCompose = { navController.navigate(ComposeDestination()) },
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<SchedulerDestination> { intermediateEntry ->
                    IntermediateStubScreen(
                        backStackEntry = intermediateEntry,
                        onOpenCompose = { navController.navigate(ComposeDestination()) },
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<ComposeDestination> {
                    val exitComposeWithConfirmation: (String) -> Unit = { confirmation ->
                        deliverComposeExitConfirmation(
                            navController = navController,
                            confirmationMessage = confirmation,
                        )
                        navController.popBackStack()
                    }
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { navController.popBackStack() },
                        onMessageSent = exitComposeWithConfirmation,
                        onMessageScheduled = exitComposeWithConfirmation,
                        onMessageSentWithConfirmation = exitComposeWithConfirmation,
                    )
                }
            }
        }
    }

    @Composable
    private fun IntermediateStubScreen(
        backStackEntry: androidx.navigation.NavBackStackEntry,
        onOpenCompose: () -> Unit,
        onBack: () -> Unit,
    ) {
        var confirmation by remember { mutableStateOf<String?>(null) }
        ConsumeComposeExitConfirmationEffect(
            backStackEntry = backStackEntry,
            onConfirmation = { message -> confirmation = message },
        )
        Column {
            confirmation?.let { message ->
                Text(
                    text = message,
                    modifier = Modifier.testTag("intermediate_confirmation_text"),
                )
            }
            TextButton(
                onClick = onOpenCompose,
                modifier = Modifier.testTag("intermediate_open_compose_button"),
            ) {
                Text("Open Compose")
            }
            TextButton(
                onClick = onBack,
                modifier = Modifier.testTag("intermediate_back_to_inbox_button"),
            ) {
                Text("Back to Inbox")
            }
        }
    }

    @Composable
    private fun TestInboxComposeNavHost(viewModel: ComposeViewModel) {
        MySmsTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = AppRoutes.Inbox,
            ) {
                composable<AppRoutes.Inbox> { inboxBackStackEntry ->
                    var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                    ConsumeComposeExitConfirmationEffect(
                        backStackEntry = inboxBackStackEntry,
                        onConfirmation = { confirmation -> inboxStatusBanner = confirmation },
                    )
                    InboxHomeScreen(
                        appName = "MySMSApp",
                        isSmsRoleHeld = true,
                        sortingState = InboxSortingState.UpToDate(categorizedMessages = 0),
                        threads = emptyList(),
                        vaultTrashInventory =
                            VaultTrashInventory(
                                vaultConversationCount = 0,
                                vaultMessageCount = 0,
                                vaultMmsPhotoCount = 0,
                                isVaultBiometricLocked = true,
                                recycleBinMessageCount = 0,
                                recycleBinMmsCount = 0,
                                recycleBinLeadItemTitle = null,
                                hiddenThreads = emptyList(),
                            ),
                        statusBannerMessage = inboxStatusBanner,
                        onDismissStatusBanner = { inboxStatusBanner = null },
                        onOpenSettingsClick = {},
                        onOpenComposeClick = { navController.navigate(ComposeDestination()) },
                        onOpenVaultAndRecycleBinClick = {},
                    )
                }
                composable<ComposeDestination> {
                    val exitComposeWithConfirmation: (String) -> Unit = { confirmation ->
                        deliverComposeExitConfirmation(
                            navController = navController,
                            confirmationMessage = confirmation,
                        )
                        navController.popBackStack()
                    }
                    ComposeRoute(
                        viewModel = viewModel,
                        onBackClick = { navController.popBackStack() },
                        onMessageSent = exitComposeWithConfirmation,
                        onMessageScheduled = exitComposeWithConfirmation,
                        onMessageSentWithConfirmation = exitComposeWithConfirmation,
                    )
                }
            }
        }
    }

    private fun buildComposeViewModel(scheduleDb: PrivateSmsDatabase? = null): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController = buildRoleController(context)
        val custody = buildNoOpCustodyHandler(context)
        val radioDispatcher = scheduleDb?.let { buildScheduledSmsRadioDispatcher(context, it, roleController) }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custody,
            scheduledSmsRadioDispatcher = radioDispatcher,
            scheduledMessageLedgerDao = scheduleDb?.scheduledMessageLedgerDao(),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun buildRoleController(context: Context): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun buildNoOpCustodyHandler(context: Context): OutboundSmsCustodyHandler {
        val noOpGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val noOpNotifications =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() = Unit

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) = Unit
            }
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        return OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = noOpGateway,
            notificationDispatcher = noOpNotifications,
            backgroundInboxSorter = noOpSorter,
        )
    }

    private fun buildDirectBootIndexStore(context: Context): DirectBootTriggerIndexStore {
        val wrappingKey =
            KeyGenerator
                .getInstance("AES")
                .apply { init(256) }
                .generateKey()
        return DirectBootTriggerIndexStore(
            context = context,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    }

    private fun buildScheduledSmsRadioDispatcher(
        context: Context,
        db: PrivateSmsDatabase,
        roleController: SmsRoleController,
    ): ScheduledSmsRadioDispatcher {
        val indexStore = buildDirectBootIndexStore(context)
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlocked =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = true
            }
        val fallbackWork =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
            }
        lateinit var dispatcher: ScheduledSmsRadioDispatcher
        val coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
                userUnlockedChecker = userUnlocked,
                fallbackWorkScheduler = fallbackWork,
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
            )
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
                smsRadioTransport =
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
                    },
                providerStore =
                    TelephonySmsProviderStore(
                        context = context,
                        backgroundInboxSorter =
                            object : BackgroundInboxSorter {
                                override val sortingState: StateFlow<InboxSortingState> =
                                    MutableStateFlow(InboxSortingState.UpToDate(0))

                                override fun syncAuthorizationState() = Unit

                                override fun startInitialSortIfAuthorized() = Unit

                                override fun refreshInboxIfAuthorized() = Unit
                            },
                    ),
                smsRoleController = roleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return dispatcher
    }
}
