package com.mysmsapp.privatesms.core.telephony.mms

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingMultiRecipientSendMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeContract
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModePreferences
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OutgoingSendModeCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        dbFile = File(context.cacheDir, "outgoing_send_mode_test_${UUID.randomUUID()}.db")
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun contract_preservesKeysStorageValuesAndNormalizationBounds() {
        assertEquals("long_sms_to_mms_mode", OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE)
        assertEquals("long_sms_to_mms_custom_threshold", OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD)
        assertEquals("multi_recipient_send_mode", OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE)
        assertEquals(
            OutgoingSendModeContract.LONG_SMS_MODE_CUSTOM_THRESHOLD,
            OutgoingSendModeContract.normalizeLongSmsToMmsModeStorageValue(" custom_threshold "),
        )
        assertEquals(
            OutgoingSendModeContract.LONG_SMS_MODE_ALWAYS_SMS,
            OutgoingSendModeContract.normalizeLongSmsToMmsModeStorageValue("ALWAYS_SMS"),
        )
        assertEquals(
            OutgoingSendModeContract.LONG_SMS_MODE_CARRIER_DEFAULT,
            OutgoingSendModeContract.normalizeLongSmsToMmsModeStorageValue("unknown"),
        )
        assertEquals(2, OutgoingSendModeContract.normalizeLongSmsToMmsCustomThreshold(0))
        assertEquals(10, OutgoingSendModeContract.normalizeLongSmsToMmsCustomThreshold(42))
        assertEquals(4, OutgoingSendModeContract.normalizeLongSmsToMmsCustomThreshold("not-a-number"))
        assertEquals(
            OutgoingMultiRecipientSendMode.MASS_SMS,
            OutgoingSendModeContract.resolveMultiRecipientSendMode("mass_sms"),
        )
        assertEquals(
            OutgoingMultiRecipientSendMode.GROUP_MMS,
            OutgoingSendModeContract.resolveMultiRecipientSendMode(null),
        )
    }

    @Test
    fun coordinator_observesLivePreferenceUpdatesAndSwitchesSimCarrierConfigs() =
        runBlocking {
            val dao = database.appMetadataDao()
            val resolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        when (subscriptionId) {
                            11 -> MmsCarrierConfig(subscriptionId = 11, smsToMmsTextThreshold = 2, groupMmsEnabled = true)
                            22 -> MmsCarrierConfig(subscriptionId = 22, smsToMmsTextThreshold = 5, groupMmsEnabled = false)
                            else -> MmsCarrierConfig(subscriptionId = subscriptionId)
                        }
                }
            val coordinator = OutgoingSendModeCoordinator(dao, resolver, context)
            val subIdFlow = MutableStateFlow(11)
            val snapshotFlow = coordinator.observeSendMode(subIdFlow)

            val initial = snapshotFlow.first()
            assertEquals(LongSmsToMmsConversionMode.CarrierDefault, initial.preferences.longSmsToMmsMode)
            assertEquals(OutgoingMultiRecipientSendMode.GROUP_MMS, initial.effectiveDefaultMultiRecipientSendMode)
            assertTrue(initial.evaluateLongSms("a".repeat(200)).shouldConvertToMms)

            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CUSTOM_THRESHOLD", 10L)
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, "3", 11L)
            dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "MASS_SMS", 12L)

            val updated = snapshotFlow.first { it.preferences.defaultMultiRecipientSendMode == OutgoingMultiRecipientSendMode.MASS_SMS }
            assertEquals(LongSmsToMmsConversionMode.CustomSegmentThreshold(3), updated.preferences.longSmsToMmsMode)
            assertFalse(updated.evaluateLongSms("a".repeat(200)).shouldConvertToMms)
            val threeSegDecision = updated.evaluateLongSms("a".repeat(360))
            assertTrue(threeSegDecision.shouldConvertToMms)
            assertEquals(LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD, threeSegDecision.reason)

            dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "GROUP_MMS", 13L)
            subIdFlow.value = 22
            val sim2Snapshot = snapshotFlow.first { it.subscriptionId == 22 }
            assertFalse(sim2Snapshot.isCarrierGroupMmsEnabled)
            assertEquals(OutgoingMultiRecipientSendMode.MASS_SMS, sim2Snapshot.effectiveDefaultMultiRecipientSendMode)
            assertEquals(5, sim2Snapshot.carrierConfig.smsToMmsTextThreshold)
        }

    @Test
    fun coordinator_failsSafelyWhenDatabaseFailsOrDirectBootIsLocked() =
        runBlocking {
            val failingDao =
                object : AppMetadataDao {
                    override suspend fun upsert(entity: AppMetadataEntity) = error("DB down")

                    override suspend fun getByKey(key: String): AppMetadataEntity? = error("DB down")

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = error("DB down")

                    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = flow { error("DB down") }

                    override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = flow { error("DB down") }

                    override suspend fun deleteByKey(key: String) = error("DB down")
                }
            val noGroupResolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        MmsCarrierConfig(subscriptionId = subscriptionId, groupMmsEnabled = false)
                }
            val failingCoordinator = OutgoingSendModeCoordinator(failingDao, noGroupResolver, context)
            val dbFallback = failingCoordinator.resolveSnapshot(subscriptionId = 1)
            assertEquals(OutgoingSendModePreferences(), dbFallback.preferences)
            assertEquals(OutgoingMultiRecipientSendMode.MASS_SMS, dbFallback.effectiveDefaultMultiRecipientSendMode)
            assertEquals(OutgoingSendModePreferences(), failingCoordinator.observePreferences().first())

            val userManager = context.getSystemService(UserManager::class.java)
            Shadows.shadowOf(userManager).setUserUnlocked(false)
            try {
                val lockedCoordinator = OutgoingSendModeCoordinator(failingDao, noGroupResolver, context)
                assertEquals(OutgoingSendModePreferences(), lockedCoordinator.getPreferences())
                assertEquals(OutgoingSendModePreferences(), lockedCoordinator.observePreferences().first())
            } finally {
                Shadows.shadowOf(userManager).setUserUnlocked(true)
            }
        }

    @Test
    fun scheduledSmsRadioDispatcher_routesDueLongSmsThroughOutgoingSendModeCoordinator() =
        runBlocking {
            val dao = database.appMetadataDao()
            val resolver =
                object : MmsCarrierConfigResolver {
                    override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                        MmsCarrierConfig(subscriptionId = subscriptionId, smsToMmsTextThreshold = 4)
                }
            val sendModeCoordinator = OutgoingSendModeCoordinator(dao, resolver, context)
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            val dispatcher = createDispatcher(sendModeCoordinator, mmsSubmissions, smsSends)
            val longBody = "a".repeat(200)

            val customId = UUID.randomUUID().toString()
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CUSTOM_THRESHOLD", 1L)
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, "2", 2L)
            insertDueScheduledSms(customId, longBody)
            dispatcher.dispatchDueMessage(customId)
            assertEquals(1, mmsSubmissions.size)
            assertEquals(0, smsSends.size)
            assertEquals(longBody, mmsSubmissions.single().textBody)

            val alwaysSmsId = UUID.randomUUID().toString()
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 3L)
            insertDueScheduledSms(alwaysSmsId, "b".repeat(700))
            dispatcher.dispatchDueMessage(alwaysSmsId)
            assertEquals(1, mmsSubmissions.size)
            assertEquals(1, smsSends.size)

            val carrierDefaultId = UUID.randomUUID().toString()
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CARRIER_DEFAULT", 4L)
            insertDueScheduledSms(carrierDefaultId, "c".repeat(700))
            dispatcher.dispatchDueMessage(carrierDefaultId)
            assertEquals(2, mmsSubmissions.size)
            assertEquals(1, smsSends.size)
        }

    private suspend fun insertDueScheduledSms(
        id: String,
        body: String,
    ) {
        val now = System.currentTimeMillis()
        database.scheduledMessageLedgerDao().insertScheduledMessageWithParts(
            message =
                ScheduledMessageEntity(
                    scheduleUuid = id,
                    conversationId = 101L,
                    recipientAddress = "+15550001111",
                    recipientDisplayName = "Alex",
                    bodyText = body,
                    subId = 1,
                    scheduledForEpochMillis = now - 5_000L,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SCHEDULED.name,
                    attemptCount = 0,
                    createdAtEpochMillis = now - 10_000L,
                    updatedAtEpochMillis = now - 10_000L,
                ),
            parts =
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = id,
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = body.length,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = id.hashCode(),
                        attemptCount = 0,
                        createdAtEpochMillis = now - 10_000L,
                        updatedAtEpochMillis = now - 10_000L,
                    ),
                ),
        )
    }

    private fun createDispatcher(
        sendModeCoordinator: OutgoingSendModeCoordinator,
        mmsSubmissions: MutableList<OutboundMmsRequest>,
        smsSends: MutableList<String>,
    ): ScheduledSmsRadioDispatcher {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val exactAlarm =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        lateinit var dispatcher: ScheduledSmsRadioDispatcher
        val scheduleCoordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { dispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarm,
                smsRadioTransport = fakeSmsTransport(smsSends),
                providerStore = TelephonySmsProviderStore(context, fakeInboxSorter()),
                smsRoleController = fakeRoleController(),
                coordinatorProvider = Provider { scheduleCoordinator },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { fakeMmsTransport(mmsSubmissions) },
                outgoingSendModeCoordinator = sendModeCoordinator,
            )
        return dispatcher
    }

    private fun fakeRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun fakeInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }

    private fun fakeSmsTransport(smsSends: MutableList<String>): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) {
                smsSends += text
            }

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) {
                smsSends += parts.joinToString(separator = "")
            }
        }

    private fun fakeMmsTransport(mmsSubmissions: MutableList<OutboundMmsRequest>): MmsTransportCoordinator =
        object : MmsTransportCoordinator {
            override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

            override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                mmsSubmissions += request
                return MmsSubmissionResult.InFlight(
                    transferId = "tx-${mmsSubmissions.size}",
                    mmsId = 99L,
                    stagedContentUri = Uri.parse("content://mms/staged/99"),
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
