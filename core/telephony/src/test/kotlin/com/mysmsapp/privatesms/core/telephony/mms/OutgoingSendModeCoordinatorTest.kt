package com.mysmsapp.privatesms.core.telephony.mms

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.telephony.SmsManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageWithParts
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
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
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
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
import org.junit.Assert.assertNotNull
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
            val preferencesFlow = coordinator.observePreferences()

            val initial = coordinator.resolveSnapshot(subscriptionId = 11, preferences = preferencesFlow.first())
            assertEquals(LongSmsToMmsConversionMode.CarrierDefault, initial.preferences.longSmsToMmsMode)
            assertEquals(OutgoingMultiRecipientSendMode.GROUP_MMS, initial.effectiveDefaultMultiRecipientSendMode)
            assertTrue(initial.evaluateLongSms("a".repeat(200)).shouldConvertToMms)

            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CUSTOM_THRESHOLD", 10L)
            dao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD, "3", 11L)
            dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "MASS_SMS", 12L)

            val updatedPreferences =
                preferencesFlow.first { it.defaultMultiRecipientSendMode == OutgoingMultiRecipientSendMode.MASS_SMS }
            val updated = coordinator.resolveSnapshot(subscriptionId = 11, preferences = updatedPreferences)
            assertEquals(LongSmsToMmsConversionMode.CustomSegmentThreshold(3), updated.preferences.longSmsToMmsMode)
            assertFalse(updated.evaluateLongSms("a".repeat(200)).shouldConvertToMms)
            val threeSegDecision = updated.evaluateLongSms("a".repeat(360))
            assertTrue(threeSegDecision.shouldConvertToMms)
            assertEquals(LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD, threeSegDecision.reason)

            dao.upsertValue(OutgoingSendModeContract.KEY_MULTI_RECIPIENT_SEND_MODE, "GROUP_MMS", 13L)
            val groupPreferences =
                preferencesFlow.first { it.defaultMultiRecipientSendMode == OutgoingMultiRecipientSendMode.GROUP_MMS }
            val sim2Snapshot = coordinator.resolveSnapshot(subscriptionId = 22, preferences = groupPreferences)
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

    @Test
    fun convertedMultiPartScheduledSms_promotesAtomicallyBeforeMmsSendAndRetriesOverMmsAfterFailure() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val mmsRetries = mutableListOf<Long>()
            val smsSends = mutableListOf<String>()
            var snapshotBeforeSend: ScheduledMessageWithParts? = null
            lateinit var scheduleUuid: String
            val dispatcher =
                createDispatcher(
                    sendModeCoordinator = createThresholdSendModeCoordinator(threshold = 2),
                    mmsSubmissions = mmsSubmissions,
                    smsSends = smsSends,
                    options =
                        DispatcherTestOptions(
                            mmsRetries = mmsRetries,
                            onBeforeMmsSend = {
                                snapshotBeforeSend = runBlocking { ledgerDao.getWithParts(scheduleUuid) }
                            },
                        ),
                )

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Long scheduled message segment text. ".repeat(12)
            val scheduled = scheduleLongSms(dispatcher, body = longBody, dueEpochMillis = due, nowEpochMillis = now)
            scheduleUuid = scheduled.message.scheduleUuid
            assertFalse(scheduled.message.isMms)
            assertTrue("Expected multi-part SMS schedule", scheduled.orderedParts.size > 1)

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due))
            val preSend = snapshotBeforeSend!!
            assertTrue("Row must be promoted to is_mms = true before MMS submission", preSend.message.isMms)
            assertEquals(ScheduledMessageState.SENDING.name, preSend.message.state)
            assertSingleCanonicalPart(preSend.orderedParts, longBody.length, ScheduledMessagePartState.DISPATCHED_TO_RADIO)
            assertEquals(listOf(longBody), mmsSubmissions.map { it.textBody })
            assertTrue(smsSends.isEmpty())

            val providerMmsId = ledgerDao.getWithParts(scheduleUuid)!!.message.providerMmsId!!
            val failedOutcome =
                dispatcher.onMmsTransferOutcome(providerMmsId, succeeded = false, nowEpochMillis = due + 5_000L)
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION, failedOutcome)
            val afterFailure = ledgerDao.getWithParts(scheduleUuid)!!
            assertTrue(afterFailure.message.isMms)
            assertSingleCanonicalPart(afterFailure.orderedParts, longBody.length, ScheduledMessagePartState.FAILED)

            assertEquals(1, dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = due + 10_000L))
            assertEquals(listOf(providerMmsId), mmsRetries)
            assertTrue("Retry must not enter SMS transport", smsSends.isEmpty())

            val sentOutcome =
                dispatcher.onMmsTransferOutcome(providerMmsId, succeeded = true, nowEpochMillis = due + 15_000L)
            assertEquals(ScheduledMessageState.SENT, sentOutcome)
            val afterSuccess = ledgerDao.getWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, afterSuccess.message.state)
            assertSingleCanonicalPart(afterSuccess.orderedParts, longBody.length, ScheduledMessagePartState.SENT)
        }

    private suspend fun scheduleLongSms(
        dispatcher: ScheduledSmsRadioDispatcher,
        body: String,
        dueEpochMillis: Long,
        nowEpochMillis: Long,
        recurrenceRule: String? = null,
    ): ScheduledMessageWithParts =
        dispatcher.scheduleMessage(
            conversationId = 201L,
            recipientAddress = "+15550002222",
            recipientDisplayName = "Jordan",
            bodyText = body,
            subId = 1,
            scheduledForEpochMillis = dueEpochMillis,
            nowEpochMillis = nowEpochMillis,
            recurrenceRule = recurrenceRule,
        )

    @Test
    fun convertedMultiPartScheduledSms_reschedulesCleanlyAsMmsAfterFailureAndDispatchesOverMms() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            val dispatcher = createDispatcher(createThresholdSendModeCoordinator(threshold = 2), mmsSubmissions, smsSends)

            val now = 1_750_000_000_000L
            val firstDue = now + 60_000L
            val scheduled =
                dispatcher.scheduleMessage(
                    conversationId = 202L,
                    recipientAddress = "+15550003333",
                    recipientDisplayName = "Casey",
                    bodyText = "Initial long scheduled body content. ".repeat(10),
                    subId = 1,
                    scheduledForEpochMillis = firstDue,
                    nowEpochMillis = now,
                )
            val scheduleUuid = scheduled.message.scheduleUuid
            assertTrue(scheduled.orderedParts.size > 1)

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = firstDue))
            val firstMmsId = ledgerDao.getWithParts(scheduleUuid)!!.message.providerMmsId!!
            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION,
                dispatcher.onMmsTransferOutcome(firstMmsId, succeeded = false, nowEpochMillis = firstDue + 2_000L),
            )

            val rescheduledDue = firstDue + 300_000L
            val updatedBody = "Rescheduled long body content after failure. ".repeat(10)
            assertNotNull(
                dispatcher.updateScheduledMessage(
                    scheduleUuid = scheduleUuid,
                    scheduledForEpochMillis = rescheduledDue,
                    bodyText = updatedBody,
                    nowEpochMillis = firstDue + 10_000L,
                ),
            )
            val persisted = ledgerDao.getWithParts(scheduleUuid)!!
            assertTrue(persisted.message.isMms)
            assertEquals(ScheduledMessageState.SCHEDULED.name, persisted.message.state)
            assertEquals(updatedBody, persisted.message.bodyText)
            assertSingleCanonicalPart(persisted.orderedParts, updatedBody.length, ScheduledMessagePartState.QUEUED)

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = rescheduledDue))
            assertEquals(2, mmsSubmissions.size)
            assertEquals(updatedBody, mmsSubmissions.last().textBody)
            assertTrue(smsSends.isEmpty())

            val secondMmsId = ledgerDao.getWithParts(scheduleUuid)!!.message.providerMmsId!!
            assertEquals(
                ScheduledMessageState.SENT,
                dispatcher.onMmsTransferOutcome(secondMmsId, succeeded = true, nowEpochMillis = rescheduledDue + 2_000L),
            )
            val finalRow = ledgerDao.getWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, finalRow.message.state)
            assertSingleCanonicalPart(finalRow.orderedParts, updatedBody.length, ScheduledMessagePartState.SENT)
        }

    @Test
    fun convertedRecurringMultiPartScheduledSms_enqueuesCoherentMmsNextOccurrence() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val dispatcher = createDispatcher(createThresholdSendModeCoordinator(threshold = 2), mutableListOf(), mutableListOf())

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Weekly long status update text for team. ".repeat(10)
            val scheduled =
                dispatcher.scheduleMessage(
                    conversationId = 203L,
                    recipientAddress = "+15550004444",
                    recipientDisplayName = "Taylor",
                    bodyText = longBody,
                    subId = 1,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                )
            val originalUuid = scheduled.message.scheduleUuid
            assertTrue(scheduled.orderedParts.size > 1)

            assertTrue(dispatcher.dispatchDueMessage(originalUuid, nowEpochMillis = due))
            val mmsId = ledgerDao.getWithParts(originalUuid)!!.message.providerMmsId!!
            assertEquals(
                ScheduledMessageState.SENT,
                dispatcher.onMmsTransferOutcome(mmsId, succeeded = true, nowEpochMillis = due + 3_000L),
            )

            val allRows = ledgerDao.getAllWithParts()
            assertEquals(2, allRows.size)
            val nextOccurrence = allRows.single { it.message.scheduleUuid != originalUuid }
            assertTrue(nextOccurrence.message.isMms)
            assertEquals(ScheduledMessageState.SCHEDULED.name, nextOccurrence.message.state)
            assertEquals(longBody, nextOccurrence.message.bodyText)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, nextOccurrence.message.recurrenceRule)
            assertSingleCanonicalPart(nextOccurrence.orderedParts, longBody.length, ScheduledMessagePartState.QUEUED)
        }

    @Test
    fun onMmsTransferOutcome_healsLegacyMultiPartInFlightRowOnFailure() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val dispatcher = createDispatcher(createThresholdSendModeCoordinator(threshold = 2), mutableListOf(), mutableListOf())
            val now = 1_750_000_000_000L
            val longBody = "Legacy pre-fix multi-part body segment text. ".repeat(10)
            val failingLegacyUuid = UUID.randomUUID().toString()
            insertLegacyInFlightMultiPartRow(
                scheduleUuid = failingLegacyUuid,
                body = longBody,
                providerMmsId = 777L,
                dueEpochMillis = now,
                recurrenceRule = null,
            )

            assertEquals(
                ScheduledMessageState.NEEDS_ATTENTION,
                dispatcher.onMmsTransferOutcome(mmsId = 777L, succeeded = false, nowEpochMillis = now + 1_000L),
            )
            val healedFailed = ledgerDao.getWithParts(failingLegacyUuid)!!
            assertEquals(3, healedFailed.orderedParts.size)
            assertTrue(healedFailed.orderedParts.all { it.state == ScheduledMessagePartState.FAILED.name })
            assertTrue(
                healedFailed.orderedParts.none { it.state == ScheduledMessagePartState.DISPATCHED_TO_RADIO.name },
            )
        }

    @Test
    fun onMmsTransferOutcome_splitsLegacyNonMmsRecurringOccurrencePartsOnSuccess() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val dispatcher = createDispatcher(createThresholdSendModeCoordinator(threshold = 2), mutableListOf(), mutableListOf())
            val now = 1_750_000_000_000L
            val longBody = "Legacy pre-fix multi-part body segment text. ".repeat(10)
            val recurringLegacyUuid = UUID.randomUUID().toString()
            insertLegacyInFlightMultiPartRow(
                scheduleUuid = recurringLegacyUuid,
                body = longBody,
                providerMmsId = 778L,
                dueEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
            )

            assertEquals(
                ScheduledMessageState.SENT,
                dispatcher.onMmsTransferOutcome(mmsId = 778L, succeeded = true, nowEpochMillis = now + 2_000L),
            )
            val completedLegacy = ledgerDao.getWithParts(recurringLegacyUuid)!!
            assertTrue(completedLegacy.orderedParts.all { it.state == ScheduledMessagePartState.SENT.name })
            val nextLegacyOccurrence = ledgerDao.getAllWithParts().single { it.message.scheduleUuid != recurringLegacyUuid }
            assertFalse(nextLegacyOccurrence.message.isMms)
            assertTrue(
                "Legacy isMms=false recurrence must split into multiple SMS parts instead of 1 unsplit part",
                nextLegacyOccurrence.orderedParts.size > 1,
            )
            assertTrue(nextLegacyOccurrence.orderedParts.all { it.state == ScheduledMessagePartState.QUEUED.name })
        }

    @Test
    fun retryFailedParts_convertsLongSmsToMmsAfterInactiveSimPreDispatchFailure() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            var activeSims: List<ActiveSimSlot> = emptyList()
            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> = activeSims

                    override fun getDefaultSmsSubscriptionId(): Int = 1
                }
            val dispatcher =
                createDispatcher(
                    sendModeCoordinator = createThresholdSendModeCoordinator(threshold = 2),
                    mmsSubmissions = mmsSubmissions,
                    smsSends = smsSends,
                    options = DispatcherTestOptions(activeSimProvider = simProvider),
                )

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Inactive SIM pre-dispatch scheduled message text. ".repeat(10)
            val scheduleUuid = scheduleLongSms(dispatcher, longBody, due, now).message.scheduleUuid

            assertFalse(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due))
            assertPreDispatchFailed(ledgerDao.getWithParts(scheduleUuid)!!, mmsSubmissions, smsSends)

            activeSims =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Carrier",
                        displayName = "SIM 1",
                        isDefaultSms = true,
                    ),
                )
            assertEquals(1, dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = due + 10_000L))
            assertConvertedToMmsRetry(ledgerDao.getWithParts(scheduleUuid)!!, longBody, mmsSubmissions, smsSends)
        }

    @Test
    fun retryFailedParts_convertsLongSmsToMmsAfterMissingSmsRolePreDispatchFailure() =
        runBlocking {
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            var roleHeld = false
            val dispatcher =
                createDispatcher(
                    sendModeCoordinator = createThresholdSendModeCoordinator(threshold = 2),
                    mmsSubmissions = mmsSubmissions,
                    smsSends = smsSends,
                    options = DispatcherTestOptions(smsRoleHeld = { roleHeld }),
                )

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Missing SMS role pre-dispatch scheduled message text. ".repeat(10)
            val scheduleUuid = scheduleLongSms(dispatcher, longBody, due, now).message.scheduleUuid

            assertFalse(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due))
            assertPreDispatchFailed(ledgerDao.getWithParts(scheduleUuid)!!, mmsSubmissions, smsSends)

            roleHeld = true
            assertEquals(1, dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = due + 10_000L))
            assertConvertedToMmsRetry(ledgerDao.getWithParts(scheduleUuid)!!, longBody, mmsSubmissions, smsSends)
        }

    @Test
    fun retryFailedParts_keepsSmsRetryAfterPostRadioAllPartsFailure() =
        runBlocking {
            val metadataDao = database.appMetadataDao()
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            val dispatcher =
                createDispatcher(
                    sendModeCoordinator = createThresholdSendModeCoordinator(threshold = 2),
                    mmsSubmissions = mmsSubmissions,
                    smsSends = smsSends,
                )

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Post-radio failed scheduled message text content. ".repeat(10)
            metadataDao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 1L)
            val scheduled = scheduleLongSms(dispatcher, body = longBody, dueEpochMillis = due, nowEpochMillis = now)
            val scheduleUuid = scheduled.message.scheduleUuid
            val partCount = scheduled.orderedParts.size
            assertTrue(partCount > 1)

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due))
            assertEquals(1, smsSends.size)
            scheduled.orderedParts.forEach { part ->
                dispatcher.onSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = part.partIndex,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    nowEpochMillis = due + 1_000L,
                )
            }

            metadataDao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CARRIER_DEFAULT", 2L)
            assertEquals(partCount, dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = due + 10_000L))
            assertTrue("Post-radio failure must not convert to MMS on retry", mmsSubmissions.isEmpty())
            assertEquals(2, smsSends.size)
            val afterRetry = ledgerDao.getWithParts(scheduleUuid)!!
            assertFalse(afterRetry.message.isMms)
            assertEquals(partCount, afterRetry.orderedParts.size)
        }

    @Test
    fun retryFailedParts_keepsSmsRetryAfterPartialMultipartFailure() =
        runBlocking {
            val metadataDao = database.appMetadataDao()
            val ledgerDao = database.scheduledMessageLedgerDao()
            val mmsSubmissions = mutableListOf<OutboundMmsRequest>()
            val smsSends = mutableListOf<String>()
            val dispatcher =
                createDispatcher(
                    sendModeCoordinator = createThresholdSendModeCoordinator(threshold = 2),
                    mmsSubmissions = mmsSubmissions,
                    smsSends = smsSends,
                )

            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val longBody = "Partially sent multipart scheduled message content. ".repeat(10)
            metadataDao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "ALWAYS_SMS", 1L)
            val scheduled = scheduleLongSms(dispatcher, body = longBody, dueEpochMillis = due, nowEpochMillis = now)
            val scheduleUuid = scheduled.message.scheduleUuid
            assertTrue(scheduled.orderedParts.size > 1)

            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due))
            dispatcher.onSegmentRadioResult(
                scheduleUuid = scheduleUuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = due + 1_000L,
            )
            scheduled.orderedParts.drop(1).forEach { part ->
                dispatcher.onSegmentRadioResult(
                    scheduleUuid = scheduleUuid,
                    partIndex = part.partIndex,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE,
                    nowEpochMillis = due + 1_500L,
                )
            }

            metadataDao.upsertValue(OutgoingSendModeContract.KEY_LONG_SMS_TO_MMS_MODE, "CARRIER_DEFAULT", 2L)
            val failedCount = scheduled.orderedParts.size - 1
            assertEquals(failedCount, dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = due + 10_000L))
            assertTrue("Partial failure must stay on SMS retry path", mmsSubmissions.isEmpty())
            assertEquals(1 + failedCount, smsSends.size)
            val afterRetry = ledgerDao.getWithParts(scheduleUuid)!!
            assertFalse(afterRetry.message.isMms)
            assertEquals(ScheduledMessagePartState.SENT.name, afterRetry.orderedParts.first().state)
        }

    private fun createThresholdSendModeCoordinator(threshold: Int): OutgoingSendModeCoordinator {
        val resolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(subscriptionId = subscriptionId, smsToMmsTextThreshold = threshold)
            }
        return OutgoingSendModeCoordinator(database.appMetadataDao(), resolver, context)
    }

    private suspend fun insertLegacyInFlightMultiPartRow(
        scheduleUuid: String,
        body: String,
        providerMmsId: Long,
        dueEpochMillis: Long,
        recurrenceRule: String?,
    ) = database.insertLegacyInFlightMultiPartRowForTest(
        scheduleUuid = scheduleUuid,
        body = body,
        providerMmsId = providerMmsId,
        dueEpochMillis = dueEpochMillis,
        recurrenceRule = recurrenceRule,
    )

    private suspend fun insertDueScheduledSms(
        id: String,
        body: String,
    ) = database.insertDueScheduledSmsForTest(id = id, body = body)

    private fun createDispatcher(
        sendModeCoordinator: OutgoingSendModeCoordinator,
        mmsSubmissions: MutableList<OutboundMmsRequest>,
        smsSends: MutableList<String>,
        options: DispatcherTestOptions = DispatcherTestOptions(),
    ): ScheduledSmsRadioDispatcher =
        buildTestDispatcher(
            context = context,
            database = database,
            sendModeCoordinator = sendModeCoordinator,
            transports = DispatcherTestTransports(mmsSubmissions = mmsSubmissions, smsSends = smsSends),
            options = options,
        )
}

