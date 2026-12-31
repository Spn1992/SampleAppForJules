package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationForwardSheetStatefulFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        outboundSmsCustodyHandler: OutboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
        activeSimProvider: ActiveSimProvider = singleSimProvider(),
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = repository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(sampleThreadRecords()),
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            activeSimProvider = activeSimProvider,
            appMetadataDao = db.appMetadataDao(),
            vaultTrashDao = db.vaultTrashDao(),
            ioDispatcher = testDispatcher,
            appContext = context,
            savedStateHandle = savedStateHandle,
        )

    @Test
    fun savedStateHandle_preservesForwardSessionAcrossViewModelRecreation() =
        runTest(testDispatcher) {
            val savedStateHandle = SavedStateHandle()
            val firstVm = createViewModel(savedStateHandle = savedStateHandle)
            firstVm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            val payload = PendingForwardPayload(body = "Meet at gate B12", attachmentUris = listOf("content://mms/part/7"))
            firstVm.openForwardSession(payload)
            firstVm.updateForwardSearchQuery("Ali")
            firstVm.toggleForwardChatSelection(sampleChat(1))
            firstVm.toggleForwardChatSelection(sampleChat(2))

            // Simulate rotation / recreation with the same SavedStateHandle
            val recreatedVm = createViewModel(savedStateHandle = savedStateHandle)
            val restored = recreatedVm.forwardSessionState.value
            assertNotNull(restored)
            assertEquals(payload, restored?.payload)
            assertEquals("Ali", restored?.searchQuery)
            assertEquals(listOf("thread:1", "thread:2"), restored?.selectedChats?.map { it.threadKey })
            assertEquals(ForwardSheetPhase.PICKING, restored?.phase)
        }

    @Test
    fun vaultOwnedThread_requiresExplicitConfirmationBeforeDispatchAndCancelAbortsSend() =
        runTest(testDispatcher) {
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 99L,
                    normalizedAddressKey = "+15550000099",
                    lockedAtMillis = 1_760_000_000_000L,
                ),
            )
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()
            vm.setVaultOwnedThreadForTest(true)
            assertTrue(vm.uiState.value.isVaultOwnedThread)

            vm.openForwardSession(PendingForwardPayload(body = "Confidential note", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(sampleChat(1))
            vm.requestStartForward()

            assertEquals(ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM, vm.forwardSessionState.value?.phase)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }

            // Cancelling returns to PICKING without dispatching
            vm.cancelForwardGuardStep()
            assertEquals(ForwardSheetPhase.PICKING, vm.forwardSessionState.value?.phase)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }

            // Confirming proceeds to carrier dispatch and auto-dismisses on success
            vm.requestStartForward()
            assertEquals(ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM, vm.forwardSessionState.value?.phase)
            vm.confirmForwardVaultBoundary()
            advanceUntilIdle()

            assertNull(vm.forwardSessionState.value)
            coVerify(exactly = 1) {
                smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Confidential note", 1, any())
            }
        }

    @Test
    fun askSimEveryTimeWithDualSims_promptsForSimAndDispatchesWithChosenSubscriptionId() =
        runTest(testDispatcher) {
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
                    metadataValue = "true",
                    createdAtEpochMillis = 1_760_000_000_000L,
                    updatedAtEpochMillis = 1_760_000_000_000L,
                ),
            )
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/2")))

            val vm =
                createViewModel(
                    outboundSmsCustodyHandler = smsHandler,
                    activeSimProvider = dualSimProvider(),
                )
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.askSimEveryTimeEnabled)
            assertEquals(2, vm.uiState.value.availableSims.size)

            vm.openForwardSession(PendingForwardPayload(body = "Dual SIM hello", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(sampleChat(1))
            vm.requestStartForward()

            assertEquals(ForwardSheetPhase.SIM_SELECTION, vm.forwardSessionState.value?.phase)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }

            vm.selectForwardSim(subscriptionId = 2)
            advanceUntilIdle()

            assertNull(vm.forwardSessionState.value)
            coVerify(exactly = 1) {
                smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Dual SIM hello", 2, any())
            }
        }

    @Test
    fun sendDelayCountdown_allowsCancelBeforeDispatchAndSendNowImmediateDispatch() =
        runTest(testDispatcher) {
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                    metadataValue = "5",
                    createdAtEpochMillis = 1_760_000_000_000L,
                    updatedAtEpochMillis = 1_760_000_000_000L,
                ),
            )
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/3")))

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()
            assertEquals(5, vm.uiState.value.smsSendDelaySeconds)

            vm.openForwardSession(PendingForwardPayload(body = "Delayed forward", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(sampleChat(1))
            vm.requestStartForward()

            assertEquals(ForwardSheetPhase.COUNTDOWN, vm.forwardSessionState.value?.phase)
            assertEquals(
                5,
                vm.forwardSessionState.value
                    ?.countdown
                    ?.remainingSeconds,
            )

            advanceTimeBy(2_000L)
            testScheduler.runCurrent()
            assertEquals(
                3,
                vm.forwardSessionState.value
                    ?.countdown
                    ?.remainingSeconds,
            )
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }

            // Cancel aborts before any carrier dispatch
            vm.cancelForwardGuardStep()
            advanceUntilIdle()
            assertEquals(ForwardSheetPhase.PICKING, vm.forwardSessionState.value?.phase)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }

            // Start again and tap Send now to dispatch immediately
            vm.requestStartForward()
            assertEquals(ForwardSheetPhase.COUNTDOWN, vm.forwardSessionState.value?.phase)
            vm.sendForwardNow()
            advanceUntilIdle()

            assertNull(vm.forwardSessionState.value)
            coVerify(exactly = 1) {
                smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Delayed forward", 1, any())
            }
        }

    @Test
    fun partialFailure_keepsSheetOpenWithStructuredReasonsAndRetriesOnlyFailedTargets() =
        runTest(testDispatcher) {
            var failSecondTarget = true
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) } coAnswers {
                if (failSecondTarget) {
                    OutboundSmsResult.Failed(failedUris = listOf(Uri.parse("content://sms/2")), reason = "radio_off")
                } else {
                    OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/2")))
                }
            }

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            vm.openForwardSession(PendingForwardPayload(body = "Status update", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(sampleChat(1))
            vm.toggleForwardChatSelection(sampleChat(2))
            vm.requestStartForward()
            advanceUntilIdle()

            val failureState = vm.forwardSessionState.value
            assertNotNull(failureState)
            assertEquals(ForwardSheetPhase.PARTIAL_FAILURE, failureState?.phase)
            assertEquals(1, failureState?.sentCount)
            assertEquals(1, failureState?.failedTargets?.size)
            assertEquals(
                "Bob",
                failureState
                    ?.failedTargets
                    ?.single()
                    ?.target
                    ?.displayLabel,
            )
            assertEquals(ForwardFanOutFailureReason.SMS_SEND_FAILED, failureState?.failedTargets?.single()?.reason)

            // Retry failed dispatches ONLY Bob (+15550000002), not Alice (+15550000001)
            failSecondTarget = false
            vm.retryFailedForwardTargets()
            advanceUntilIdle()

            assertNull(vm.forwardSessionState.value)
            assertTrue(
                vm.uiState.value.actionFeedbackMessage
                    ?.isNotBlank() == true,
            )
            coVerify(exactly = 1) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Status update", 1, any()) }
            coVerify(exactly = 2) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), "Status update", 1, any()) }
        }

    @Test
    fun inFlightDispatch_streamsProgressAndGuardsAccidentalDismissal() =
        runTest(testDispatcher) {
            val firstGate = CompletableDeferred<Unit>()
            val secondGate = CompletableDeferred<Unit>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), any(), any(), any()) } coAnswers {
                firstGate.await()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")))
            }
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) } coAnswers {
                secondGate.await()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/2")))
            }

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            vm.openForwardSession(PendingForwardPayload(body = "In-flight test", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(sampleChat(1))
            vm.toggleForwardChatSelection(sampleChat(2))
            vm.requestStartForward()
            testScheduler.runCurrent()

            assertEquals(ForwardSheetPhase.DISPATCHING, vm.forwardSessionState.value?.phase)
            assertEquals(
                0,
                vm.forwardSessionState.value
                    ?.progress
                    ?.completedCount,
            )
            assertEquals(
                2,
                vm.forwardSessionState.value
                    ?.progress
                    ?.totalCount,
            )

            // Accidental dismiss attempt shows warning instead of closing
            vm.requestDismissForwardSession(force = false)
            assertNotNull(vm.forwardSessionState.value)
            assertTrue(vm.forwardSessionState.value?.showInFlightDismissWarning == true)

            vm.dismissForwardInFlightWarning()
            assertFalse(vm.forwardSessionState.value?.showInFlightDismissWarning == true)

            // First target completes -> live progress advances to 1 of 2
            firstGate.complete(Unit)
            testScheduler.runCurrent()
            assertEquals(
                1,
                vm.forwardSessionState.value
                    ?.progress
                    ?.completedCount,
            )
            assertEquals(
                2,
                vm.forwardSessionState.value
                    ?.progress
                    ?.totalCount,
            )

            // Second target completes -> auto-dismisses
            secondGate.complete(Unit)
            advanceUntilIdle()
            assertNull(vm.forwardSessionState.value)
        }

    @Test
    fun dispatcher_attachmentReadFailureReturnsLocalizedReasonAndStreamsProgress() =
        runTest {
            val loader = mockk<MmsAttachmentUriLoader>()
            every { loader.readAttachmentInput(any()) } returns null
            val progressUpdates = mutableListOf<ForwardFanOutProgress>()

            val result =
                ConversationForwardFanOutDispatcher.dispatch(
                    targets = listOf(sampleChat(1), sampleChat(2)),
                    body = "Photo",
                    attachmentUris = listOf("content://mms/part/missing"),
                    subId = 1,
                    isPrivateVaultLocked = false,
                    outboundSmsCustodyHandler = mockk(relaxed = true),
                    mmsTransportCoordinator = mockk(relaxed = true),
                    mmsAttachmentUriLoader = loader,
                    vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
                    ioDispatcher = Dispatchers.Unconfined,
                    onProgress = { progressUpdates += it },
                )

            assertEquals(ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE, result.abortedFailureReason)
            assertEquals(2, result.failedTargets.size)
            assertTrue(result.failedTargets.all { it.reason == ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE })
            assertEquals(
                context.getString(R.string.inbox_forward_reason_attachment_unreadable),
                resolveForwardFailureReasonMessage(context, ForwardFanOutFailureReason.ATTACHMENT_UNREADABLE),
            )
            assertEquals(
                listOf(
                    ForwardFanOutProgress(completedCount = 0, totalCount = 2, sentCount = 0, failedCount = 0),
                    ForwardFanOutProgress(completedCount = 2, totalCount = 2, sentCount = 0, failedCount = 2),
                ),
                progressUpdates,
            )
        }

    @Test
    fun forwardSheetUi_rendersPreSendGuardStepsWithAccessibleTargets() {
        val payload = PendingForwardPayload(body = "Hello", attachmentUris = emptyList())
        var vaultConfirmed = false
        var selectedSim: Int? = null
        val stateHolder =
            mutableStateOf(
                ConversationForwardSessionState(
                    payload = payload,
                    selectedChats = listOf(sampleChat(1), sampleChat(2)),
                    phase = ForwardSheetPhase.VAULT_BOUNDARY_CONFIRM,
                    availableSims = dualSimProvider().getActiveSims(),
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = payload,
                    sessionState = stateHolder.value,
                    onLoadRecentChats = { emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                    onConfirmVaultBoundary = { vaultConfirmed = true },
                    onSelectSim = { selectedSim = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.VAULT_WARNING_STEP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.VAULT_WARNING_CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(vaultConfirmed)

        stateHolder.value = stateHolder.value.copy(phase = ForwardSheetPhase.SIM_SELECTION)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SIM_SELECTION_STEP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.simOption(2))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(2, selectedSim)

        stateHolder.value =
            stateHolder.value.copy(
                phase = ForwardSheetPhase.COUNTDOWN,
                countdown = ForwardCountdownUiState(remainingSeconds = 4, totalSeconds = 5, targetCount = 2),
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.COUNTDOWN_STEP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.COUNTDOWN_TEXT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.COUNTDOWN_SEND_NOW_BUTTON).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.COUNTDOWN_CANCEL_BUTTON).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun forwardSheetUi_rendersProgressWarningAndPartialFailureWithAccessibleTargets() {
        val payload = PendingForwardPayload(body = "Hello", attachmentUris = emptyList())
        var retryClicked = false
        val stateHolder =
            mutableStateOf(
                ConversationForwardSessionState(
                    payload = payload,
                    selectedChats = listOf(sampleChat(1), sampleChat(2)),
                    phase = ForwardSheetPhase.DISPATCHING,
                    progress = ForwardProgressUiState(completedCount = 1, totalCount = 2),
                    showInFlightDismissWarning = true,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = payload,
                    sessionState = stateHolder.value,
                    onLoadRecentChats = { emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                    onRetryFailed = { retryClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.PROGRESS_STEP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.PROGRESS_TEXT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.IN_FLIGHT_DISMISS_WARNING).assertIsDisplayed()

        stateHolder.value =
            stateHolder.value.copy(
                phase = ForwardSheetPhase.PARTIAL_FAILURE,
                sentCount = 1,
                totalTargetCount = 2,
                failedTargets =
                    listOf(
                        ForwardFailedTargetUiItem(
                            target = sampleChat(2),
                            reason = ForwardFanOutFailureReason.SMS_SEND_FAILED,
                            localizedReason = resolveForwardFailureReasonMessage(context, ForwardFanOutFailureReason.SMS_SEND_FAILED),
                        ),
                    ),
            )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.FAILURE_STEP).assertIsDisplayed()
        composeRule.onNodeWithText("Bob").assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.RETRY_FAILED_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(retryClicked)
    }

    private fun sampleChat(index: Int): ForwardRecentChatItem =
        ForwardRecentChatItem(
            threadKey = "thread:$index",
            threadId = index.toLong(),
            recipientAddresses = listOf("+1555000000$index"),
            displayLabel = if (index == 1) "Alice" else "Bob",
            subtitle = "+1555000000$index",
            isGroup = false,
            timestampEpochMs = index * 1_000L,
        )

    private fun sampleThreadRecords(): List<ThreadSmsRecord> =
        listOf(
            ThreadSmsRecord(
                providerId = 1L,
                threadId = 99L,
                address = "+15550000099",
                body = "Original message",
                timestampEpochMs = 1_764_920_040_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 1,
                isRead = true,
            ),
        )

    private fun singleSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Carrier One",
                        displayName = "Personal",
                        isDefaultSms = true,
                    ),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun dualSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Carrier One",
                        displayName = "Personal",
                        isDefaultSms = true,
                    ),
                    ActiveSimSlot(
                        subscriptionId = 2,
                        simSlotIndex = 1,
                        carrierName = "Carrier Two",
                        displayName = "Work",
                        isDefaultSms = false,
                    ),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }
}
