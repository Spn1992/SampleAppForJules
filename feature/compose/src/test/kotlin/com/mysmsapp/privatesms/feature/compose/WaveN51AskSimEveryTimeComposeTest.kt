package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("LargeClass")
class WaveN51AskSimEveryTimeComposeTest {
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
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 11,
            simSlotIndex = 0,
            carrierName = "Jio",
            displayName = "Jio 4G",
            isDefaultSms = true,
        )
    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 22,
            simSlotIndex = 1,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = false,
        )

    private data class SentSmsRecord(
        val subId: Int,
        val recipient: String,
        val body: String,
    )

    @Test
    fun `ask every time intercepts SMS send, shows SIM picker sheet, and dispatches with chosen SIM`() {
        val sentSms = mutableListOf<SentSmsRecord>()
        val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
        val viewModel =
            createViewModel(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                appMetadataDao = metadataDao,
                onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
            )

        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSelectSim = viewModel::onSelectSim,
                    onSendSimSelected = viewModel::onSendSimSelected,
                    onDismissSendSimPickerSheet = viewModel::onDismissSendSimPickerSheet,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                )
            }
        }

        composeRule.waitUntil(5_000) {
            viewModel.uiState.value.askSimEveryTime &&
                viewModel.uiState.value.selectedSubscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        assertEquals(DualSimSelectionState.ASK_EVERY_TIME_LABEL, viewModel.uiState.value.selectedSimChipLabel)

        viewModel.onRecipientsChanged("+15551234567")
        viewModel.onBodyChanged("Hello from dual SIM")
        viewModel.onSendClicked()

        composeRule.waitUntil(5_000) { viewModel.uiState.value.showSendSimPickerSheet }
        assertTrue("Send should be intercepted until SIM is chosen", sentSms.isEmpty())

        composeRule.onNodeWithTag(ComposeTestTags.SEND_SIM_PICKER_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ComposeTestTags.sendSimPickerOption(sim2.subscriptionId))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitUntil(5_000) { sentSms.size == 1 }
        assertEquals(sim2.subscriptionId, sentSms.single().subId)
        assertEquals("Hello from dual SIM", sentSms.single().body)
        assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
    }

    @Test
    fun `dismissing SIM picker sheet cancels dispatch cleanly and preserves draft and attachments`() {
        val sentMms = mutableListOf<OutboundMmsRequest>()
        val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
        val viewModel =
            createViewModel(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                appMetadataDao = metadataDao,
                mmsCoordinator = FakeMmsTransportCoordinator { req -> sentMms += req },
            )

        composeRule.waitUntil(5_000) { viewModel.uiState.value.askSimEveryTime }
        viewModel.onRecipientsChanged("+15559876543")
        viewModel.onBodyChanged("Photo attached")
        viewModel.onAddAttachment(Uri.parse("content://media/image/1"))
        composeRule.waitUntil(5_000) { viewModel.uiState.value.pendingAttachments.size == 1 }

        viewModel.onSendClicked()
        assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
        assertTrue(sentMms.isEmpty())

        viewModel.onDismissSendSimPickerSheet()
        assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
        assertTrue(sentMms.isEmpty())
        assertEquals("Photo attached", viewModel.uiState.value.body)
        assertEquals(1, viewModel.uiState.value.pendingAttachments.size)
        assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, viewModel.uiState.value.selectedSubscriptionId)

        // Tapping Send again and choosing SIM 2 dispatches MMS with subscriptionId = 22.
        viewModel.onSendClicked()
        assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
        viewModel.onSendSimSelected(sim2.subscriptionId)

        composeRule.waitUntil(5_000) { sentMms.size == 1 }
        assertEquals(sim2.subscriptionId, sentMms.single().subscriptionId)
    }

    @Test
    fun `ask every time bypasses prompt after manual SIM selection, on single-SIM, and when permission denied`() {
        val sentSms = mutableListOf<SentSmsRecord>()
        val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))

        // 1. Manual SIM chip selection bypasses send prompt.
        val dualSimVm =
            createViewModel(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                appMetadataDao = metadataDao,
                onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
            )
        composeRule.waitUntil(5_000) { dualSimVm.uiState.value.askSimEveryTime }
        dualSimVm.onSelectSim(sim1.subscriptionId)
        dualSimVm.onRecipientsChanged("+15551112222")
        dualSimVm.onBodyChanged("Manual SIM chosen")
        dualSimVm.onSendClicked()
        composeRule.waitUntil(5_000) { sentSms.size == 1 }
        assertFalse(dualSimVm.uiState.value.showSendSimPickerSheet)
        assertEquals(sim1.subscriptionId, sentSms.last().subId)

        // 2. Single-SIM device bypasses prompt automatically.
        val singleSimVm =
            createViewModel(
                activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1)),
                appMetadataDao = metadataDao,
                onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
            )
        composeRule.waitUntil(5_000) { singleSimVm.uiState.value.askSimEveryTime }
        singleSimVm.onRecipientsChanged("+15551113333")
        singleSimVm.onBodyChanged("Single SIM send")
        singleSimVm.onSendClicked()
        composeRule.waitUntil(5_000) { sentSms.size == 2 }
        assertFalse(singleSimVm.uiState.value.showSendSimPickerSheet)
        assertEquals(sim1.subscriptionId, sentSms.last().subId)

        // 3. Denied READ_PHONE_STATE bypasses prompt automatically.
        val deniedVm =
            createViewModel(
                activeSimProvider = FakeActiveSimProvider(hasPermission = false, sims = listOf(sim1, sim2)),
                appMetadataDao = metadataDao,
                onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
            )
        composeRule.waitUntil(5_000) { deniedVm.uiState.value.askSimEveryTime }
        deniedVm.onRecipientsChanged("+15551114444")
        deniedVm.onBodyChanged("Permission denied send")
        deniedVm.onSendClicked()
        composeRule.waitUntil(5_000) { sentSms.size == 3 }
        assertFalse(deniedVm.uiState.value.showSendSimPickerSheet)
    }

    @Test
    @Suppress("LongMethod")
    fun `ask every time intercepts scheduled SMS confirmation, shows SIM picker sheet, and schedules with chosen SIM`() =
        runBlocking {
            val sentSms = mutableListOf<SentSmsRecord>()
            val sentMms = mutableListOf<OutboundMmsRequest>()
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    mmsCoordinator = FakeMmsTransportCoordinator { req -> sentMms += req },
                    onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
                    includeScheduler = true,
                )

            composeRule.setContent {
                val state by viewModel.uiState.collectAsState()
                MySmsTheme {
                    ComposeScreen(
                        uiState = state,
                        onRecipientsChanged = viewModel::onRecipientsChanged,
                        onBodyChanged = viewModel::onBodyChanged,
                        onSelectSim = viewModel::onSelectSim,
                        onSendSimSelected = viewModel::onSendSimSelected,
                        onDismissSendSimPickerSheet = viewModel::onDismissSendSimPickerSheet,
                        onSendClick = viewModel::onSendClicked,
                        onBackClick = {},
                    )
                }
            }

            composeRule.waitUntil(5_000) {
                viewModel.uiState.value.askSimEveryTime &&
                    viewModel.uiState.value.selectedSubscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }

            val now = System.currentTimeMillis()
            val scheduledTime = now + 3_600_000L
            viewModel.onRecipientsChanged("+15551234567")
            viewModel.onBodyChanged("Scheduled hello from dual SIM")
            viewModel.onOpenScheduleSheet()
            viewModel.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)

            composeRule.waitUntil(5_000) { viewModel.uiState.value.showSendSimPickerSheet }
            assertFalse(viewModel.uiState.value.showScheduleSheet)
            assertEquals(
                ComposePendingSimPickerAction.Schedule(scheduledTime),
                viewModel.uiState.value.pendingSimPickerAction,
            )
            assertTrue(
                "Ledger should remain empty until SIM is chosen",
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )
            assertTrue("Immediate SMS must not be sent", sentSms.isEmpty())
            assertTrue("Immediate MMS must not be sent", sentMms.isEmpty())

            composeRule.onNodeWithTag(ComposeTestTags.SEND_SIM_PICKER_SHEET).assertIsDisplayed()
            composeRule
                .onNodeWithTag(ComposeTestTags.sendSimPickerOption(sim2.subscriptionId))
                .assertIsDisplayed()
                .performClick()

            composeRule.waitUntil(5_000) { viewModel.uiState.value.scheduledSuccessfully }
            val rows = db.scheduledMessageLedgerDao().observeAllWithParts().first()
            assertEquals(1, rows.size)
            val saved = rows.single().message
            assertEquals(sim2.subscriptionId, saved.subId)
            assertEquals(sim2.chipLabel, saved.simLabel)
            assertEquals("Scheduled hello from dual SIM", saved.bodyText)
            assertFalse(saved.isMms)
            assertEquals(scheduledTime, saved.scheduledForEpochMillis)
            assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(ComposePendingSimPickerAction.SendNow, viewModel.uiState.value.pendingSimPickerAction)
            assertTrue("Immediate SMS must never fire for scheduled send", sentSms.isEmpty())
            assertTrue("Immediate MMS must never fire for scheduled send", sentMms.isEmpty())
        }

    @Test
    fun `ask every time intercepts scheduled MMS confirmation and persists chosen SIM without immediate dispatch`() =
        runBlocking {
            val sentSms = mutableListOf<SentSmsRecord>()
            val sentMms = mutableListOf<OutboundMmsRequest>()
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    mmsCoordinator = FakeMmsTransportCoordinator { req -> sentMms += req },
                    onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
                    includeScheduler = true,
                )

            composeRule.waitUntil(5_000) { viewModel.uiState.value.askSimEveryTime }

            val now = System.currentTimeMillis()
            val scheduledTime = now + 7_200_000L
            viewModel.onRecipientsChanged("+15552223333")
            viewModel.onBodyChanged("Scheduled MMS body")
            viewModel.onToggleSubjectFieldVisibility()
            viewModel.onSubjectChanged("Project Update")
            assertTrue(viewModel.uiState.value.isMmsMode)

            viewModel.onOpenScheduleSheet()
            viewModel.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)

            assertFalse(viewModel.uiState.value.showScheduleSheet)
            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(
                ComposePendingSimPickerAction.Schedule(scheduledTime),
                viewModel.uiState.value.pendingSimPickerAction,
            )
            assertTrue(
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )

            viewModel.onSendSimSelected(sim2.subscriptionId, nowEpochMillis = now)

            composeRule.waitUntil(5_000) { viewModel.uiState.value.scheduledSuccessfully }
            val rows = db.scheduledMessageLedgerDao().observeAllWithParts().first()
            assertEquals(1, rows.size)
            val saved = rows.single().message
            assertTrue(saved.isMms)
            assertEquals("Project Update", saved.mmsSubject)
            assertEquals(sim2.subscriptionId, saved.subId)
            assertEquals(sim2.chipLabel, saved.simLabel)
            assertTrue("Immediate MMS must never fire for scheduled send", sentMms.isEmpty())
            assertTrue("Immediate SMS must never fire for scheduled send", sentSms.isEmpty())
        }

    @Test
    fun `dismissing SIM picker during pending schedule leaves ledger unchanged, preserves schedule state, and allows immediate send`() =
        runBlocking {
            val sentSms = mutableListOf<SentSmsRecord>()
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    onSendSms = { subId, recipient, body -> sentSms += SentSmsRecord(subId, recipient, body) },
                    includeScheduler = true,
                )

            composeRule.waitUntil(5_000) { viewModel.uiState.value.askSimEveryTime }

            val now = System.currentTimeMillis()
            val scheduledTime = now + 5_400_000L
            viewModel.onRecipientsChanged("+15554445555")
            viewModel.onBodyChanged("Draft to keep")
            viewModel.onOpenScheduleSheet()
            viewModel.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)

            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(
                ComposePendingSimPickerAction.Schedule(scheduledTime),
                viewModel.uiState.value.pendingSimPickerAction,
            )

            viewModel.onDismissSendSimPickerSheet()

            assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(ComposePendingSimPickerAction.SendNow, viewModel.uiState.value.pendingSimPickerAction)
            assertEquals("Draft to keep", viewModel.uiState.value.body)
            assertEquals(SchedulePresetOption.CUSTOM, viewModel.uiState.value.selectedPreset)
            assertEquals(scheduledTime, viewModel.uiState.value.customScheduledEpochMillis)
            assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, viewModel.uiState.value.selectedSubscriptionId)
            assertTrue(
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )

            // A subsequent immediate send should prompt for SIM and dispatch immediately, not schedule.
            viewModel.onSendClicked()
            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(ComposePendingSimPickerAction.SendNow, viewModel.uiState.value.pendingSimPickerAction)
            viewModel.onSendSimSelected(sim1.subscriptionId, nowEpochMillis = now)

            composeRule.waitUntil(5_000) { sentSms.size == 1 }
            assertEquals(sim1.subscriptionId, sentSms.single().subId)
            assertEquals("Draft to keep", sentSms.single().body)
            assertTrue(
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun `ask every time bypasses schedule SIM picker after manual SIM selection, on single-SIM, and when permission denied`() =
        runBlocking {
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val now = System.currentTimeMillis()
            val scheduledTime = now + 3_600_000L

            // 1. Manual SIM chip pre-selection bypasses picker and schedules directly.
            val manualVm =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    includeScheduler = true,
                )
            composeRule.waitUntil(5_000) { manualVm.uiState.value.askSimEveryTime }
            manualVm.onSelectSim(sim1.subscriptionId)
            manualVm.onRecipientsChanged("+15556660001")
            manualVm.onBodyChanged("Manual SIM schedule")
            manualVm.onOpenScheduleSheet()
            manualVm.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            manualVm.onConfirmScheduleClicked(nowEpochMillis = now)
            composeRule.waitUntil(5_000) { manualVm.uiState.value.scheduledSuccessfully }
            assertFalse(manualVm.uiState.value.showSendSimPickerSheet)

            // 2. Single-SIM device bypasses picker and schedules directly.
            val singleSimVm =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1)),
                    appMetadataDao = metadataDao,
                    includeScheduler = true,
                )
            composeRule.waitUntil(5_000) { singleSimVm.uiState.value.askSimEveryTime }
            singleSimVm.onRecipientsChanged("+15556660002")
            singleSimVm.onBodyChanged("Single SIM schedule")
            singleSimVm.onOpenScheduleSheet()
            singleSimVm.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            singleSimVm.onConfirmScheduleClicked(nowEpochMillis = now)
            composeRule.waitUntil(5_000) { singleSimVm.uiState.value.scheduledSuccessfully }
            assertFalse(singleSimVm.uiState.value.showSendSimPickerSheet)

            // 3. Denied READ_PHONE_STATE bypasses picker and schedules directly.
            val deniedVm =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = false, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    includeScheduler = true,
                )
            composeRule.waitUntil(5_000) { deniedVm.uiState.value.askSimEveryTime }
            deniedVm.onRecipientsChanged("+15556660003")
            deniedVm.onBodyChanged("Permission denied schedule")
            deniedVm.onOpenScheduleSheet()
            deniedVm.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            deniedVm.onConfirmScheduleClicked(nowEpochMillis = now)
            composeRule.waitUntil(5_000) { deniedVm.uiState.value.scheduledSuccessfully }
            assertFalse(deniedVm.uiState.value.showSendSimPickerSheet)

            val rowsByBody =
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .associateBy { it.message.bodyText }
            assertEquals(3, rowsByBody.size)
            assertEquals(sim1.subscriptionId, rowsByBody["Manual SIM schedule"]?.message?.subId)
            assertEquals(sim1.chipLabel, rowsByBody["Manual SIM schedule"]?.message?.simLabel)
            assertEquals(sim1.subscriptionId, rowsByBody["Single SIM schedule"]?.message?.subId)
            assertEquals(null, rowsByBody["Permission denied schedule"]?.message?.subId)
        }

    @Test
    fun `editing existing scheduled message under ask every time bypasses SIM picker and updates in one step`() =
        runBlocking {
            val scheduleUuid = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val updatedScheduledFor = now + 7_200_000L
            db.scheduledMessageLedgerDao().upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = scheduleUuid,
                    conversationId = 10L,
                    recipientAddress = "+15557778888",
                    recipientDisplayName = "+15557778888",
                    bodyText = "Original scheduled text",
                    subId = sim1.subscriptionId,
                    simLabel = sim1.chipLabel,
                    scheduledForEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    state = "SCHEDULED",
                    attemptCount = 0,
                    createdAtEpochMillis = now - 60_000L,
                    updatedAtEpochMillis = now - 60_000L,
                ),
            )
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    savedStateHandle = SavedStateHandle(mapOf(ComposeDestination::scheduleUuid.name to scheduleUuid)),
                    includeScheduler = true,
                )

            composeRule.waitUntil(5_000) {
                viewModel.uiState.value.isEditingScheduledSms &&
                    viewModel.uiState.value.askSimEveryTime
            }

            viewModel.onBodyChanged("Updated scheduled text")
            viewModel.onSetCustomScheduleEpochMillis(updatedScheduledFor, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)

            composeRule.waitUntil(5_000) { viewModel.uiState.value.scheduledSuccessfully }
            assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
            val updated = db.scheduledMessageLedgerDao().getWithParts(scheduleUuid)
            assertEquals("Updated scheduled text", updated?.message?.bodyText)
            assertEquals(updatedScheduledFor, updated?.message?.scheduledForEpochMillis)
            assertEquals(sim1.subscriptionId, updated?.message?.subId)
        }

    @Test
    fun `deep link with initialOpenScheduleSheet still prompts for SIM at confirmation under ask every time`() =
        runBlocking {
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val savedStateHandle =
                SavedStateHandle(
                    mapOf(
                        ComposeDestination::recipients.name to "+15559990000",
                        ComposeDestination::body.name to "Deep linked schedule",
                        ComposeDestination::openSchedule.name to true,
                    ),
                )
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    savedStateHandle = savedStateHandle,
                    includeScheduler = true,
                )

            composeRule.waitUntil(5_000) {
                viewModel.uiState.value.askSimEveryTime && viewModel.uiState.value.showScheduleSheet
            }

            val now = System.currentTimeMillis()
            val scheduledTime = now + 3_600_000L
            viewModel.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)

            assertFalse(viewModel.uiState.value.showScheduleSheet)
            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
            assertTrue(
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )

            viewModel.onSendSimSelected(sim2.subscriptionId, nowEpochMillis = now)
            composeRule.waitUntil(5_000) { viewModel.uiState.value.scheduledSuccessfully }

            val saved =
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .single()
                    .message
            assertEquals(sim2.subscriptionId, saved.subId)
            assertEquals(sim2.chipLabel, saved.simLabel)
        }

    @Test
    @Suppress("LongMethod")
    fun `pending schedule clears when ask every time turns off or manual SIM selected, and re-validates expired time`() =
        runBlocking {
            val metadataDao = InMemoryAppMetadataDao(mapOf(DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME to "true"))
            val viewModel =
                createViewModel(
                    activeSimProvider = FakeActiveSimProvider(hasPermission = true, sims = listOf(sim1, sim2)),
                    appMetadataDao = metadataDao,
                    includeScheduler = true,
                )

            composeRule.waitUntil(5_000) { viewModel.uiState.value.askSimEveryTime }

            val now = System.currentTimeMillis()
            val scheduledTime = now + 60_000L
            viewModel.onRecipientsChanged("+15551010101")
            viewModel.onBodyChanged("Expiry and reset checks")
            viewModel.onOpenScheduleSheet()
            viewModel.onSetCustomScheduleEpochMillis(scheduledTime, nowEpochMillis = now)
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)
            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)

            // 1. Turning Ask every time off closes picker and clears pending schedule action.
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
                    metadataValue = "false",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            composeRule.waitUntil(5_000) { !viewModel.uiState.value.askSimEveryTime }
            assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(ComposePendingSimPickerAction.SendNow, viewModel.uiState.value.pendingSimPickerAction)

            // 2. Re-enable Ask every time, re-trigger pending schedule, and test expired timestamp on SIM selection.
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = DualSimSelectionState.METADATA_KEY_ASK_SIM_EVERY_TIME,
                    metadataValue = "true",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 3_000L,
                ),
            )
            composeRule.waitUntil(5_000) {
                viewModel.uiState.value.askSimEveryTime &&
                    viewModel.uiState.value.selectedSubscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID
            }
            viewModel.onConfirmScheduleClicked(nowEpochMillis = now)
            assertTrue(viewModel.uiState.value.showSendSimPickerSheet)
            assertEquals(
                ComposePendingSimPickerAction.Schedule(scheduledTime),
                viewModel.uiState.value.pendingSimPickerAction,
            )

            // Selecting a SIM after scheduledTime has passed should fail future-time re-validation.
            viewModel.onSendSimSelected(sim2.subscriptionId, nowEpochMillis = scheduledTime + 1_000L)
            assertFalse(viewModel.uiState.value.showSendSimPickerSheet)
            assertTrue(viewModel.uiState.value.showScheduleSheet)
            assertEquals(
                ComposeUiText.Resource(R.string.compose_schedule_future_time_error),
                viewModel.uiState.value.scheduleValidationErrorText,
            )
            assertEquals(ComposePendingSimPickerAction.SendNow, viewModel.uiState.value.pendingSimPickerAction)
            assertTrue(
                db
                    .scheduledMessageLedgerDao()
                    .observeAllWithParts()
                    .first()
                    .isEmpty(),
            )
        }

    @Suppress("LongMethod", "LongParameterList")
    private fun createViewModel(
        activeSimProvider: ActiveSimProvider,
        appMetadataDao: AppMetadataDao,
        mmsCoordinator: MmsTransportCoordinator? = null,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        includeScheduler: Boolean = false,
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()

                override fun isNotificationsPermissionGranted(): Boolean = true
            }
        val transportGateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSendSms(subId, destinationAddress, body)
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val notificationDispatcher =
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
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = transportGateway,
                notificationDispatcher = notificationDispatcher,
                backgroundInboxSorter = sorter,
            )
        val attachmentLoader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "photo.jpg",
                        sizeBytes = 1024L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "photo.jpg",
                    )
            }
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200,
                    )
            }
        val exactAlarmCapability =
            if (includeScheduler) {
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                }
            } else {
                null
            }
        return ComposeViewModel(
            savedStateHandle = savedStateHandle,
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = activeSimProvider,
            mmsTransportCoordinator = mmsCoordinator,
            mmsAttachmentUriLoader = attachmentLoader,
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            scheduledMessageLedgerDao = if (includeScheduler) db.scheduledMessageLedgerDao() else null,
            exactAlarmCapability = exactAlarmCapability,
            appMetadataDao = appMetadataDao,
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            if (includeScheduler) {
                scheduledMessageCreatorOverride = ::persistCreatedScheduledMessage
                scheduledMessageUpdaterOverride = ::persistUpdatedScheduledMessage
            }
        }
    }

    private suspend fun persistCreatedScheduledMessage(args: ComposeViewModel.ScheduledMessageCreateArgs): Boolean {
        val dao = db.scheduledMessageLedgerDao()
        if (args.isMms) {
            dao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = UUID.randomUUID().toString(),
                    conversationId = 0L,
                    recipientAddress = args.recipientList.first(),
                    recipientDisplayName = args.recipientList.joinToString(", "),
                    bodyText = args.bodyText,
                    subId = args.subId,
                    simLabel = args.simLabel,
                    scheduledForEpochMillis = args.scheduledForEpochMillis,
                    exactAlarmGranted = true,
                    state = "SCHEDULED",
                    attemptCount = 0,
                    createdAtEpochMillis = args.nowEpochMillis,
                    updatedAtEpochMillis = args.nowEpochMillis,
                    isMms = true,
                    mmsSubject = args.mmsSubject,
                    attachmentCount = args.attachments.size,
                ),
            )
            return true
        }
        args.recipientList.forEach { recipient ->
            dao.upsertMessage(
                ScheduledMessageEntity(
                    scheduleUuid = UUID.randomUUID().toString(),
                    conversationId = 0L,
                    recipientAddress = recipient,
                    recipientDisplayName = recipient,
                    bodyText = args.bodyText,
                    subId = args.subId,
                    simLabel = args.simLabel,
                    scheduledForEpochMillis = args.scheduledForEpochMillis,
                    exactAlarmGranted = true,
                    state = "SCHEDULED",
                    attemptCount = 0,
                    createdAtEpochMillis = args.nowEpochMillis,
                    updatedAtEpochMillis = args.nowEpochMillis,
                ),
            )
        }
        return true
    }

    private suspend fun persistUpdatedScheduledMessage(args: ScheduledMessageUpdateArgs): ScheduledMessageWithParts? {
        val dao = db.scheduledMessageLedgerDao()
        val existing = dao.getWithParts(args.scheduleUuid) ?: return null
        val updated =
            existing.message.copy(
                bodyText = args.bodyText,
                subId = args.subId,
                simLabel = args.simLabel,
                scheduledForEpochMillis = args.scheduledForEpochMillis,
                updatedAtEpochMillis = args.nowEpochMillis,
                mmsSubject = if (args.updateMmsSubject) args.mmsSubject else existing.message.mmsSubject,
            )
        dao.upsertMessage(updated)
        return dao.getWithParts(args.scheduleUuid)
    }

    private class FakeActiveSimProvider(
        private val hasPermission: Boolean,
        private val sims: List<ActiveSimSlot>,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = hasPermission

        override fun getActiveSims(): List<ActiveSimSlot> = if (hasPermission) sims else emptyList()

        override fun getDefaultSmsSubscriptionId(): Int = sims.firstOrNull { it.isDefaultSms }?.subscriptionId ?: -1
    }

    private class FakeMmsTransportCoordinator(
        private val onSend: (OutboundMmsRequest) -> Unit,
    ) : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            onSend(request)
            return MmsSubmissionResult.InFlight(
                transferId = "mms-1",
                mmsId = 901L,
                stagedContentUri = Uri.parse("content://mms/staged/1"),
                slotId = "slot-1",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = error("Not used")

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = error("Not used")

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = error("Not used")

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }

    private class InMemoryAppMetadataDao(
        initial: Map<String, String> = emptyMap(),
    ) : AppMetadataDao {
        private val state =
            MutableStateFlow(
                initial.mapValues { (key, value) ->
                    AppMetadataEntity(
                        metadataKey = key,
                        metadataValue = value,
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 1_000L,
                    )
                },
            )

        override suspend fun upsert(entity: AppMetadataEntity) {
            state.value = state.value + (entity.metadataKey to entity)
        }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { state.value[it] }

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = state.map { map -> keys.mapNotNull { map[it] } }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }
}