private fun assertPreDispatchFailed(
    failedBeforeRetry: ScheduledMessageWithParts,
    mmsSubmissions: List<OutboundMmsRequest>,
    smsSends: List<String>,
) {
    assertFalse(failedBeforeRetry.message.isMms)
    assertEquals(ScheduledMessageState.FAILED.name, failedBeforeRetry.message.state)
    assertEquals(0, failedBeforeRetry.message.attemptCount)
    assertTrue(failedBeforeRetry.orderedParts.all { it.state == ScheduledMessagePartState.FAILED.name })
    assertTrue(failedBeforeRetry.orderedParts.all { it.attemptCount == 0 && it.dispatchedAtEpochMillis == null })
    assertTrue(mmsSubmissions.isEmpty())
    assertTrue(smsSends.isEmpty())
}

private fun assertConvertedToMmsRetry(
    afterRetry: ScheduledMessageWithParts,
    expectedBody: String,
    mmsSubmissions: List<OutboundMmsRequest>,
    smsSends: List<String>,
) {
    assertEquals(listOf(expectedBody), mmsSubmissions.map { it.textBody })
    assertTrue("Converted retry must not dispatch over SMS", smsSends.isEmpty())
    assertTrue(afterRetry.message.isMms)
    assertEquals(ScheduledMessageState.SENDING.name, afterRetry.message.state)
    assertSingleCanonicalPart(afterRetry.orderedParts, expectedBody.length, ScheduledMessagePartState.DISPATCHED_TO_RADIO)
}

