package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeA11yPerfAndSendFixesTest {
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

    @Test
    fun composeViewModel_cachesRecentContactsAndAvoidsRepeatedFullTableLoads() {
        val dao =
            CountingInboxThreadSummaryDao(
                listOf(
                    sampleThread(1L, "+919820100101", 2_000_002L),
                    sampleThread(2L, "+919820100102", 2_000_001L),
                ),
            )
        val contactsResolver =
            ToggleableContactsResolver(
                granted = false,
                byPhone =
                    mapOf(
                        "+919820100101" to ContactSummary(displayName = "Aarav", phoneNumber = "+919820100101"),
                        "+919820100102" to ContactSummary(displayName = "Diya", phoneNumber = "+919820100102"),
                    ),
            )
        val vm = buildViewModel(inboxThreadSummaryDao = dao, contactsResolver = contactsResolver)

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.recentContacts.size == 2
        }
        assertEquals(1, dao.getAllCalls.get())

        // Clearing query, committing chips, and removing chips should filter in-memory without re-reading Room.
        vm.onRecipientQueryChanged("98")
        vm.onRecipientQueryChanged("")
        vm.onRecipientQueryChanged("+919820100101")
        vm.onCommitRecipientQuery()
        assertEquals(1, vm.uiState.value.displayedContactSuggestions.size)
        vm.onRemoveRecipientChip("+919820100101")
        assertEquals(2, vm.uiState.value.displayedContactSuggestions.size)
        assertEquals(1, dao.getAllCalls.get())

        // Granting READ_CONTACTS re-resolves names from cached addresses without re-reading all threads.
        contactsResolver.granted = true
        vm.onContactsPermissionResult(granted = true)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.recentContacts
                .firstOrNull()
                ?.displayName == "Aarav"
        }
        assertEquals(1, dao.getAllCalls.get())
    }

    @Test
    fun simpleCharsChip_satisfiesWcagLabelInNameWithVisibleLabelInContentDescription() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            body = "Smart \u201Cquotes\u201D test",
                            simpleCharactersEnabled = false,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSimpleCharacters = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SIMPLE_CHARS_TOGGLE)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher("ContentDescription contains visible label 'Simple chars'") { node ->
                    val descriptions = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    descriptions?.any { it.contains("Simple chars") } == true
                },
            )
    }

    @Test
    fun recipientInput_exposesAccessibilityLabelAndProgrammaticErrorSemantics() {
        val errorMessage = "Invalid recipient (abc). Enter a phone number or select a contact suggestion."
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            recipients = "abc",
                            recipientQuery = "abc",
                            recipientValidationError = errorMessage,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.RECIPIENTS_INPUT)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher("Recipient input has 'To' label in ContentDescription") { node ->
                    val descriptions = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
                    descriptions?.any { it.contains("To") } == true
                },
            ).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Error, errorMessage),
            )
    }

    @Test
    fun multiRecipientToggle_switchesBetweenGroupMmsAndMassSmsAndDispatchesIndividualSms() {
        val smsGateway = RecordingSmsGateway()
        val mmsCoordinator = RecordingMmsCoordinator()
        val vm =
            buildViewModel(
                smsGateway = smsGateway,
                mmsCoordinator = mmsCoordinator,
                carrierGroupMmsEnabled = true,
            )

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = vm::onRecipientsChanged,
                    onRecipientQueryChanged = vm::onRecipientQueryChanged,
                    onCommitRecipientQuery = vm::onCommitRecipientQuery,
                    onRemoveRecipientChip = vm::onRemoveRecipientChip,
                    onBodyChanged = vm::onBodyChanged,
                    onSendClick = vm::onSendClicked,
                    onBackClick = {},
                    onSelectMultiRecipientSendMode = vm::setMultiRecipientSendMode,
                )
            }
        }

        vm.applyDraft("+919820100101, +919820100102", "Team update")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.MULTI_RECIPIENT_MODE_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.GROUP_MMS_MODE_CHIP).assertIsSelected()
        composeRule.onNodeWithText("Send MMS").assertIsDisplayed()
        assertTrue(vm.uiState.value.isMmsMode)

        composeRule.onNodeWithTag(ComposeTestTags.MASS_SMS_MODE_CHIP).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.MASS_SMS_MODE_CHIP).assertIsSelected()
        composeRule.onNodeWithText("Send SMS").assertIsDisplayed()
        assertFalse(vm.uiState.value.isMmsMode)
        assertTrue(vm.uiState.value.isMassSmsMode)

        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            smsGateway.sentAddresses.size == 2
        }
        assertEquals(listOf("+919820100101", "+919820100102"), smsGateway.sentAddresses)
        assertTrue(mmsCoordinator.sentRequests.isEmpty())
    }

    @Test
    fun carrierDisablingGroupMms_fallsBackToMassSmsAndDisablesGroupMmsChip() {
        val smsGateway = RecordingSmsGateway()
        val mmsCoordinator = RecordingMmsCoordinator()
        val vm =
            buildViewModel(
                smsGateway = smsGateway,
                mmsCoordinator = mmsCoordinator,
                carrierGroupMmsEnabled = false,
            )

        composeRule.setContent {
            val state by vm.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onRecipientsChanged = vm::onRecipientsChanged,
                    onBodyChanged = vm::onBodyChanged,
                    onSendClick = vm::onSendClicked,
                    onBackClick = {},
                    onSelectMultiRecipientSendMode = vm::setMultiRecipientSendMode,
                )
            }
        }

        vm.applyDraft("+919820100101, +919820100102", "Carrier fallback")
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            !vm.uiState.value.isCarrierGroupMmsEnabled
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.GROUP_MMS_MODE_CHIP).assertIsNotEnabled()
        composeRule.onNodeWithTag(ComposeTestTags.MASS_SMS_MODE_CHIP).assertIsSelected()
        composeRule.onNodeWithTag(ComposeTestTags.GROUP_MMS_CARRIER_DISABLED_NOTE).assertIsDisplayed()
        composeRule.onNodeWithText("Send SMS").assertIsDisplayed()

        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            smsGateway.sentAddresses.size == 2
        }
        assertEquals(listOf("+919820100101", "+919820100102"), smsGateway.sentAddresses)
        assertTrue(mmsCoordinator.sentRequests.isEmpty())
    }

    @Test
    fun sendButton_longPressOpensScheduleSendAndExposesAccessibleLongClickAction() {
        var scheduleCalls = 0
        var sendCalls = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = true,
                            recipients = "+919820100101",
                            body = "Schedule via long press",
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = { sendCalls++ },
                    onScheduleClick = { scheduleCalls++ },
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
            .assert(
                SemanticsMatcher("Send button exposes OnLongClick labeled 'Schedule send'") { node ->
                    val action = node.config.getOrElseNullable(SemanticsActions.OnLongClick) { null }
                    action?.label == "Schedule send"
                },
            ).performTouchInput { longClick() }

        composeRule.waitForIdle()
        assertEquals(1, scheduleCalls)
        assertEquals(0, sendCalls)
    }

    @Test
    fun sendButton_exposesLongClickForAttachmentsAndOmitsWhenSchedulingUnavailable() {
        val stateHolder =
            mutableStateOf(
                ComposeUiState(
                    isSmsRoleHeld = true,
                    recipients = "+919820100101",
                    body = "Has attachment",
                    pendingAttachments =
                        listOf(
                            DraftMmsAttachment(
                                uri = "content://media/external/images/media/1",
                                displayName = "photo.jpg",
                                contentType = "image/jpeg",
                                sizeBytes = 1024L,
                            ),
                        ),
                ),
            )
        var scheduleCalls = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = stateHolder.value,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onScheduleClick = { scheduleCalls++ },
                    onBackClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
            .assert(
                SemanticsMatcher("Send button exposes OnLongClick labeled 'Schedule send' with attachments") { node ->
                    val action = node.config.getOrElseNullable(SemanticsActions.OnLongClick) { null }
                    action?.label == "Schedule send"
                },
            ).performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, scheduleCalls)

        stateHolder.value = stateHolder.value.copy(isSending = true)
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_BUTTON)
            .assert(
                SemanticsMatcher("Send button has no OnLongClick when scheduling is unavailable") { node ->
                    node.config.getOrElseNullable(SemanticsActions.OnLongClick) { null } == null
                },
            )
    }

    @Test
    fun scheduleSheet_supportsDateAndTimePickersAndValidatesCustomTimestamp() {
        val pickedEpochs = mutableListOf<Long>()
        val initialCustom =
            LocalDate
                .of(2027, 5, 10)
                .atTime(LocalTime.of(14, 30))
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = true,
                            recipients = "+919820100101",
                            body = "Custom schedule test",
                            showScheduleSheet = true,
                            selectedPreset = SchedulePresetOption.CUSTOM,
                            customScheduledEpochMillis = initialCustom,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onSetCustomScheduleEpochMillis = { pickedEpochs += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_PICK_DATE_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_DATE_PICKER_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_DATE_PICKER_CONFIRM).performClick()
        composeRule.waitForIdle()
        assertEquals(1, pickedEpochs.size)

        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_PICK_TIME_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_TIME_PICKER_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.CUSTOM_TIME_PICKER_CONFIRM).performClick()
        composeRule.waitForIdle()
        assertEquals(2, pickedEpochs.size)

        // Verify ViewModel validates past vs future timestamps when set via pickers
        val vm = buildViewModel()
        val now = 1_800_000_000_000L
        vm.onSetCustomScheduleEpochMillis(epochMillis = now - 60_000L, nowEpochMillis = now)
        assertNotNull(vm.uiState.value.scheduleValidationErrorText)

        vm.onSetCustomScheduleEpochMillis(epochMillis = now + 3_600_000L, nowEpochMillis = now)
        assertNull(vm.uiState.value.scheduleValidationErrorText)
        assertEquals(SchedulePresetOption.CUSTOM, vm.uiState.value.selectedPreset)
        assertEquals(now + 3_600_000L, vm.uiState.value.customScheduledEpochMillis)
    }

    @Test
    fun composeSchedulePickerMath_preservesLocalTimeWhenCombiningUtcPickedDate() {
        val zone = ZoneId.of("America/Los_Angeles")
        val baseEpoch =
            LocalDate
                .of(2027, 6, 1)
                .atTime(LocalTime.of(9, 45))
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        val pickedUtcMidnight =
            LocalDate
                .of(2027, 6, 15)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()

        val combinedDate =
            ScheduleSendTimeCalculator.combinePickedDateUtcMillisWithTime(
                pickedUtcDateMillis = pickedUtcMidnight,
                baseEpochMillis = baseEpoch,
                zoneId = zone,
            )
        val combinedZdt = Instant.ofEpochMilli(combinedDate).atZone(zone)
        assertEquals(LocalDate.of(2027, 6, 15), combinedZdt.toLocalDate())
        assertEquals(LocalTime.of(9, 45), combinedZdt.toLocalTime())

        val combinedTime =
            ScheduleSendTimeCalculator.combineDateWithPickedTime(
                baseEpochMillis = combinedDate,
                hour = 18,
                minute = 15,
                zoneId = zone,
            )
        val finalZdt = Instant.ofEpochMilli(combinedTime).atZone(zone)
        assertEquals(LocalDate.of(2027, 6, 15), finalZdt.toLocalDate())
        assertEquals(LocalTime.of(18, 15), finalZdt.toLocalTime())
    }

    private fun buildViewModel(
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        contactsResolver: ContactsResolver = ToggleableContactsResolver(granted = true, byPhone = emptyMap()),
        smsGateway: RecordingSmsGateway = RecordingSmsGateway(),
        mmsCoordinator: MmsTransportCoordinator? = null,
        carrierGroupMmsEnabled: Boolean = true,
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.sms.role")

                override fun createAppInfoSettingsIntent(): Intent = Intent()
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
        val custodyHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = smsGateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter =
                    object : BackgroundInboxSorter {
                        override val sortingState: StateFlow<InboxSortingState> =
                            MutableStateFlow(InboxSortingState.UpToDate(0))

                        override fun syncAuthorizationState() = Unit

                        override fun startInitialSortIfAuthorized() = Unit

                        override fun refreshInboxIfAuthorized() = Unit
                    },
            )
        val carrierResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        groupMmsEnabled = carrierGroupMmsEnabled,
                    )
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            mmsTransportCoordinator = mmsCoordinator,
            mmsCarrierConfigResolver = carrierResolver,
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
            inboxThreadSummaryDao = inboxThreadSummaryDao,
        )
    }

    private fun sampleThread(
        id: Long,
        senderAddress: String,
        timestampMs: Long,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread_$id",
            threadId = id,
            latestMessageRowId = id,
            latestMessageIsMms = false,
            senderAddress = senderAddress,
            snippet = "Hello",
            timestampEpochMs = timestampMs,
            latestMessageIsRead = true,
            subId = -1,
            mmsDownloadState = "DOWNLOADED",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = timestampMs,
        )

    private class CountingInboxThreadSummaryDao(
        private val items: List<InboxThreadSummaryEntity>,
    ) : InboxThreadSummaryDao {
        val getAllCalls = AtomicInteger(0)

        override suspend fun getAll(): List<InboxThreadSummaryEntity> {
            getAllCalls.incrementAndGet()
            return items
        }

        override suspend fun countAll(): Int = items.size

        override suspend fun upsertAll(summaries: List<InboxThreadSummaryEntity>) = Unit

        override suspend fun updateUnreadCount(
            threadKey: String,
            unreadCount: Int,
            updatedAtEpochMs: Long,
        ) = Unit

        override suspend fun clearAll() = Unit
    }

    private class ToggleableContactsResolver(
        var granted: Boolean,
        private val byPhone: Map<String, ContactSummary>,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = granted

        override fun lookupByPhoneNumber(address: String): ContactSummary? = if (granted) byPhone[address] else null

        override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary> =
            if (granted) addresses.mapNotNull { phone -> byPhone[phone]?.let { phone to it } }.toMap() else emptyMap()

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

        override fun clearCache() = Unit
    }

    private class RecordingSmsGateway : SmsTransportGateway {
        val sentAddresses = mutableListOf<String>()
        val sentBodies = mutableListOf<String>()

        override fun sendTextSms(
            subId: Int,
            destinationAddress: String,
            body: String,
            sentIntent: PendingIntent?,
        ) {
            sentAddresses += destinationAddress
            sentBodies += body
        }

        override fun downloadMultimediaMessage(
            subId: Int,
            contentLocation: String,
            destinationContentUri: Uri,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class RecordingMmsCoordinator : MmsTransportCoordinator {
        val sentRequests = mutableListOf<OutboundMmsRequest>()
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            sentRequests += request
            return MmsSubmissionResult.InFlight(
                transferId = "tx-1",
                mmsId = 1L,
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
}
