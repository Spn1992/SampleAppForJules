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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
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

    private fun createViewModel(
        activeSimProvider: ActiveSimProvider,
        appMetadataDao: AppMetadataDao,
        mmsCoordinator: MmsTransportCoordinator? = null,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
    ): ComposeViewModel {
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
                context = ApplicationProvider.getApplicationContext(),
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
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            activeSimProvider = activeSimProvider,
            mmsTransportCoordinator = mmsCoordinator,
            mmsAttachmentUriLoader = attachmentLoader,
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = appMetadataDao,
            ioDispatcher = Dispatchers.Unconfined,
        )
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
