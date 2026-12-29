package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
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
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h915dp-xhdpi")
class BubbleConversationArchiveUndoTest {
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
    val composeRule = createComposeRule()

    @Test
    fun `BubbleConversationContent shows archive Undo snackbar before closing and closes on dismiss without Undo`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val snackbarHostState = SnackbarHostState()
            var closeCount = 0
            val inboxSorter = BubbleTestInboxSorter()
            val roleController = BubbleTestSmsRoleController()
            val viewModel = createBubbleArchiveTestViewModel(context, db, roleController, inboxSorter)

            composeRule.setContent {
                MySmsTheme {
                    BubbleConversationContent(
                        senderAddress = "AX-HDFCBK",
                        threadId = 77L,
                        isAppLocked = false,
                        actions = createBubbleTestActions(onClose = { closeCount += 1 }),
                        smsRoleController = roleController,
                        defaultSmsRoleController = Lazy { DefaultSmsRoleController(context) },
                        backgroundInboxSorter = inboxSorter,
                        snackbarHostState = snackbarHostState,
                        privateSmsDatabase = Lazy { db },
                        conversationViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()
            triggerArchiveFromConversationOverflow()

            val expectedArchivedMessage =
                context.resources.getQuantityString(R.plurals.inbox_feedback_archived_conversations, 1, 1)
            composeRule.onNodeWithText(expectedArchivedMessage).assertIsDisplayed()
            assertEquals("Bubble must stay open while archive Undo snackbar is visible", 0, closeCount)

            composeRule.runOnIdle { snackbarHostState.currentSnackbarData?.dismiss() }
            composeRule.waitForIdle()
            assertEquals("Bubble must close once after snackbar dismisses without Undo", 1, closeCount)
        } finally {
            db.close()
        }
    }

    @Test
    fun `BubbleConversationContent tapping Undo restores archived thread in Room and keeps bubble open`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            var closeCount = 0
            val inboxSorter = BubbleTestInboxSorter()
            val roleController = BubbleTestSmsRoleController()
            val viewModel = createBubbleArchiveTestViewModel(context, db, roleController, inboxSorter)

            composeRule.setContent {
                MySmsTheme {
                    BubbleConversationContent(
                        senderAddress = "AX-HDFCBK",
                        threadId = 77L,
                        isAppLocked = false,
                        actions = createBubbleTestActions(onClose = { closeCount += 1 }),
                        smsRoleController = roleController,
                        defaultSmsRoleController = Lazy { DefaultSmsRoleController(context) },
                        backgroundInboxSorter = inboxSorter,
                        privateSmsDatabase = Lazy { db },
                        conversationViewModel = viewModel,
                    )
                }
            }
            composeRule.waitForIdle()
            triggerArchiveFromConversationOverflow()

            val expectedArchivedMessage =
                context.resources.getQuantityString(R.plurals.inbox_feedback_archived_conversations, 1, 1)
            composeRule.onNodeWithText(expectedArchivedMessage).assertIsDisplayed()
            composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            val threadKey =
                SenderAddressNormalizer.DEFAULT
                    .buildCandidateThreadKeys(threadId = 77L, senderAddress = "AX-HDFCBK")
                    .first()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                runBlocking { db.threadTriageStateDao().getByThreadKey(threadKey)?.isArchived != true }
            }
            assertEquals("Bubble must stay open after Undo", 0, closeCount)
            assertTrue("Inbox refresh should run after Undo", inboxSorter.refreshCalls >= 2)
        } finally {
            db.close()
        }
    }

    @Test
    fun `BubbleArchiveUndoController guards repeated archive taps against duplicate snackbars and double close`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snackbarHostState = SnackbarHostState()
        var closeCount = 0
        var controller: BubbleArchiveUndoController? = null

        composeRule.setContent {
            val scope = rememberCoroutineScope()
            controller =
                BubbleArchiveUndoController(
                    snackbarHostState = snackbarHostState,
                    scope = scope,
                    context = context,
                    accessibilityManager = null,
                    onClose = { closeCount += 1 },
                )
            MySmsTheme {
                SnackbarHost(hostState = snackbarHostState)
            }
        }
        composeRule.waitForIdle()

        val activeController = requireNotNull(controller)
        var firstAccepted = false
        var secondAccepted = true
        composeRule.runOnIdle {
            firstAccepted = activeController.onThreadArchived { true }
            secondAccepted = activeController.onThreadArchived { true }
        }
        composeRule.waitForIdle()

        val expectedArchivedMessage =
            context.resources.getQuantityString(R.plurals.inbox_feedback_archived_conversations, 1, 1)
        assertTrue(firstAccepted)
        assertFalse(secondAccepted)
        composeRule.onNodeWithText(expectedArchivedMessage).assertIsDisplayed()
        assertEquals(0, closeCount)

        composeRule.runOnIdle { snackbarHostState.currentSnackbarData?.dismiss() }
        composeRule.waitForIdle()
        assertEquals(1, closeCount)
    }

    private fun triggerArchiveFromConversationOverflow() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_menu_archive")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
    }
}

private fun createBubbleTestActions(onClose: () -> Unit): BubbleConversationHostActions =
    BubbleConversationHostActions(
        onClose = onClose,
        onRefreshInbox = {},
        onCopyOtp = { "" },
        onCopyMessage = { _, _ -> "" },
        onMoveMessagesToTrashBatch = { emptyMap() },
        onRestoreTrashedMessages = { _, _ -> emptyList() },
        onTransitionSenderInVaultTrash = { emptyList() },
        isVaultPinConfigured = { false },
        onHandoffVaultPinSetup = {},
        onHandoffForward = { _, _ -> },
        onHandoffBlocking = { _, _, _, _, _ -> },
        onHandoffScheduler = {},
        onHandoffMessageParticipant = {},
        onOpenSystemNotificationSettings = {},
    )

private fun createBubbleArchiveTestViewModel(
    context: Context,
    db: PrivateSmsDatabase,
    roleController: SmsRoleController,
    inboxSorter: BackgroundInboxSorter,
): LiveConversationViewModel {
    val smsRecord =
        ThreadSmsRecord(
            providerId = 901L,
            threadId = 77L,
            address = "AX-HDFCBK",
            body = "Your statement is ready.",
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
            notificationDispatcher =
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

                    override fun cancelAllActiveNotifications() = Unit
                },
            backgroundInboxSorter = inboxSorter,
        )
    return LiveConversationViewModel(
        scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
        telephonyThreadRepository = BubbleTestThreadRepository(listOf(smsRecord)),
        outboundSmsCustodyHandler = outboundHandler,
        activeSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 101,
                            simSlotIndex = 0,
                            displayName = "SIM 1",
                            carrierName = "Carrier",
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 101
            },
        smsRoleController = roleController,
        appMetadataDao = db.appMetadataDao(),
        threadTriageStateDao = db.threadTriageStateDao(),
        backgroundInboxSorter = inboxSorter,
        ioDispatcher = Dispatchers.Unconfined,
        draftSaveDebounceMs = 0L,
    )
}

private class BubbleTestSmsRoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent("test.REQUEST_SMS_ROLE")

    override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
}

private class BubbleTestInboxSorter : BackgroundInboxSorter {
    var refreshCalls: Int = 0
        private set

    override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

    override fun syncAuthorizationState() = Unit

    override fun startInitialSortIfAuthorized() = Unit

    override fun refreshInboxIfAuthorized() {
        refreshCalls += 1
    }
}

private class BubbleTestThreadRepository(
    private val records: List<ThreadSmsRecord>,
) : TelephonyThreadRepository {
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
    ): String? = null

    override suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean = true

    override suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = 0

    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
}
