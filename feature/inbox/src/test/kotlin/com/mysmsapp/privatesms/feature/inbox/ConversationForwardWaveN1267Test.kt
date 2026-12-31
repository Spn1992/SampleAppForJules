package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import io.mockk.coEvery
import io.mockk.coVerify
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
class ConversationForwardWaveN1267Test {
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
        activeSimProvider: ActiveSimProvider = waveSingleSimProvider(),
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
    ): LiveConversationViewModel =
        LiveConversationViewModel(
            scopedInboxRepository = repository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(waveSampleThreadRecords()),
            outboundSmsCustodyHandler = outboundSmsCustodyHandler,
            activeSimProvider = activeSimProvider,
            appMetadataDao = db.appMetadataDao(),
            vaultTrashDao = db.vaultTrashDao(),
            ioDispatcher = testDispatcher,
            appContext = context,
            savedStateHandle = savedStateHandle,
        )

    @Test
    fun vaultOwnedForwardSession_isNotPersistedAndClearsExistingSavedState() =
        runTest(testDispatcher) {
            val savedStateHandle = SavedStateHandle()
            val vm = createViewModel(savedStateHandle = savedStateHandle)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            // First persist a normal session to populate SavedStateHandle
            vm.openForwardSession(PendingForwardPayload(body = "Normal text", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(1))
            assertTrue(savedStateHandle.keys().isNotEmpty())

            // Switching to a Vault-owned thread and opening a session clears SavedStateHandle
            vm.setVaultOwnedThreadForTest(true)
            vm.openForwardSession(PendingForwardPayload(body = "Secret vault body", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(1))
            assertTrue(savedStateHandle.keys().isEmpty())

            // Non-vault thread selecting a Vault-owned target also clears SavedStateHandle
            vm.setVaultOwnedThreadForTest(false)
            vm.openForwardSession(PendingForwardPayload(body = "Forward to vault", attachmentUris = emptyList()))
            assertTrue(savedStateHandle.keys().isNotEmpty())
            vm.toggleForwardChatSelection(waveSampleChat(2, isVaultOwned = true))
            assertTrue(savedStateHandle.keys().isEmpty())
        }

    @Test
    fun codecDecodeAndRestore_rejectStaleVaultOwnedPayloadAndRemoveKey() {
        val staleVaultJson =
            ForwardSessionSavedStateCodec.encode(
                ConversationForwardSessionState(
                    payload = PendingForwardPayload(body = "Leaked secret", attachmentUris = emptyList()),
                    isSourceVaultOwnedThread = true,
                    phase = ForwardSheetPhase.PICKING,
                ),
            )
        assertNull(ForwardSessionSavedStateCodec.decode(staleVaultJson, context))

        val savedStateHandle = SavedStateHandle(mapOf("conversation_forward_session_json" to staleVaultJson))
        assertNull(ForwardSessionSavedStateCodec.restore(savedStateHandle, context))
        assertFalse(savedStateHandle.contains("conversation_forward_session_json"))
    }

    @Test
    fun doubleTapDuringDispatch_doesNotTriggerDuplicateCarrierSend() =
        runTest(testDispatcher) {
            val gate = CompletableDeferred<Unit>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } coAnswers {
                gate.await()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/10")))
            }
            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            vm.openForwardSession(PendingForwardPayload(body = "Once only", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(1))

            vm.requestStartForward()
            vm.requestStartForward()
            vm.confirmForwardVaultBoundary()
            vm.selectForwardSim(subscriptionId = 1)
            vm.sendForwardNow()
            vm.retryFailedForwardTargets()
            testScheduler.runCurrent()

            assertEquals(ForwardSheetPhase.DISPATCHING, vm.forwardSessionState.value?.phase)
            gate.complete(Unit)
            advanceUntilIdle()

            assertNull(vm.forwardSessionState.value)
            coVerify(exactly = 1) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Once only", 1, any()) }
        }

    @Test
    fun forceDismissAndNewSession_cancelInFlightDispatchAndIgnoreStaleCompletion() =
        runTest(testDispatcher) {
            val firstGate = CompletableDeferred<Unit>()
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "First", any(), any()) } coAnswers {
                firstGate.await()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/11")))
            }
            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            vm.openForwardSession(PendingForwardPayload(body = "First", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(1))
            vm.requestStartForward()
            testScheduler.runCurrent()
            assertEquals(ForwardSheetPhase.DISPATCHING, vm.forwardSessionState.value?.phase)

            // Opening a new forward session supersedes and cancels the in-flight dispatch
            vm.openForwardSession(PendingForwardPayload(body = "Second", attachmentUris = emptyList()))
            firstGate.complete(Unit)
            advanceUntilIdle()

            val active = vm.forwardSessionState.value
            assertNotNull(active)
            assertEquals("Second", active?.payload?.body)
            assertEquals(ForwardSheetPhase.PICKING, active?.phase)

            // Force dismiss cancels cleanly and leaves state null
            vm.requestDismissForwardSession(force = true)
            advanceUntilIdle()
            assertNull(vm.forwardSessionState.value)
        }

    @Test
    fun simSelectionRestore_repopulatesDualSimsAndDoesNotSerializeSimMetadata() =
        runTest(testDispatcher) {
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
                    metadataValue = "true",
                    createdAtEpochMillis = 1_760_000_000_000L,
                    updatedAtEpochMillis = 1_760_000_000_000L,
                ),
            )
            val savedStateHandle = SavedStateHandle()
            val firstVm = createViewModel(activeSimProvider = waveDualSimProvider(), savedStateHandle = savedStateHandle)
            firstVm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            firstVm.openForwardSession(PendingForwardPayload(body = "Dual SIM restore", attachmentUris = emptyList()))
            firstVm.toggleForwardChatSelection(waveSampleChat(1))
            firstVm.requestStartForward()
            assertEquals(ForwardSheetPhase.SIM_SELECTION, firstVm.forwardSessionState.value?.phase)

            val savedJson = savedStateHandle.get<String>("conversation_forward_session_json").orEmpty()
            assertFalse(savedJson.contains("+15559990001"))
            assertFalse(savedJson.contains("8901260"))

            val recreatedVm = createViewModel(activeSimProvider = waveDualSimProvider(), savedStateHandle = savedStateHandle)
            assertEquals(ForwardSheetPhase.SIM_SELECTION, recreatedVm.forwardSessionState.value?.phase)
            assertTrue(
                recreatedVm.forwardSessionState.value
                    ?.availableSims
                    .orEmpty()
                    .isEmpty(),
            )

            recreatedVm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()
            assertEquals(ForwardSheetPhase.SIM_SELECTION, recreatedVm.forwardSessionState.value?.phase)
            assertEquals(
                2,
                recreatedVm.forwardSessionState.value
                    ?.availableSims
                    ?.size,
            )
        }

    @Test
    fun simSelectionRestore_withSingleSimFallsBackToPickingAndClearsSubId() =
        runTest(testDispatcher) {
            val savedStateHandle = SavedStateHandle()
            ForwardSessionSavedStateCodec.save(
                savedStateHandle,
                ConversationForwardSessionState(
                    payload = PendingForwardPayload(body = "Fallback SIM", attachmentUris = emptyList()),
                    selectedChats = listOf(waveSampleChat(1)),
                    phase = ForwardSheetPhase.SIM_SELECTION,
                    selectedSubscriptionId = 2,
                ),
            )

            val recreatedVm = createViewModel(activeSimProvider = waveSingleSimProvider(), savedStateHandle = savedStateHandle)
            assertEquals(ForwardSheetPhase.SIM_SELECTION, recreatedVm.forwardSessionState.value?.phase)

            recreatedVm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            val updated = recreatedVm.forwardSessionState.value
            assertEquals(ForwardSheetPhase.PICKING, updated?.phase)
            assertNull(updated?.selectedSubscriptionId)
            assertEquals(1, updated?.availableSims?.size)
        }

    @Test
    fun emptySimSelectionStep_rendersPoliteLiveRegionFallbackNotice() {
        val payload = PendingForwardPayload(body = "Hello", attachmentUris = emptyList())
        val state =
            ConversationForwardSessionState(
                payload = payload,
                selectedChats = listOf(waveSampleChat(1)),
                phase = ForwardSheetPhase.SIM_SELECTION,
                availableSims = emptyList(),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = payload,
                    sessionState = state,
                    onLoadRecentChats = { emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SIM_SELECTION_STEP).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ConversationForwardSheetTestTags.SIM_SELECTION_EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun vaultLocksMidCountdown_blocksVaultedTargetOnExpiryAndSendNowWhileNormalTargetDispatches() =
        runTest(testDispatcher) {
            seedDelayedForwardAndVaultedTarget(db)
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/20")))
            var isVaultLocked = false

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            // Countdown expiry path: Vault unlocks at tap time, locks before expiry
            vm.openForwardSession(PendingForwardPayload(body = "Mixed forward", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(1))
            vm.toggleForwardChatSelection(waveSampleChat(2))
            vm.requestStartForward(isPrivateVaultLockedProvider = { isVaultLocked })
            assertEquals(ForwardSheetPhase.COUNTDOWN, vm.forwardSessionState.value?.phase)

            isVaultLocked = true
            advanceTimeBy(6_000L)
            advanceUntilIdle()

            val expiryState = vm.forwardSessionState.value
            assertEquals(ForwardSheetPhase.PARTIAL_FAILURE, expiryState?.phase)
            assertEquals(1, expiryState?.sentCount)
            assertEquals(
                listOf(ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED),
                expiryState?.failedTargets?.map { it.reason },
            )
            coVerify(exactly = 1) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000001"), "Mixed forward", 1, any()) }
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) }

            // sendForwardNow path: Vault unlocks at tap time, locks before Send now
            isVaultLocked = false
            vm.openForwardSession(PendingForwardPayload(body = "SendNow vault", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(2))
            vm.requestStartForward(isPrivateVaultLockedProvider = { isVaultLocked })
            assertEquals(ForwardSheetPhase.COUNTDOWN, vm.forwardSessionState.value?.phase)
            isVaultLocked = true
            vm.sendForwardNow()
            advanceUntilIdle()

            assertEquals(ForwardSheetPhase.PARTIAL_FAILURE, vm.forwardSessionState.value?.phase)
            assertEquals(
                listOf(ForwardFanOutFailureReason.VAULT_LOCKED_OR_BLOCKED),
                vm.forwardSessionState.value
                    ?.failedTargets
                    ?.map { it.reason },
            )
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(listOf("+15550000002"), any(), any(), any()) }
        }

    @Test
    fun cancelForwardCountdownOnVaultLock_exitsCountdownWithoutDispatch() =
        runTest(testDispatcher) {
            seedDelayedForwardAndVaultedTarget(db)
            val smsHandler = mockk<OutboundSmsCustodyHandler>()
            coEvery { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } returns
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/21")))

            val vm = createViewModel(outboundSmsCustodyHandler = smsHandler)
            vm.bindConversation(senderAddress = "+15550000099", threadId = 99L)
            advanceUntilIdle()

            vm.openForwardSession(PendingForwardPayload(body = "Cancel on lock", attachmentUris = emptyList()))
            vm.toggleForwardChatSelection(waveSampleChat(2))
            vm.requestStartForward(isPrivateVaultLockedProvider = { false })
            assertEquals(ForwardSheetPhase.COUNTDOWN, vm.forwardSessionState.value?.phase)

            vm.cancelForwardCountdownOnVaultLock()
            advanceTimeBy(10_000L)
            advanceUntilIdle()

            assertEquals(ForwardSheetPhase.PICKING, vm.forwardSessionState.value?.phase)
            assertNull(vm.forwardSessionState.value?.countdown)
            coVerify(exactly = 0) { smsHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }
        }
}

