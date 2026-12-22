package com.mysmsapp.privatesms.feature.inbox

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsDecision
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class OutgoingSendModeConversationTest {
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
    fun liveConversationViewModel_reactsLiveToLongSmsPreferenceUpdates() =
        runBlocking {
            val db = createTestDb()
            try {
                val dao = db.appMetadataDao()
                val mmsRequests = mutableListOf<OutboundMmsRequest>()
                val vm = createViewModel(db = db, onSendMms = { mmsRequests += it })
                vm.bindConversation(senderAddress = "+15550001111", threadId = 42L)

                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CUSTOM_THRESHOLD", 1L)
                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, "2", 2L)
                waitUntil {
                    vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode ==
                        LongSmsToMmsConversionMode.CustomSegmentThreshold(2)
                }

                vm.onReplyDraftChanged("a".repeat(200))
                vm.onSendReply()
                waitUntil { mmsRequests.size == 1 }
                assertEquals(1, mmsRequests.size)

                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 3L)
                waitUntil { vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode == LongSmsToMmsConversionMode.AlwaysSms }

                vm.onReplyDraftChanged("b".repeat(200))
                vm.onSendReply()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, mmsRequests.size)
            } finally {
                db.close()
            }
        }

    @Test
    fun liveConversationViewModel_switchesSimAndReEvaluatesCarrierThresholdsAndGroupMms() =
        runBlocking {
            val db = createTestDb()
            try {
                val vm = createViewModel(db = db)
                vm.bindConversation(senderAddress = "+15550001111", threadId = 42L)
                waitUntil { vm.uiState.value.outgoingSendMode.carrierConfig.smsToMmsTextThreshold == 4 }
                assertTrue(vm.uiState.value.outgoingSendMode.isCarrierGroupMmsEnabled)
                assertEquals(4, vm.uiState.value.outgoingSendMode.carrierConfig.smsToMmsTextThreshold)

                vm.onSelectSim(2)
                waitUntil { !vm.uiState.value.outgoingSendMode.isCarrierGroupMmsEnabled }
                assertFalse(vm.uiState.value.outgoingSendMode.isCarrierGroupMmsEnabled)
                assertEquals(2, vm.uiState.value.outgoingSendMode.carrierConfig.smsToMmsTextThreshold)
                val decision =
                    vm.uiState.value.outgoingSendMode
                        .evaluateLongSms("a".repeat(200))
                assertTrue(decision.shouldConvertToMms)
                assertEquals(LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD, decision.reason)
            } finally {
                db.close()
            }
        }

    @Test
    fun liveConversationViewModel_enforcesHardMmsRequirementsOverAlwaysSms() =
        runBlocking {
            val db = createTestDb()
            try {
                val dao = db.appMetadataDao()
                dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 1L)
                val mmsRequests = mutableListOf<OutboundMmsRequest>()
                val vm = createViewModel(db = db, onSendMms = { mmsRequests += it })
                vm.bindConversation(senderAddress = "+15550001111", threadId = 42L)
                waitUntil { vm.uiState.value.outgoingSendMode.preferences.longSmsToMmsMode == LongSmsToMmsConversionMode.AlwaysSms }

                vm.onReplySubjectChanged("Flight Update")
                vm.onReplyDraftChanged("a".repeat(200))
                vm.onSendReply()
                waitUntil { mmsRequests.size == 1 }
                assertEquals(1, mmsRequests.size)
                assertEquals("Flight Update", mmsRequests.single().subject)
            } finally {
                db.close()
            }
        }

    @Test
    fun conversationLongSmsAutoMmsRow_rendersReasonSpecificCopyAndOverrideChip() {
        var overrideClicks = 0
        composeRule.setContent {
            MySmsTheme {
                ConversationLongSmsAutoMmsRow(
                    decision =
                        LongSmsToMmsDecision(
                            shouldConvertToMms = true,
                            reason = LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD,
                            metrics = SmsSegmentCounter.calculate("a".repeat(460)),
                            effectiveTextLengthThreshold = 450,
                        ),
                    onSendAsSmsClick = { overrideClicks += 1 },
                )
            }
        }
        composeRule.onNodeWithText("Long message will send as MMS (carrier 450-character limit).", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_force_sms_chip").performClick()
        assertEquals(1, overrideClicks)
    }

    private fun createTestDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), PrivateSmsDatabase::class.java)
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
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
        db: PrivateSmsDatabase,
        onSendMms: (OutboundMmsRequest) -> Unit = {},
    ): LiveConversationViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    when (subscriptionId) {
                        2 -> MmsCarrierConfig(subscriptionId = 2, smsToMmsTextThreshold = 2, groupMmsEnabled = false)
                        else -> MmsCarrierConfig(subscriptionId = subscriptionId, smsToMmsTextThreshold = 4, groupMmsEnabled = true)
                    }
            }
        val sendModeCoordinator = OutgoingSendModeCoordinator(db.appMetadataDao(), carrierConfigResolver, context)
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
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            offlinePassbookRepository = OfflinePassbookRepository(db.passbookDao()),
            telephonyThreadRepository = fakeThreadRepo(),
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, smsGateway, notifications, sorter),
            smsRoleController = fakeRoleController(context),
            activeSimProvider = fakeDualSimProvider(),
            mmsTransportCoordinator = fakeMmsTransport(onSendMms),
            appMetadataDao = db.appMetadataDao(),
            outgoingSendModeCoordinator = sendModeCoordinator,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun fakeRoleController(context: Context): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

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

    private fun fakeMmsTransport(onSendMms: (OutboundMmsRequest) -> Unit): MmsTransportCoordinator =
        object : MmsTransportCoordinator {
            override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

            override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                onSendMms(request)
                return MmsSubmissionResult.InFlight("tx-2", 202L, Uri.parse("content://mms/staged/2"), "slot-2")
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

    private fun fakeThreadRepo(): TelephonyThreadRepository =
        object : TelephonyThreadRepository {
            override suspend fun loadMessagesForThread(
                threadId: Long,
                fallbackAddress: String?,
            ): List<ThreadSmsRecord> = emptyList()

            override suspend fun loadMessagesPageForThread(
                threadId: Long,
                fallbackAddress: String?,
                beforeTimestampEpochMs: Long?,
                pageSize: Int,
                beforeCursor: ThreadMessageCursor?,
            ): ThreadMessagePage = ThreadMessagePage(records = emptyList(), hasMoreOlder = false)

            override suspend fun loadThreadParticipants(threadId: Long): List<String> = emptyList()

            override suspend fun readThreadSignature(
                threadId: Long,
                fallbackAddress: String?,
            ): ThreadChangeSignature = ThreadChangeSignature(0, 0L, 0, 0L, 0, 0)

            override suspend fun resolveThreadId(address: String): Long = 42L

            override suspend fun markThreadAsRead(
                threadId: Long,
                fallbackAddress: String?,
            ): Int = 0

            override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
        }
}
