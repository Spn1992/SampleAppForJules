package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsDecision
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OutgoingSendModeComposeTest {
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
    fun composeViewModel_reactsLiveToLongSmsAndMultiRecipientPreferences() =
        runBlocking {
            val db = createTestDb()
            try {
                val dao = db.appMetadataDao()
                dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "MASS_SMS", 1L)
                val vm = createViewModel(appMetadataDao = dao)
                vm.onBodyChanged("a".repeat(200))
                waitUntil { vm.uiState.value.multiRecipientSendMode == MultiRecipientSendMode.MASS_SMS }

                assertEquals(MultiRecipientSendMode.MASS_SMS, vm.uiState.value.multiRecipientSendMode)
                assertFalse(vm.uiState.value.isLongSmsAutoMms)

                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CUSTOM_THRESHOLD", 2L)
                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, "2", 3L)
                waitUntil {
                    vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode ==
                        LongSmsToMmsConversionMode.CustomSegmentThreshold(2)
                }
                assertTrue(vm.uiState.value.isLongSmsAutoMms)
                assertEquals(LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD, vm.uiState.value.longSmsConversionDecision.reason)

                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 4L)
                waitUntil { vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode == LongSmsToMmsConversionMode.AlwaysSms }
                assertFalse(vm.uiState.value.isLongSmsAutoMms)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeViewModel_preservesManualMultiRecipientOverrideOverBackgroundUpdates() =
        runBlocking {
            val db = createTestDb()
            try {
                val dao = db.appMetadataDao()
                val vm = createViewModel(appMetadataDao = dao)
                vm.onRecipientsChanged("+15550001111, +15550002222")
                vm.setMultiRecipientSendMode(MultiRecipientSendMode.MASS_SMS)
                assertEquals(MultiRecipientSendMode.MASS_SMS, vm.uiState.value.multiRecipientSendMode)

                dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "GROUP_MMS", 10L)
                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 11L)
                waitUntil { vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode == LongSmsToMmsConversionMode.AlwaysSms }
                assertEquals(MultiRecipientSendMode.MASS_SMS, vm.uiState.value.multiRecipientSendMode)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeViewModel_enforcesHardMmsRequirementsRegardlessOfAlwaysSmsOrMassSms() =
        runBlocking {
            val db = createTestDb()
            try {
                val dao = db.appMetadataDao()
                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 1L)
                dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "MASS_SMS", 2L)
                val mmsRequests = mutableListOf<OutboundMmsRequest>()
                val vm = createViewModel(appMetadataDao = dao, onSendMms = { mmsRequests += it })
                waitUntil { vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode == LongSmsToMmsConversionMode.AlwaysSms }

                vm.onRecipientsChanged("+15550001111")
                vm.onSubjectChanged("Boarding Pass")
                vm.onBodyChanged("a".repeat(200))
                vm.onSendClicked()
                waitUntil { mmsRequests.size == 1 }
                assertEquals(1, mmsRequests.size)
                assertEquals("Boarding Pass", mmsRequests.single().subject)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeViewModel_switchesSimAndReEvaluatesCarrierThresholdsAndGroupMms() =
        runBlocking {
            val db = createTestDb()
            try {
                val vm = createViewModel(appMetadataDao = db.appMetadataDao())
                vm.onRecipientsChanged("+15550001111, +15550002222")
                vm.onBodyChanged("a".repeat(360))
                assertTrue(vm.uiState.value.isCarrierGroupMmsEnabled)
                assertFalse(vm.uiState.value.isLongSmsAutoMms)

                vm.onSendSimSelected(2)
                waitUntil { !vm.uiState.value.isCarrierGroupMmsEnabled }
                assertFalse(vm.uiState.value.isCarrierGroupMmsEnabled)
                assertEquals(MultiRecipientSendMode.MASS_SMS, vm.uiState.value.multiRecipientSendMode)
                assertTrue(vm.uiState.value.longSmsConversionDecision.shouldConvertToMms)
                assertEquals(LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD, vm.uiState.value.longSmsConversionDecision.reason)

                vm.onRecipientsChanged("+15550001111")
                assertTrue(vm.uiState.value.isLongSmsAutoMms)
            } finally {
                db.close()
            }
        }

    @Test
    fun composeLongSmsAutoMmsRow_rendersReasonSpecificCopyAndOverrideChip() {
        var overrideClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeLongSmsAutoMmsRow(
                    decision =
                        LongSmsToMmsDecision(
                            shouldConvertToMms = true,
                            reason = LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD,
                            metrics = SmsSegmentCounter.calculate("a".repeat(360)),
                            effectiveSegmentThreshold = 2,
                        ),
                    onSendAsSmsClick = { overrideClicks += 1 },
                )
            }
        }
        composeRule.onNodeWithText("Long message will send as MMS (custom 2-message limit).", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.FORCE_SMS_OVERRIDE_CHIP).performClick()
        assertEquals(1, overrideClicks)
    }

    private fun createTestDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for coordinator preference update", predicate())
    }

    private fun createViewModel(
        appMetadataDao: AppMetadataDao,
        onSendMms: (OutboundMmsRequest) -> Unit = {},
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    when (subscriptionId) {
                        2 -> MmsCarrierConfig(subscriptionId = 2, smsToMmsTextThreshold = 2, groupMmsEnabled = false)
                        else -> MmsCarrierConfig(subscriptionId = subscriptionId, smsToMmsTextThreshold = 4, groupMmsEnabled = true)
                    }
            }
        val coordinator = OutgoingSendModeCoordinator(appMetadataDao, carrierConfigResolver, context)
        val smsGateway =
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
            }
        val notifications =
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
                override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = fakeRoleController(context),
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, smsGateway, notifications, sorter),
            activeSimProvider = fakeDualSimProvider(),
            mmsTransportCoordinator = fakeMmsTransport(onSendMms),
            mmsAttachmentUriLoader = fakeAttachmentLoader(),
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = appMetadataDao,
            outgoingSendModeCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun fakeRoleController(context: Context): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun fakeDualSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(1, 0, "Airtel", "SIM 1", true),
                    ActiveSimSlot(2, 1, "Jio", "SIM 2", false),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 1
        }

    private fun fakeAttachmentLoader(): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment = DraftMmsAttachment(uri.toString(), "image/jpeg", "img.jpg", 1024L)

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "img.jpg")
        }

    private fun fakeMmsTransport(onSendMms: (OutboundMmsRequest) -> Unit): MmsTransportCoordinator =
        object : MmsTransportCoordinator {
            override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

            override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                onSendMms(request)
                return MmsSubmissionResult.InFlight("tx-1", 101L, Uri.parse("content://mms/staged/1"), "slot-1")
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
