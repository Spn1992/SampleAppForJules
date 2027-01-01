package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeRoute
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import com.mysmsapp.privatesms.feature.compose.ComposeViewModel
import com.mysmsapp.privatesms.feature.compose.MultiRecipientSendMode
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1314ComposeThreadRoutingNavigationTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                Shadows.shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun singleRecipientNonVaultedSend_navigatesToConversationWithConfirmationAndPopsCompose() {
        val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
        coEvery { threadRepo.findExistingThreadId("+15550104242") } returns 42L

        val vm = buildComposeViewModel(telephonyThreadRepository = threadRepo)
        composeRule.setContent { TestComposeRoutingNavHost(viewModel = vm) }

        composeRule.onNodeWithTag(TAG_OPEN_COMPOSE).performClick()
        composeRule.waitForIdle()

        vm.onRecipientQueryChanged("+15550104242")
        vm.onCommitRecipientQuery()
        vm.onBodyChanged("Hello thread")
        vm.onSendClicked()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(TAG_CONVERSATION_SCREEN))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag(TAG_CONVERSATION_THREAD_INFO).assertTextEquals("+15550104242:42")
        composeRule.onNodeWithTag(TAG_CONVERSATION_CONFIRMATION).assertIsDisplayed()

        // Pressing Back from Conversation returns directly to Inbox (Compose was popped inclusively).
        composeRule.onNodeWithTag(TAG_CONVERSATION_BACK).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TAG_INBOX_SCREEN).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(TAG_INBOX_CONFIRMATION))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun existingConversationJump_navigatesToConversationWithoutConfirmationAndPopsCompose() {
        val now = 1_767_500_000_000L
        runBlocking {
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    providerMessageId = 7001L,
                    protocol = MessageProtocol.SMS,
                    threadId = 77L,
                    address = "+15550107700",
                    normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize("+15550107700"),
                    displayTitle = "Jordan",
                    previewSummary = "Existing chat",
                    timestampMillis = now,
                    isRead = true,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        }
        val sentAddresses = mutableListOf<String>()
        val vm = buildComposeViewModel(onSmsDispatched = { sentAddresses += it })
        composeRule.setContent { TestComposeRoutingNavHost(viewModel = vm) }

        composeRule.onNodeWithTag(TAG_OPEN_COMPOSE).performClick()
        composeRule.waitForIdle()

        vm.onSelectContactSuggestion(ContactSummary(displayName = "Jordan", phoneNumber = "+15550107700"))
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(TAG_CONVERSATION_SCREEN))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag(TAG_CONVERSATION_THREAD_INFO).assertTextEquals("+15550107700:77")
        assertTrue(
            "Existing-chat jump must not deliver a send confirmation",
            composeRule
                .onAllNodes(hasTestTag(TAG_CONVERSATION_CONFIRMATION))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
        assertTrue("Existing-chat jump must not send any message", sentAddresses.isEmpty())

        // Back returns cleanly to Inbox, skipping Compose.
        composeRule.onNodeWithTag(TAG_CONVERSATION_BACK).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TAG_INBOX_SCREEN).assertIsDisplayed()
    }

    @Test
    fun vaultedRecipientSend_popsBackToInboxInsteadOfOpeningConversation() {
        val now = 1_767_500_100_000L
        runBlocking {
            VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact(
                rawAddress = "+15550109900",
                displayName = "Hidden",
                nowMillis = now,
            )
        }
        val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
        coEvery { threadRepo.findExistingThreadId("+15550109900") } returns 99L

        val vm = buildComposeViewModel(telephonyThreadRepository = threadRepo)
        composeRule.setContent { TestComposeRoutingNavHost(viewModel = vm) }

        composeRule.onNodeWithTag(TAG_OPEN_COMPOSE).performClick()
        composeRule.waitForIdle()

        vm.onRecipientQueryChanged("+15550109900")
        vm.onCommitRecipientQuery()
        vm.onBodyChanged("Private note")
        vm.onSendClicked()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(TAG_INBOX_CONFIRMATION))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(TAG_INBOX_SCREEN).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(TAG_CONVERSATION_SCREEN))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun multiRecipientSend_popsBackToInboxWithConfirmation() {
        val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
        coEvery { threadRepo.findExistingThreadId(any()) } returns 55L

        val vm = buildComposeViewModel(telephonyThreadRepository = threadRepo)
        composeRule.setContent { TestComposeRoutingNavHost(viewModel = vm) }

        composeRule.onNodeWithTag(TAG_OPEN_COMPOSE).performClick()
        composeRule.waitForIdle()

        vm.onRecipientQueryChanged("+15550101111")
        vm.onCommitRecipientQuery()
        vm.onRecipientQueryChanged("+15550102222")
        vm.onCommitRecipientQuery()
        vm.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
        vm.onBodyChanged("Group broadcast")
        vm.onSendClicked()

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(TAG_INBOX_CONFIRMATION))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(TAG_INBOX_SCREEN).assertIsDisplayed()
    }

    @Test
    fun scheduledMessage_popsBackToInboxWithConfirmation() {
        val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
        coEvery { threadRepo.findExistingThreadId("+15550104444") } returns 44L

        val vm = buildComposeViewModel(telephonyThreadRepository = threadRepo, enableScheduling = true)
        composeRule.setContent { TestComposeRoutingNavHost(viewModel = vm) }

        composeRule.onNodeWithTag(TAG_OPEN_COMPOSE).performClick()
        composeRule.waitForIdle()

        vm.onRecipientQueryChanged("+15550104444")
        vm.onCommitRecipientQuery()
        vm.onBodyChanged("Scheduled hello")
        vm.onConfirmScheduleClicked(nowEpochMillis = 1_796_500_000_000L)

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodes(hasTestTag(TAG_INBOX_CONFIRMATION))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag(TAG_INBOX_SCREEN).assertIsDisplayed()
        assertTrue(
            composeRule
                .onAllNodes(hasTestTag(TAG_CONVERSATION_SCREEN))
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Composable
    private fun TestComposeRoutingNavHost(viewModel: ComposeViewModel) {
        MySmsTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = AppRoutes.Inbox,
            ) {
                composable<AppRoutes.Inbox> { inboxEntry ->
                    var inboxConfirmation by remember { mutableStateOf<String?>(null) }
                    ConsumeComposeExitConfirmationEffect(
                        backStackEntry = inboxEntry,
                        onConfirmation = { inboxConfirmation = it },
                    )
                    Column(modifier = Modifier.testTag(TAG_INBOX_SCREEN)) {
                        inboxConfirmation?.let { msg ->
                            Text(text = msg, modifier = Modifier.testTag(TAG_INBOX_CONFIRMATION))
                        }
                        TextButton(
                            onClick = { navController.navigate(ComposeDestination()) },
                            modifier = Modifier.testTag(TAG_OPEN_COMPOSE),
                        ) {
                            Text("Compose")
                        }
                    }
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
                        onMessageSentCompletion = { completion ->
                            handleComposeSendCompletion(
                                navController = navController,
                                completion = completion,
                            )
                        },
                        onOpenExistingConversation = { target ->
                            openExistingConversationFromCompose(
                                navController = navController,
                                senderAddress = target.senderAddress,
                                threadId = target.threadId,
                            )
                        },
                    )
                }
                composable<AppRoutes.Conversation> { conversationEntry ->
                    val route = conversationEntry.toRoute<AppRoutes.Conversation>()
                    var confirmation by remember { mutableStateOf<String?>(null) }
                    ConsumeComposeExitConfirmationEffect(
                        backStackEntry = conversationEntry,
                        onConfirmation = { confirmation = it },
                    )
                    Column(modifier = Modifier.testTag(TAG_CONVERSATION_SCREEN)) {
                        Text(
                            text = "${route.senderAddress}:${route.threadId}",
                            modifier = Modifier.testTag(TAG_CONVERSATION_THREAD_INFO),
                        )
                        confirmation?.let { msg ->
                            Text(text = msg, modifier = Modifier.testTag(TAG_CONVERSATION_CONFIRMATION))
                        }
                        TextButton(
                            onClick = { navController.popBackStack() },
                            modifier = Modifier.testTag(TAG_CONVERSATION_BACK),
                        ) {
                            Text("Back")
                        }
                    }
                }
            }
        }
    }

    private fun buildComposeViewModel(
        telephonyThreadRepository: TelephonyThreadRepository? = null,
        enableScheduling: Boolean = false,
        onSmsDispatched: (String) -> Unit = {},
    ): ComposeViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val transport =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSmsDispatched(destinationAddress)
                }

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
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transport,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        val radioDispatcher =
            if (enableScheduling) {
                mockk<ScheduledSmsRadioDispatcher>(relaxed = true)
            } else {
                null
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            scheduledSmsRadioDispatcher = radioDispatcher,
            scheduledMessageLedgerDao = if (enableScheduling) db.scheduledMessageLedgerDao() else null,
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = telephonyThreadRepository,
            ioDispatcher = Dispatchers.Unconfined,
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            recipientSignatureDebounceMs = 0L,
            vaultMembershipResolver =
                VaultMembershipResolver(
                    vaultTrashDao = db.vaultTrashDao(),
                    appMetadataDao = db.appMetadataDao(),
                ),
        )
    }

    private companion object {
        const val TAG_INBOX_SCREEN = "nav_test_inbox_screen"
        const val TAG_INBOX_CONFIRMATION = "nav_test_inbox_confirmation"
        const val TAG_OPEN_COMPOSE = "nav_test_open_compose"
        const val TAG_CONVERSATION_SCREEN = "nav_test_conversation_screen"
        const val TAG_CONVERSATION_THREAD_INFO = "nav_test_conversation_thread_info"
        const val TAG_CONVERSATION_CONFIRMATION = "nav_test_conversation_confirmation"
        const val TAG_CONVERSATION_BACK = "nav_test_conversation_back"
    }
}
