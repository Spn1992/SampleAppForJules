package com.mysmsapp.privatesms

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import com.mysmsapp.privatesms.feature.settings.SettingsTestTags
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV9BubbleActionsAndLifecycleTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `BubbleMainActivityHandoff builds extracts and clears cross-screen intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val forwardIntent =
            BubbleMainActivityHandoff.createForwardIntent(
                context = context,
                body = "Forward body",
                attachmentUris = listOf("content://media/external/images/media/42"),
            )
        assertEquals(MainActivity::class.java.name, forwardIntent.component?.className)
        assertTrue(forwardIntent.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false))
        assertEquals("Forward body", forwardIntent.getStringExtra(ComposeDestination.EXTRA_BODY))
        assertEquals(
            listOf("content://media/external/images/media/42"),
            forwardIntent.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )

        val schedulerIntent = BubbleMainActivityHandoff.createSchedulerIntent(context)
        assertEquals(
            NotificationActionContract.DESTINATION_SCHEDULER,
            schedulerIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )

        val blockingIntent =
            BubbleMainActivityHandoff.createBlockingIntent(
                context = context,
                sender = " +919820111222 ",
                reportBody = "Spam offer",
                openReport = true,
            )
        val extractedBlocking = BubbleMainActivityHandoff.extractBlockingHandoff(blockingIntent)
        assertNotNull(extractedBlocking)
        assertEquals("+919820111222", extractedBlocking?.sender)
        assertEquals("Spam offer", extractedBlocking?.reportBody)
        assertTrue(extractedBlocking?.openReport == true)
        BubbleMainActivityHandoff.clearBlockingHandoffExtras(blockingIntent)
        assertNull(BubbleMainActivityHandoff.extractBlockingHandoff(blockingIntent))

        val vaultPinIntent =
            BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(
                context = context,
                senderAddress = " +15550001234 ",
                threadId = 77L,
            )
        val extractedVaultPin = BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(vaultPinIntent)
        assertNotNull(extractedVaultPin)
        assertEquals("+15550001234", extractedVaultPin?.senderAddress)
        assertEquals(77L, extractedVaultPin?.threadId)
        BubbleMainActivityHandoff.clearVaultLockPinSetupHandoffExtras(vaultPinIntent)
        assertNull(BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(vaultPinIntent))
    }

    @Test
    fun `BubbleMainActivityHandoff rejects forged and replayed handoff intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val forgedVaultIntent =
            Intent().apply {
                putExtra(BubbleMainActivityHandoff.EXTRA_OPEN_VAULT_LOCK_PIN_SETUP, true)
                putExtra(BubbleMainActivityHandoff.EXTRA_VAULT_LOCK_SENDER, "+15550199")
                putExtra(BubbleMainActivityHandoff.EXTRA_VAULT_LOCK_THREAD_ID, 1L)
            }
        assertNull(BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(forgedVaultIntent))

        val forgedBlockingIntent =
            Intent().apply {
                putExtra(BubbleMainActivityHandoff.EXTRA_OPEN_BLOCKING, true)
                putExtra(BubbleMainActivityHandoff.EXTRA_BLOCKING_SENDER, "+15550199")
                putExtra(BubbleMainActivityHandoff.EXTRA_BLOCKING_OPEN_REPORT, true)
            }
        assertNull(BubbleMainActivityHandoff.extractBlockingHandoff(forgedBlockingIntent))

        val validVaultIntent =
            BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(
                context = context,
                senderAddress = "+15550199",
                threadId = 42L,
            )
        val firstVaultExtraction = BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(validVaultIntent)
        assertNotNull(firstVaultExtraction)
        assertEquals("+15550199", firstVaultExtraction?.senderAddress)
        assertEquals(42L, firstVaultExtraction?.threadId)
        assertNull(BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(validVaultIntent))

        val validBlockingIntent =
            BubbleMainActivityHandoff.createBlockingIntent(
                context = context,
                sender = "+15550199",
                reportBody = "Spam",
                openReport = true,
            )
        assertNotNull(BubbleMainActivityHandoff.extractBlockingHandoff(validBlockingIntent))
        assertNull(BubbleMainActivityHandoff.extractBlockingHandoff(validBlockingIntent))
    }

    @Test
    fun `BubbleMainActivityHandoff rejects expired handoff tokens`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var fakeNow = 1_000_000L
        val originalClock = BubbleMainActivityHandoff.nowMillisProvider
        try {
            BubbleMainActivityHandoff.nowMillisProvider = { fakeNow }
            val expiringVaultIntent =
                BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(
                    context = context,
                    senderAddress = "+15550200",
                    threadId = 99L,
                )
            fakeNow += 120_000L
            assertNull(
                "Expired handoff token must be rejected",
                BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(expiringVaultIntent),
            )
        } finally {
            BubbleMainActivityHandoff.nowMillisProvider = originalClock
        }
    }

    @Test
    fun `AppForegroundActivityTracker keeps vault unlocked while another activity is started and locks on last stop`() {
        val tracker = AppForegroundActivityTracker()
        val mainActivity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        val bubbleActivity = Robolectric.buildActivity(ComponentActivity::class.java).create().get()

        tracker.onActivityStarted(mainActivity)
        tracker.onActivityStarted(bubbleActivity)

        // Stopping bubble while MainActivity remains started must NOT lock.
        assertFalse(tracker.shouldLockOnActivityStop(bubbleActivity))

        // Stopping the last visible activity (MainActivity) MUST lock.
        assertTrue(tracker.shouldLockOnActivityStop(mainActivity))
    }

    @Test
    fun `AppForegroundActivityTracker ignores configuration changes on stop`() {
        val tracker = AppForegroundActivityTracker()
        val rotatingActivity =
            object : Activity() {
                override fun isChangingConfigurations(): Boolean = true
            }

        tracker.onActivityStarted(rotatingActivity)
        assertFalse(tracker.shouldLockOnActivityStop(rotatingActivity))
    }

    @Test
    fun `BubbleConversationActivity onUserInteraction refreshes both vault and finance inactivity timers`() {
        var nowMillis = 10_000L
        val vaultAuth =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { nowMillis },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockWithBiometricSuccess()
                configureFinancePin("5678".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }

        val bubbleController = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val bubbleActivity = bubbleController.get()
        bubbleActivity.vaultAuthSessionManager = Lazy { vaultAuth }
        bubbleActivity.financeAuthSessionManager = Lazy { financeAuth }

        // Advance near the 5-minute finance timeout, then interact inside the Bubble.
        nowMillis += 4L * 60_000L
        bubbleActivity.onUserInteraction()

        // Advance another 4 minutes (8 min total from initial unlock, 4 min since Bubble interaction):
        // both app and finance sessions must remain unlocked because Bubble refreshed both timers.
        nowMillis += 4L * 60_000L
        vaultAuth.checkAppLockAutoLockOnTimeout()
        financeAuth.checkAutoLockOnTimeout()
        assertTrue("Vault app session must remain unlocked after bubble interaction", vaultAuth.isAppUnlocked.value)
        assertTrue("Finance session must remain unlocked after bubble interaction", financeAuth.isFinanceUnlocked.value)
    }

    @Test
    fun `BubbleConversationActivity onStop coordinates with MainActivity via foreground tracker`() {
        val vaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val financeAuth =
            FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
                configureFinancePin("5678".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        var cancelledNotifications = 0
        val dispatcher = FakeNotificationDispatcher { cancelledNotifications++ }
        val tracker = AppForegroundActivityTracker()

        val mainStandIn = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        val bubbleController = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val bubbleActivity = bubbleController.get()
        bubbleActivity.vaultAuthSessionManager = Lazy { vaultAuth }
        bubbleActivity.financeAuthSessionManager = Lazy { financeAuth }
        bubbleActivity.smsNotificationDispatcher = Lazy { dispatcher }
        bubbleActivity.foregroundActivityTracker = tracker

        // Both MainActivity and Bubble are started.
        tracker.onActivityStarted(mainStandIn)
        bubbleController.start().resume()
        tracker.onActivityStarted(bubbleActivity)

        // Collapsing/stopping the Bubble while MainActivity is still started keeps Vault & Finance unlocked.
        bubbleController.pause().stop()
        assertTrue("Vault must remain unlocked while MainActivity is started", vaultAuth.isAppUnlocked.value)
        assertTrue("Finance must remain unlocked while MainActivity is started", financeAuth.isFinanceUnlocked.value)
        assertEquals(0, cancelledNotifications)

        // When the last remaining activity stops, both sessions lock and sensitive notifications cancel.
        assertTrue(tracker.shouldLockOnActivityStop(mainStandIn))
        val cancelJob =
            lockAppSessionsOnBackground(
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = financeAuth,
                smsNotificationDispatcherProvider = { dispatcher },
            )
        assertFalse("Vault must lock when last activity stops", vaultAuth.isAppUnlocked.value)
        assertFalse("Finance must lock when last activity stops", financeAuth.isFinanceUnlocked.value)
        runBlocking { cancelJob?.join() }
        assertEquals(1, cancelledNotifications)
    }

    @Test
    fun `BubbleConversationContent wires copy feedback trash delete handoffs and draft persistence`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val roleController = FakeSmsRoleController(held = true)
            val inboxSorter = FakeBackgroundInboxSorter()
            val viewModel = createTestConversationViewModel(context, db, roleController, inboxSorter)
            val recorder = BubbleActionRecorder()

            composeRule.setContent {
                MySmsTheme {
                    BubbleConversationContent(
                        senderAddress = "AX-HDFCBK",
                        threadId = 77L,
                        isAppLocked = false,
                        actions = recorder.toHostActions(),
                        smsRoleController = roleController,
                        defaultSmsRoleController = Lazy { DefaultSmsRoleController(context) },
                        backgroundInboxSorter = inboxSorter,
                        appName = "MySMSApp",
                        conversationViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()

            // 1. Draft persistence via replyDraftStateFlow reflects typing and saved indicator.
            composeRule.onNodeWithTag("conversation_reply_input").performTextInput("Keep this draft")
            composeRule.waitForIdle()
            assertEquals("Keep this draft", viewModel.replyDraftState.value.draft)
            assertTrue(viewModel.replyDraftState.value.isDraftSaved)
            composeRule.onNodeWithTag("conversation_reply_input").assertTextContains("Keep this draft")

            // 2. Copy OTP action dismisses sheet and shows action feedback.
            composeRule.runOnIdle { viewModel.openMessageActions("sms:901") }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("message_action_copy_otp").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf("482910"), recorder.copiedOtps)
            assertEquals(ActiveSheetMode.NONE, viewModel.uiState.value.activeSheetMode)
            assertEquals("Code copied", viewModel.uiState.value.actionFeedbackMessage)

            // 3. Forward message & Move/Set Rule & Block sender handoffs + Trash undo.
            verifyBubbleHandoffsAndDeleteActions(viewModel, recorder)
        } finally {
            db.close()
        }
    }

    @Test
    fun `BubbleConversationContent displays LostDefaultSmsBanner with configured appName and re-enables send on resume`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val roleController = FakeSmsRoleController(held = false)
            val inboxSorter = FakeBackgroundInboxSorter()
            val viewModel = createTestConversationViewModel(context, db, roleController, inboxSorter)
            val recorder = BubbleActionRecorder()
            val lifecycleOwner = BubbleTestLifecycleOwner(Lifecycle.State.STARTED)

            composeRule.setContent {
                MySmsTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        BubbleConversationContent(
                            senderAddress = "AX-HDFCBK",
                            threadId = 77L,
                            isAppLocked = false,
                            actions = recorder.toHostActions(),
                            smsRoleController = roleController,
                            defaultSmsRoleController = Lazy { DefaultSmsRoleController(context) },
                            backgroundInboxSorter = inboxSorter,
                            appName = "BrandBubbleSMS",
                            conversationViewModel = viewModel,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(SettingsTestTags.LOST_ROLE_BANNER).assertIsDisplayed()
            composeRule.onNodeWithText("BrandBubbleSMS", substring = true).assertIsDisplayed()
            composeRule.onNodeWithTag("conversation_reply_input").performTextInput("Hello")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("conversation_send_button").assertIsNotEnabled()

            // Restore default SMS role externally and resume the Bubble.
            roleController.held = true
            composeRule.runOnIdle { lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
            composeRule.waitForIdle()

            assertEquals(0, composeRule.onAllNodesWithTag(SettingsTestTags.LOST_ROLE_BANNER).fetchSemanticsNodes().size)
            assertTrue(viewModel.uiState.value.isSmsRoleHeld)
            composeRule.onNodeWithTag("conversation_send_button").assertIsEnabled()
        } finally {
            db.close()
        }
    }

    @Test
    fun `BubbleConversationRootHost displays configured appName on AppLockGateOverlay`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)

        composeRule.setContent {
            MySmsTheme {
                BubbleConversationRootHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator =
                        object : com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator {
                            override fun checkAvailability(
                                context: Context,
                                allowDeviceCredentialFallback: Boolean,
                            ) = com.mysmsapp.privatesms.core.security.VaultBiometricAvailability.AVAILABLE

                            override fun authenticate(
                                activity: Activity,
                                request: com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest,
                                onResult: (com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult) -> Unit,
                            ) = Unit
                        },
                    hasTarget = true,
                    appName = "CustomLockBrand",
                ) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("CustomLockBrand", substring = true).assertIsDisplayed()
    }

    private fun verifyBubbleHandoffsAndDeleteActions(
        viewModel: LiveConversationViewModel,
        recorder: BubbleActionRecorder,
    ) {
        composeRule.runOnIdle { viewModel.openMessageActionBar("sms:901") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_forward").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Your OTP is 482910 for login."), recorder.forwardedBodies)
        assertEquals(ActiveSheetMode.NONE, viewModel.uiState.value.activeSheetMode)

        composeRule.runOnIdle { viewModel.openMessageActions("sms:901") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_move_and_set_rule").performClick()
        composeRule.waitForIdle()
        assertEquals(ActiveSheetMode.MOVE_AND_SET_RULE, viewModel.uiState.value.activeSheetMode)
        composeRule.runOnIdle { viewModel.dismissSheet() }
        composeRule.waitForIdle()

        composeRule.runOnIdle { viewModel.openMessageActions("sms:901") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_block_sender").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(Triple("AX-HDFCBK", null, false)), recorder.blockedSenders)
        composeRule.runOnIdle { viewModel.dismissSheet() }
        composeRule.waitForIdle()

        composeRule.runOnIdle { viewModel.openMessageActionBar("sms:901") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_delete").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_message_confirm_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            recorder.trashedBatches.any { "sms:901" in it }
        }
        assertTrue(recorder.trashedBatches.any { "sms:901" in it })

        composeRule.runOnIdle { viewModel.openMessageActions("sms:901") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("message_action_move_to_trash").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            recorder.conversationMovedToTrashCount == 1
        }
        assertEquals(1, recorder.conversationMovedToTrashCount)
        assertEquals("Bubble must stay open while trash undo snackbar is visible", 0, recorder.closeCount)
        composeRule.onNodeWithText("Moved to Recycle Bin").assertIsDisplayed()
        composeRule
            .onNode(
                hasText("Undo") and hasAnyAncestor(hasTestTag(ConversationHostChromeTestTags.TRASH_UNDO_SNACKBAR_HOST)),
            ).assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            recorder.restoredMetaIdBatches.isNotEmpty()
        }
        assertEquals(listOf(listOf(901L)), recorder.restoredMetaIdBatches)
        assertEquals("Bubble must stay open after tapping Undo", 0, recorder.closeCount)
    }

    private fun createTestConversationViewModel(
        context: Context,
        db: PrivateSmsDatabase,
        roleController: SmsRoleController = FakeSmsRoleController(),
        backgroundInboxSorter: BackgroundInboxSorter = FakeBackgroundInboxSorter(),
    ): LiveConversationViewModel {
        val sim1 = ActiveSimSlot(subscriptionId = 101, simSlotIndex = 0, displayName = "Work", carrierName = "Work")
        val sim2 = ActiveSimSlot(subscriptionId = 202, simSlotIndex = 1, displayName = "Personal", carrierName = "Personal")
        val smsRecord =
            ThreadSmsRecord(
                providerId = 901L,
                threadId = 77L,
                address = "AX-HDFCBK",
                body = "Your OTP is 482910 for login.",
                timestampEpochMs = 1_770_000_000_000L,
                smsType = 1,
                isRead = true,
                subId = 101,
            )
        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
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
                    },
                notificationDispatcher = FakeNotificationDispatcher {},
                backgroundInboxSorter = backgroundInboxSorter,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            telephonyThreadRepository = FakeThreadRepository(listOf(smsRecord)),
            outboundSmsCustodyHandler = outboundHandler,
            activeSimProvider = FakeActiveSimProvider(listOf(sim1, sim2)),
            smsRoleController = roleController,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private class BubbleActionRecorder {
        val copiedOtps = mutableListOf<String>()
        val trashedBatches = mutableListOf<List<String>>()
        val restoredMetaIdBatches = mutableListOf<List<Long>>()
        var conversationMovedToTrashCount = 0
        var closeCount = 0
        val forwardedBodies = mutableListOf<String>()
        val blockedSenders = mutableListOf<Triple<String, String?, Boolean>>()

        fun toHostActions(): BubbleConversationHostActions =
            BubbleConversationHostActions(
                onClose = { closeCount += 1 },
                onRefreshInbox = {},
                onCopyOtp = { code ->
                    copiedOtps += code
                    "Code copied"
                },
                onCopyMessage = { _, _ -> "Message copied" },
                onMoveMessagesToTrashBatch = { ids ->
                    trashedBatches += ids
                    ids.associateWith { listOf(901L) }
                },
                onRestoreTrashedMessages = { _, _ -> listOf(901L) },
                onRestoreTrashedMetaIds = { ids ->
                    restoredMetaIdBatches += ids
                    true
                },
                onTransitionSenderInVaultTrash = {
                    conversationMovedToTrashCount++
                    listOf(901L)
                },
                isVaultPinConfigured = { false },
                onHandoffVaultPinSetup = {},
                onHandoffForward = { body, _ -> forwardedBodies += body },
                onHandoffBlocking = { sender, reportBody, openReport, _, _ ->
                    blockedSenders += Triple(sender, reportBody, openReport)
                },
                onHandoffScheduler = {},
                onHandoffMessageParticipant = {},
                onOpenSystemNotificationSettings = {},
            )
    }

    private class FakeNotificationDispatcher(
        private val onCancelAll: () -> Unit,
    ) : SmsNotificationDispatcher {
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

        override fun cancelAllActiveNotifications() {
            onCancelAll()
        }
    }

    private class FakeThreadRepository(
        private val records: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        private val drafts = LinkedHashMap<Long, String>()

        override suspend fun resolveThreadId(address: String): Long = 77L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = records.size,
                maxSmsId = 901L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = drafts[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            drafts[threadId] = body
            return true
        }

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int {
            drafts.remove(threadId)
            return 1
        }

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    private class FakeActiveSimProvider(
        private val sims: List<ActiveSimSlot>,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> = sims

        override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull()?.subscriptionId ?: -1
    }

    private class FakeSmsRoleController(
        var held: Boolean = true,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = held

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeBackgroundInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class BubbleTestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry =
            LifecycleRegistry(this).apply {
                currentState = initialState
            }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }
}
