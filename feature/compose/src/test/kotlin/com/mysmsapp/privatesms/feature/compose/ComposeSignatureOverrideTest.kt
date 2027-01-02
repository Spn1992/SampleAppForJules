package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [34])
@Suppress("TooManyFunctions")
class ComposeSignatureOverrideTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var testDispatcher: TestDispatcher

    @Before
    fun setUp() {
        testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun composeViewModel_resolvesThreadAndSenderSignatureOverridesForSingleRecipientAndResetsOnMultiple() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+919820100088") } returns 88L
            coEvery { threadRepo.findExistingThreadId("56767") } returns null
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()

            val viewModel = buildComposeViewModel(threadRepository = threadRepo)
            advanceUntilIdle()
            viewModel.onBodyChanged("STOP")

            // Default with no recipient inherits per-SIM signature
            assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)

            // Single short-code recipient with Disabled override suppresses signature completely after debounce
            viewModel.onRecipientsChanged("56767")
            advanceTimeBy(COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS)
            runCurrent()
            assertEquals(ConversationSignatureOverride.Disabled, viewModel.uiState.value.conversationSignatureOverride)
            assertNull(viewModel.uiState.value.activeSignature)
            assertFalse(viewModel.uiState.value.hasConfiguredSignature)
            assertEquals("STOP", viewModel.uiState.value.effectiveBodyWithSignature)

            // Single known recipient mapped to thread:88 resolves Custom override after debounce
            viewModel.onRecipientsChanged("+919820100088")
            advanceTimeBy(COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS)
            runCurrent()
            assertEquals(
                ConversationSignatureOverride.Custom("-- VIP Client"),
                viewModel.uiState.value.conversationSignatureOverride,
            )
            assertEquals("-- VIP Client", viewModel.uiState.value.activeSignature)
            assertEquals("STOP\n-- VIP Client", viewModel.uiState.value.effectiveBodyWithSignature)

            // Multiple recipients resets override back to Inherit immediately without waiting for debounce
            viewModel.onRecipientsChanged("+919820100088, +919820100099")
            runCurrent()
            assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
            assertEquals("-- Work SIM", viewModel.uiState.value.activeSignature)

            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_skipsThreadLookupOnPartialInvalidRecipientText() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId(any()) } returns 88L
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()

            val viewModel = buildComposeViewModel(threadRepository = threadRepo)
            advanceUntilIdle()

            for (partial in listOf("+", "+9", "+91", "56", "Al", "user@")) {
                viewModel.onRecipientsChanged(partial)
                advanceTimeBy(COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS * 2)
                runCurrent()
                assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
            }

            coVerify(exactly = 0) { threadRepo.findExistingThreadId(any()) }
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_coalescesRapidTypingIntoSingleDebouncedLookup() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId(any()) } returns null
            coEvery { threadRepo.findExistingThreadId("+919820100088") } returns 88L
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()

            val viewModel = buildComposeViewModel(threadRepository = threadRepo)
            advanceUntilIdle()

            viewModel.onRecipientsChanged("+919")
            advanceTimeBy(100L)
            runCurrent()
            viewModel.onRecipientsChanged("+9198")
            advanceTimeBy(100L)
            runCurrent()
            viewModel.onRecipientsChanged("+919820100088")
            advanceTimeBy(COMPOSE_RECIPIENT_SIGNATURE_DEBOUNCE_MS - 1L)
            runCurrent()

            coVerify(exactly = 0) { threadRepo.findExistingThreadId(any()) }
            assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)

            advanceTimeBy(1L)
            runCurrent()

            assertEquals(
                ConversationSignatureOverride.Custom("-- VIP Client"),
                viewModel.uiState.value.conversationSignatureOverride,
            )
            coVerify(exactly = 1) { threadRepo.findExistingThreadId("+919820100088") }
            coVerify(exactly = 0) { threadRepo.findExistingThreadId("+919") }
            coVerify(exactly = 0) { threadRepo.findExistingThreadId("+9198") }
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_resolvesConfirmedChipAndClearsImmediatelyWithoutDebounce() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+919820100088") } returns 88L
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()

            val viewModel = buildComposeViewModel(threadRepository = threadRepo)
            advanceUntilIdle()

            viewModel.onRecipientQueryChanged("+919820100088")
            viewModel.onCommitRecipientQuery()
            runCurrent()

            assertEquals(
                ConversationSignatureOverride.Custom("-- VIP Client"),
                viewModel.uiState.value.conversationSignatureOverride,
            )
            coVerify(exactly = 1) { threadRepo.findExistingThreadId("+919820100088") }
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }

            // Removing the chip resets override immediately without debounce
            viewModel.onRemoveRecipientChip("+919820100088")
            runCurrent()
            assertEquals(ConversationSignatureOverride.Inherit, viewModel.uiState.value.conversationSignatureOverride)
        }

    @Test
    fun composeScreen_hideSuppressesCustomChatOverrideOmitsOnSendAndShowRestoresIt() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.findExistingThreadId("+919820100088") } returns 88L
            coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()
            val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)

            val viewModel =
                buildComposeViewModel(
                    threadRepository = threadRepo,
                    custodyHandler = custodyHandler,
                )
            advanceUntilIdle()

            viewModel.onRecipientQueryChanged("+919820100088")
            viewModel.onCommitRecipientQuery()
            viewModel.onBodyChanged("Hello VIP")
            runCurrent()

            assertEquals(
                ConversationSignatureOverride.Custom("-- VIP Client"),
                viewModel.uiState.value.conversationSignatureOverride,
            )
            assertEquals("-- VIP Client", viewModel.uiState.value.activeSignature)

            setComposeScreenContent(viewModel)

            composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_PREVIEW).performScrollTo().assertIsDisplayed()
            composeRule
                .onNodeWithTag(ComposeTestTags.SIGNATURE_TOGGLE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            runCurrent()
            composeRule.waitForIdle()

            assertTrue(viewModel.uiState.value.isSignatureHiddenForSession)
            assertTrue(viewModel.uiState.value.isSignatureEnabled)
            assertNull(viewModel.uiState.value.activeSignature)
            assertEquals("Hello VIP", viewModel.uiState.value.effectiveBodyWithSignature)
            composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_PREVIEW).assertDoesNotExist()
            composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_HIDDEN_ROW).performScrollTo().assertIsDisplayed()

            viewModel.onSendClicked()
            advanceUntilIdle()
            coVerify {
                custodyHandler.sendAndPersistSmsSuspend(
                    recipients = listOf("+919820100088"),
                    body = "Hello VIP",
                    subId = 1,
                    timestampEpochMs = any(),
                )
            }

            composeRule
                .onNodeWithTag(ComposeTestTags.SIGNATURE_SHOW_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            runCurrent()
            composeRule.waitForIdle()

            assertFalse(viewModel.uiState.value.isSignatureHiddenForSession)
            assertEquals("-- VIP Client", viewModel.uiState.value.activeSignature)
            composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_PREVIEW).assertIsDisplayed()
        }

    @Test
    fun composeViewModel_massSmsResolvesPerRecipientSignatureOverridesInOrderAndHandlesPartialFailure() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockMultiRecipientThreadRepo()
            val dispatchedBatches = mutableListOf<Pair<List<String>, String>>()
            val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
            coEvery { custodyHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } answers {
                val recipients = firstArg<List<String>>()
                val body = secondArg<String>()
                dispatchedBatches += recipients to body
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/${dispatchedBatches.size}")), resolvedSubId = 1)
            }

            val viewModel = buildComposeViewModel(threadRepository = threadRepo, custodyHandler = custodyHandler)
            advanceUntilIdle()
            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            viewModel.onRecipientsChanged("56767, +919820100088, +919820100099, +919820100077")
            viewModel.onBodyChanged("Hello all")
            viewModel.onSendClicked()
            advanceUntilIdle()

            assertEquals(
                listOf(
                    listOf("56767") to "Hello all",
                    listOf("+919820100088") to "Hello all\n-- VIP Client",
                    listOf("+919820100099", "+919820100077") to "Hello all\n-- Work SIM",
                ),
                dispatchedBatches,
            )
            assertTrue(viewModel.uiState.value.sentSuccessfully)
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }

            val failedUri = Uri.parse("content://sms/99")
            val merged =
                mergeOutboundSmsResults(
                    results =
                        listOf(
                            OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")), resolvedSubId = 1),
                            OutboundSmsResult.Failed(listOf(failedUri), "Radio failed"),
                        ),
                    fallbackSubId = 1,
                )
            assertTrue(merged is OutboundSmsResult.Failed)
            assertEquals(listOf(failedUri), (merged as OutboundSmsResult.Failed).failedUris)
        }

    @Test
    fun composeViewModel_massSmsSendDelayExitFlushResolvesPerRecipientOverrides() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            db.appMetadataDao().upsert(AppMetadataEntity(KEY_SMS_SEND_DELAY_SECONDS, "5", 1_000L, 1_000L))
            val threadRepo = mockMultiRecipientThreadRepo()
            val dispatchedBatches = mutableListOf<Pair<List<String>, String>>()
            val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
            coEvery { custodyHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } answers {
                dispatchedBatches += firstArg<List<String>>() to secondArg<String>()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/${dispatchedBatches.size}")), resolvedSubId = 1)
            }

            val viewModel = buildComposeViewModel(threadRepository = threadRepo, custodyHandler = custodyHandler)
            advanceUntilIdle()
            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            viewModel.onRecipientsChanged("56767, +919820100088, +919820100099")
            viewModel.onBodyChanged("Flush me")
            viewModel.onSendClicked()
            runCurrent()

            assertTrue(viewModel.uiState.value.isSendCountdownActive)
            assertTrue(dispatchedBatches.isEmpty())

            viewModel.flushPendingSmsSendOnExit()
            advanceUntilIdle()

            assertEquals(
                listOf(
                    listOf("56767") to "Flush me",
                    listOf("+919820100088") to "Flush me\n-- VIP Client",
                    listOf("+919820100099") to "Flush me\n-- Work SIM",
                ),
                dispatchedBatches,
            )
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_massSmsSessionHideSuppressesCustomAndInheritedOverrides() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockMultiRecipientThreadRepo()
            val dispatchedBatches = mutableListOf<Pair<List<String>, String>>()
            val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
            coEvery { custodyHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) } answers {
                dispatchedBatches += firstArg<List<String>>() to secondArg<String>()
                OutboundSmsResult.Sent(listOf(Uri.parse("content://sms/1")), resolvedSubId = 1)
            }

            val viewModel = buildComposeViewModel(threadRepository = threadRepo, custodyHandler = custodyHandler)
            advanceUntilIdle()
            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            viewModel.onRecipientsChanged("56767, +919820100088, +919820100099")
            viewModel.onBodyChanged("No sig")
            viewModel.setSignatureEnabled(false)
            viewModel.onSendClicked()
            advanceUntilIdle()

            assertEquals(
                listOf(listOf("56767", "+919820100088", "+919820100099") to "No sig"),
                dispatchedBatches,
            )
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_multiRecipientScheduledSmsResolvesPerRecipientOverrides() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockMultiRecipientThreadRepo()
            val scheduledBodies = mutableListOf<Pair<String, String>>()
            val scheduler = mockk<ScheduledSmsRadioDispatcher>(relaxed = true)
            coEvery {
                scheduler.scheduleMessage(
                    scheduleUuid = any(),
                    conversationId = any(),
                    recipientAddress = any(),
                    recipientDisplayName = any(),
                    bodyText = any(),
                    subId = any(),
                    simLabel = any(),
                    scheduledForEpochMillis = any(),
                    nowEpochMillis = any(),
                    recurrenceRule = any(),
                    recurrenceEndEpochMillis = any(),
                    recurrenceMaxOccurrences = any(),
                )
            } answers {
                scheduledBodies += arg<String>(2) to arg<String>(4)
                mockk(relaxed = true)
            }

            val viewModel = buildComposeViewModel(threadRepository = threadRepo, scheduledSmsRadioDispatcher = scheduler)
            advanceUntilIdle()
            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
            viewModel.onRecipientsChanged("56767, +919820100088, +919820100099")
            viewModel.onBodyChanged("Hello later")
            viewModel.onConfirmScheduleClicked(nowEpochMillis = 1_700_000_000_000L)
            advanceUntilIdle()

            assertEquals(
                listOf(
                    "56767" to "Hello later",
                    "+919820100088" to "Hello later\n-- VIP Client",
                    "+919820100099" to "Hello later\n-- Work SIM",
                ),
                scheduledBodies,
            )
            assertTrue(viewModel.uiState.value.scheduledSuccessfully)
            coVerify(exactly = 0) { threadRepo.resolveThreadId(any()) }
        }

    @Test
    fun composeViewModel_groupMmsKeepsSharedBodyAcrossPerRecipientOverrides() =
        runTest(testDispatcher) {
            seedSignatureOverrides()
            val threadRepo = mockMultiRecipientThreadRepo()
            val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
            val mmsCoordinator = mockk<MmsTransportCoordinator>(relaxed = true)
            val requestSlot = slot<OutboundMmsRequest>()
            coEvery { mmsCoordinator.sendMultimediaMessageSuspend(capture(requestSlot), any()) } returns
                MmsSubmissionResult.InFlight(
                    transferId = "mms-transfer-1",
                    mmsId = 1L,
                    stagedContentUri = Uri.parse("content://mms/1"),
                    slotId = "sim-1",
                )

            val viewModel =
                buildComposeViewModel(
                    threadRepository = threadRepo,
                    custodyHandler = custodyHandler,
                    mmsTransportCoordinator = mmsCoordinator,
                )
            advanceUntilIdle()
            viewModel.setMultiRecipientSendMode(MultiRecipientSendMode.GROUP_MMS)
            viewModel.onRecipientsChanged("56767, +919820100088, +919820100099")
            viewModel.onBodyChanged("Hello group")
            viewModel.onSendClicked()
            advanceUntilIdle()

            assertEquals(listOf("56767", "+919820100088", "+919820100099"), requestSlot.captured.recipients)
            assertEquals("Hello group\n-- Work SIM", requestSlot.captured.textBody)
            coVerify(exactly = 0) { custodyHandler.sendAndPersistSmsSuspend(any(), any(), any(), any()) }
        }

    private fun mockMultiRecipientThreadRepo(): TelephonyThreadRepository {
        val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
        coEvery { threadRepo.findExistingThreadId(any()) } returns null
        coEvery { threadRepo.findExistingThreadId("+919820100088") } returns 88L
        coEvery { threadRepo.loadMessagesForThread(any(), any()) } returns emptyList<ThreadSmsRecord>()
        return threadRepo
    }

    private fun setComposeScreenContent(viewModel: ComposeViewModel) {
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onToggleSignatureEnabled = viewModel::setSignatureEnabled,
                )
            }
        }
    }

    private suspend fun seedSignatureOverrides() {
        val dao = db.appMetadataDao()
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global", 1_000L, 1_000L))
        dao.upsert(AppMetadataEntity(SmsSignatureResolver.simSignatureKey(1), "-- Work SIM", 1_000L, 1_000L))
        dao.upsert(
            AppMetadataEntity(
                SmsSignatureResolver.threadSignatureKey("sender:56767"),
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                1_000L,
                1_000L,
            ),
        )
        dao.upsert(
            AppMetadataEntity(
                SmsSignatureResolver.threadSignatureKey("thread:88"),
                SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Custom("-- VIP Client"))!!,
                1_000L,
                1_000L,
            ),
        )
    }

    private fun buildComposeViewModel(
        threadRepository: TelephonyThreadRepository,
        custodyHandler: OutboundSmsCustodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true),
        mmsTransportCoordinator: MmsTransportCoordinator? = null,
        scheduledSmsRadioDispatcher: ScheduledSmsRadioDispatcher? = null,
    ): ComposeViewModel {
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> = listOf(ActiveSimSlot(1, 0, "Work", "Carrier", isDefaultSms = true))

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = simProvider,
            mmsTransportCoordinator = mmsTransportCoordinator,
            scheduledSmsRadioDispatcher = scheduledSmsRadioDispatcher,
            scheduledMessageLedgerDao = db.scheduledMessageLedgerDao(),
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = threadRepository,
            ioDispatcher = testDispatcher,
        )
    }
}