private suspend fun seedDelayedForwardAndVaultedTarget(db: PrivateSmsDatabase) {
    db.appMetadataDao().upsert(
        AppMetadataEntity(
            metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
            metadataValue = "5",
            createdAtEpochMillis = 1_760_000_000_000L,
            updatedAtEpochMillis = 1_760_000_000_000L,
        ),
    )
    db.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(
            threadId = 2L,
            normalizedAddressKey = "+15550000002",
            lockedAtMillis = 1_760_000_000_000L,
        ),
    )
}

private fun waveSampleChat(
    index: Int,
    isVaultOwned: Boolean = false,
): ForwardRecentChatItem =
    ForwardRecentChatItem(
        threadKey = "thread:$index",
        threadId = index.toLong(),
        recipientAddresses = listOf("+1555000000$index"),
        displayLabel = if (index == 1) "Alice" else "Bob",
        subtitle = "+1555000000$index",
        isGroup = false,
        timestampEpochMs = index * 1_000L,
        isVaultOwned = isVaultOwned,
    )

private fun waveSampleThreadRecords(): List<ThreadSmsRecord> =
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

private fun waveSingleSimProvider(): ActiveSimProvider =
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

private fun waveDualSimProvider(): ActiveSimProvider =
    object : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 1,
                    simSlotIndex = 0,
                    carrierName = "Carrier One",
                    displayName = "Personal",
                    phoneNumber = "+15559990001",
                    iccId = "8901260123456789001",
                    isDefaultSms = true,
                ),
                ActiveSimSlot(
                    subscriptionId = 2,
                    simSlotIndex = 1,
                    carrierName = "Carrier Two",
                    displayName = "Work",
                    phoneNumber = "+15559990002",
                    iccId = "8901260123456789002",
                    isDefaultSms = false,
                ),
            )

        override fun getDefaultSmsSubscriptionId(): Int = 1
    }
