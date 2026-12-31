package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationForwardMultiSelectTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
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
    fun multiSelectSheet_togglesCheckboxesShowsEditForSingleAndDispatchesAllSelected() {
        val chats = sampleChats()
        var forwardedTargets: List<ForwardRecentChatItem>? = null
        var forwardedPayload: PendingForwardPayload? = null
        var editedChat: ForwardRecentChatItem? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Flight lands at 6pm", attachmentUris = emptyList()),
                    onLoadRecentChats = { chats },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { chat, _ -> editedChat = chat },
                    onForwardToChats = { selected, payload ->
                        forwardedTargets = selected
                        forwardedPayload = payload
                    },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val aliceRow = ConversationForwardSheetTestTags.chatRow("thread:1")
        val bobRow = ConversationForwardSheetTestTags.chatRow("thread:2")
        val groupRow = ConversationForwardSheetTestTags.chatRow("thread:3")

        composeRule
            .onNodeWithTag(aliceRow)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(aliceRow).assertIsOn()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.MULTI_SELECT_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.EDIT_IN_COMPOSE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Forward (1)").assertIsDisplayed()

        composeRule.onNodeWithTag(bobRow).performClick()
        composeRule.onNodeWithTag(groupRow).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.EDIT_IN_COMPOSE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithText("Forward (3)").assertIsDisplayed()

        // Remove Bob via chip
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.selectedChip("thread:2")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(bobRow).assertIsOff()
        composeRule.onNodeWithText("Forward (2)").assertIsDisplayed()

        // Confirm multi-forward
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.CONFIRM_FORWARD_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("thread:1", "thread:3"), forwardedTargets?.map { it.threadKey })
        assertEquals("Flight lands at 6pm", forwardedPayload?.body)
        assertEquals(null, editedChat)
    }

    @Test
    fun multiSelectSheet_enforcesSelectionCapAndAnnouncesPolitely() {
        val chats = sampleChats()

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Update", attachmentUris = emptyList()),
                    onLoadRecentChats = { chats },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { _, _ -> },
                    onForwardToChats = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                    maxSelectionCount = 2,
                )
            }
        }
        composeRule.waitForIdle()

        val row1 = ConversationForwardSheetTestTags.chatRow("thread:1")
        val row2 = ConversationForwardSheetTestTags.chatRow("thread:2")
        val row3 = ConversationForwardSheetTestTags.chatRow("thread:3")

        composeRule.onNodeWithTag(row1).performClick()
        composeRule.onNodeWithTag(row2).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.SELECTION_CAP_NOTICE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(row3).assertIsNotEnabled()

        // Deselecting row1 re-enables row3
        composeRule.onNodeWithTag(row1).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(row3).assertIsEnabled()
    }

    @Test
    fun fanOutDispatcher_isolatesIndividualSmsAndGroupMmsWithoutMergingRecipients() =
        runTest {
            val smsDispatches = mutableListOf<Pair<List<String>, String>>()
            val mmsDispatches = mutableListOf<OutboundMmsRequest>()

            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } answers {
                smsDispatches += firstArg<List<String>>() to secondArg<String>()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
            }
            val mmsCoordinator = mockk<MmsTransportCoordinator>()
            coEvery { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) } answers {
                mmsDispatches += firstArg<OutboundMmsRequest>()
                MmsSubmissionResult.InFlight(
                    transferId = "tx-1",
                    mmsId = 10L,
                    stagedContentUri = Uri.parse("content://mms/10"),
                    slotId = "slot-0",
                )
            }

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = sampleChats(),
                    body = "See you at 7",
                    attachmentUris = emptyList(),
                    subId = 2,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(3, result.totalCount)
            assertEquals(3, result.sentCount)
            assertEquals(0, result.failedCount)
            assertEquals(
                listOf(
                    listOf("+15550000001") to "See you at 7",
                    listOf("+15550000002") to "See you at 7",
                ),
                smsDispatches,
            )
            assertEquals(1, mmsDispatches.size)
            assertEquals(listOf("+15550000003", "+15550000004"), mmsDispatches.single().recipients)
            assertEquals("See you at 7", mmsDispatches.single().textBody)
        }

    @Test
    fun fanOutDispatcher_continuesRemainingTargetsOnPartialFailureAndReportsExactCounts() =
        runTest {
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) } returns
                OutboundSmsResult.Failed(failedUris = listOf(Uri.parse("content://sms/2")), reason = "radio_off")

            val mmsCoordinator = mockk<MmsTransportCoordinator>()
            coEvery { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) } returns
                MmsSubmissionResult.InFlight(
                    transferId = "tx-2",
                    mmsId = 20L,
                    stagedContentUri = Uri.parse("content://mms/20"),
                    slotId = "slot-0",
                )

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = sampleChats(),
                    body = "Status update",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(3, result.totalCount)
            assertEquals(2, result.sentCount)
            assertEquals(1, result.failedCount)
            coVerify(exactly = 1) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Status update", 1, any()) }
            coVerify(exactly = 1) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), "Status update", 1, any()) }
            coVerify(exactly = 1) { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) }
        }

    @Test
    fun fanOutDispatcher_forwardsPhotoAttachmentToAllTargetsViaMms() =
        runTest {
            val mmsDispatches = mutableListOf<OutboundMmsRequest>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
            val mmsCoordinator = mockk<MmsTransportCoordinator>()
            coEvery { mmsCoordinator.sendMultimediaMessageSuspend(any(), any()) } answers {
                mmsDispatches += firstArg<OutboundMmsRequest>()
                MmsSubmissionResult.InFlight(
                    transferId = "tx-3",
                    mmsId = 30L,
                    stagedContentUri = Uri.parse("content://mms/30"),
                    slotId = "slot-0",
                )
            }
            val attachmentLoader = mockk<MmsAttachmentUriLoader>()
            every { attachmentLoader.readAttachmentInput(any()) } returns
                MmsAttachmentInput(
                    contentType = "image/jpeg",
                    bytes = byteArrayOf(1, 2, 3),
                    filename = "photo.jpg",
                )

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = sampleChats(),
                    body = "Check this photo",
                    attachmentUris = listOf("content://mms/part/99"),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = smsHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                    mmsAttachmentUriLoader = attachmentLoader,
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(3, result.sentCount)
            assertEquals(0, result.failedCount)
            assertEquals(3, mmsDispatches.size)
            assertEquals(listOf("+15550000001"), mmsDispatches[0].recipients)
            assertEquals(listOf("+15550000002"), mmsDispatches[1].recipients)
            assertEquals(listOf("+15550000003", "+15550000004"), mmsDispatches[2].recipients)
        }

    @Test
    fun fanOutDispatcher_blocksVaultedTargetWhenPrivateVaultIsLockedAndFailsClosedWithoutResolver() =
        runTest {
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 2L,
                    normalizedAddressKey = "+15550000002",
                    lockedAtMillis = 1_760_000_000_000L,
                ),
            )
            val sentTo = mutableListOf<List<String>>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } answers {
                sentTo += firstArg<List<String>>()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/5")))
            }

            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            val targets = sampleChats().take(2)
            val lockedResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Hello",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = true,
                    outboundSmsCustodyHandler = smsHandler,
                    vaultMembershipResolver = resolver,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(1, lockedResult.sentCount)
            assertEquals(1, lockedResult.failedCount)
            assertEquals(1, lockedResult.blockedByVaultCount)
            assertEquals(listOf(listOf("+15550000001")), sentTo)

            // Fail-closed when vault resolver is missing while locked
            val failClosedResult =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = targets,
                    body = "Hello",
                    attachmentUris = emptyList(),
                    subId = 1,
                    isPrivateVaultLocked = true,
                    outboundSmsCustodyHandler = smsHandler,
                    vaultMembershipResolver = null,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(0, failClosedResult.sentCount)
            assertEquals(2, failClosedResult.blockedByVaultCount)
            assertTrue(failClosedResult.failedCount == 2)
        }

    private fun sampleChats(): List<ForwardRecentChatItem> =
        listOf(
            ForwardRecentChatItem(
                threadKey = "thread:1",
                threadId = 1L,
                recipientAddresses = listOf("+15550000001"),
                displayLabel = "Alice",
                subtitle = "+15550000001",
                isGroup = false,
                timestampEpochMs = 3_000L,
            ),
            ForwardRecentChatItem(
                threadKey = "thread:2",
                threadId = 2L,
                recipientAddresses = listOf("+15550000002"),
                displayLabel = "Bob",
                subtitle = "+15550000002",
                isGroup = false,
                timestampEpochMs = 2_000L,
            ),
            ForwardRecentChatItem(
                threadKey = "thread:3",
                threadId = 3L,
                recipientAddresses = listOf("+15550000003", "+15550000004"),
                displayLabel = "Family Group",
                subtitle = null,
                isGroup = true,
                timestampEpochMs = 1_000L,
            ),
        )
}