private suspend fun PrivateSmsDatabase.insertLegacyInFlightMultiPartRowForTest(
    scheduleUuid: String,
    body: String,
    providerMmsId: Long,
    dueEpochMillis: Long,
    recurrenceRule: String?,
) {
    val partLength = body.length / 3
    val parts =
        (0 until 3).map { index ->
            val start = index * partLength
            val end = if (index == 2) body.length else (index + 1) * partLength
            ScheduledMessagePartEntity(
                scheduleUuid = scheduleUuid,
                partIndex = index,
                totalParts = 3,
                charStartOffset = start,
                charEndOffset = end,
                state = ScheduledMessagePartState.DISPATCHED_TO_RADIO.name,
                requestCode = scheduleUuid.hashCode() + index,
                attemptCount = 1,
                dispatchedAtEpochMillis = dueEpochMillis,
                createdAtEpochMillis = dueEpochMillis - 10_000L,
                updatedAtEpochMillis = dueEpochMillis,
            )
        }
    scheduledMessageLedgerDao().insertScheduledMessageWithParts(
        message =
            ScheduledMessageEntity(
                scheduleUuid = scheduleUuid,
                conversationId = 204L,
                recipientAddress = "+15550005555",
                recipientDisplayName = "Morgan",
                bodyText = body,
                subId = 1,
                scheduledForEpochMillis = dueEpochMillis,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SENDING.name,
                attemptCount = 1,
                createdAtEpochMillis = dueEpochMillis - 10_000L,
                updatedAtEpochMillis = dueEpochMillis,
                recurrenceRule = recurrenceRule,
                isMms = false,
                mmsTransferId = "legacy-tx-$providerMmsId",
                providerMmsId = providerMmsId,
            ),
        parts = parts,
    )
}

private suspend fun PrivateSmsDatabase.insertDueScheduledSmsForTest(
    id: String,
    body: String,
) {
    val now = System.currentTimeMillis()
    scheduledMessageLedgerDao().insertScheduledMessageWithParts(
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

private data class DispatcherTestTransports(
    val mmsSubmissions: MutableList<OutboundMmsRequest>,
    val smsSends: MutableList<String>,
)

private data class DispatcherTestOptions(
    val smsRoleHeld: () -> Boolean = { true },
    val activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    val mmsRetries: MutableList<Long> = mutableListOf(),
    val onBeforeMmsSend: ((OutboundMmsRequest) -> Unit)? = null,
)

private fun assertSingleCanonicalPart(
    parts: List<ScheduledMessagePartEntity>,
    expectedLength: Int,
    expectedState: ScheduledMessagePartState,
) {
    assertEquals(1, parts.size)
    val part = parts.single()
    assertEquals(0, part.partIndex)
    assertEquals(1, part.totalParts)
    assertEquals(0, part.charStartOffset)
    assertEquals(expectedLength, part.charEndOffset)
    assertEquals(expectedState.name, part.state)
}

private fun buildTestDispatcher(
    context: Context,
    database: PrivateSmsDatabase,
    sendModeCoordinator: OutgoingSendModeCoordinator,
    transports: DispatcherTestTransports,
    options: DispatcherTestOptions,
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
            smsRadioTransport = fakeSmsTransport(transports.smsSends),
            providerStore = TelephonySmsProviderStore(context, fakeInboxSorter()),
            smsRoleController = fakeRoleController(context, options.smsRoleHeld),
            coordinatorProvider = Provider { scheduleCoordinator },
            ioDispatcher = Dispatchers.Unconfined,
            activeSimProvider = options.activeSimProvider,
            mmsTransportCoordinatorProvider =
                Provider {
                    fakeMmsTransport(
                        mmsSubmissions = transports.mmsSubmissions,
                        mmsRetries = options.mmsRetries,
                        onBeforeMmsSend = options.onBeforeMmsSend,
                    )
                },
            outgoingSendModeCoordinator = sendModeCoordinator,
        )
    return dispatcher
}

private fun fakeRoleController(
    context: Context,
    isHeld: () -> Boolean = { true },
): SmsRoleController =
    object : SmsRoleController {
        override val packageName: String = context.packageName
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = isHeld()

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

private fun fakeMmsTransport(
    mmsSubmissions: MutableList<OutboundMmsRequest>,
    mmsRetries: MutableList<Long> = mutableListOf(),
    onBeforeMmsSend: ((OutboundMmsRequest) -> Unit)? = null,
): MmsTransportCoordinator =
    object : MmsTransportCoordinator {
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            onBeforeMmsSend?.invoke(request)
            mmsSubmissions += request
            val assignedMmsId = 98L + mmsSubmissions.size
            return MmsSubmissionResult.InFlight(
                transferId = "tx-${mmsSubmissions.size}",
                mmsId = assignedMmsId,
                stagedContentUri = Uri.parse("content://mms/staged/$assignedMmsId"),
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
        ): MmsSubmissionResult {
            mmsRetries += mmsId
            return MmsSubmissionResult.InFlight(
                transferId = "retry-tx-${mmsRetries.size}",
                mmsId = mmsId,
                stagedContentUri = Uri.parse("content://mms/staged/$mmsId"),
                slotId = "slot-1",
            )
        }

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit
    }
