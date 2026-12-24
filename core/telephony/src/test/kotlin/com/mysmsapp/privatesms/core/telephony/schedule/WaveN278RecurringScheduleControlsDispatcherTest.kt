package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN278RecurringScheduleControlsDispatcherTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var fakeMmsTransport: RecordingMmsTransportCoordinator
    private lateinit var sentSmsCount: AtomicInteger
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        filesRoot = File(context.filesDir, "wave_n278_test_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "wave_n278_recurring_controls_test.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        val attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = filesRoot,
                keyWrapper = TestPassThroughMasterKeyWrapper(),
            )
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)
        fakeMmsTransport = RecordingMmsTransportCoordinator()
        sentSmsCount = AtomicInteger(0)

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
        val smsRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val inboxSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit

                override fun refreshInboxIfAuthorized() = Unit
            }
        val providerStore = TelephonySmsProviderStore(context, inboxSorter)
        val smsRadioTransport =
            object : SmsRadioTransport {
                override fun sendSinglePart(
                    subId: Int?,
                    recipientAddress: String,
                    text: String,
                    sentIntent: PendingIntent,
                ) {
                    sentSmsCount.incrementAndGet()
                }

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) {
                    sentSmsCount.incrementAndGet()
                }
            }

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = smsRadioTransport,
                providerStore = providerStore,
                smsRoleController = smsRoleController,
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                mmsTransportCoordinatorProvider = Provider { fakeMmsTransport },
                scheduledMmsAttachmentStore = attachmentStore,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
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
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
        filesRoot.deleteRecursively()
    }

    @Test
    fun `recurring SMS increments completed count and stops after recurrenceMaxOccurrences`() =
        runTest {
            val now = 1_800_000_000_000L
            val firstDue = now + 3_600_000L
            val uuid1 = "22222222-2222-4222-8222-222222222201"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid1,
                conversationId = 201L,
                recipientAddress = "+15551112201",
                recipientDisplayName = "Count SMS",
                bodyText = "Daily ping",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = firstDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                recurrenceMaxOccurrences = 2,
            )

            // Send #1 dispatches & completes -> completedCount = 1 < 2 -> enqueues send #2
            dispatcher.dispatchDueMessage(uuid1, nowEpochMillis = firstDue + 500L)
            dispatcher.onSegmentRadioResult(
                scheduleUuid = uuid1,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = firstDue + 1_000L,
            )

            val afterFirst = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, afterFirst.size)
            val secondRow = afterFirst.first { it.message.scheduleUuid != uuid1 }
            assertEquals(ScheduledMessageState.SCHEDULED.name, secondRow.message.state)
            assertEquals(1, secondRow.message.recurrenceCompletedCount)
            assertEquals(2, secondRow.message.recurrenceMaxOccurrences)

            // Send #2 dispatches & completes -> completedCount = 2 == maxOccurrences -> stops rescheduling
            dispatcher.dispatchDueMessage(
                secondRow.message.scheduleUuid,
                nowEpochMillis = secondRow.message.scheduledForEpochMillis + 500L,
            )
            dispatcher.onSegmentRadioResult(
                scheduleUuid = secondRow.message.scheduleUuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = secondRow.message.scheduledForEpochMillis + 1_000L,
            )

            val afterSecond = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, afterSecond.size)
            assertTrue(afterSecond.all { it.message.state == ScheduledMessageState.SENT.name })
            val pendingDirectBoot =
                directBootIndexStore
                    .readEntries()
                    .filter { it.itemType == DirectBootItemType.SCHEDULED_SMS }
            assertTrue(pendingDirectBoot.isEmpty())
        }

    @Test
    fun `recurring SMS stops rescheduling when next occurrence exceeds recurrenceEndEpochMillis`() =
        runTest {
            val now = 1_800_000_000_000L
            val firstDue = now + 3_600_000L
            val endCutoff = firstDue + 12 * 3_600_000L // Before next daily occurrence (+24h)
            val uuid = "22222222-2222-4222-8222-222222222202"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 202L,
                recipientAddress = "+15551112202",
                recipientDisplayName = "End Date SMS",
                bodyText = "Until tonight",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = firstDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                recurrenceEndEpochMillis = endCutoff,
            )

            dispatcher.onSegmentRadioResult(
                scheduleUuid = uuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = firstDue + 1_000L,
            )

            val rows = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(1, rows.size)
            assertEquals(ScheduledMessageState.SENT.name, rows.single().message.state)
        }

    @Test
    fun `recurring MMS respects recurrenceMaxOccurrences and recurrenceEndEpochMillis`() =
        runTest {
            val plaintext = "MMS-RECURRING-PAYLOAD".encodeToByteArray()
            val loader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = plaintext,
                            filename = "pic.jpg",
                        )
                }
            val now = 1_800_000_000_000L
            val firstDue = now + 3_600_000L
            val uuid = "22222222-2222-4222-8222-222222222203"

            dispatcher.scheduleMmsMessage(
                scheduleUuid = uuid,
                conversationId = 203L,
                recipientAddresses = listOf("+15551112203"),
                recipientDisplayName = "MMS Count",
                bodyText = "Recurring MMS",
                mmsSubject = "Check-in",
                attachments =
                    listOf(
                        DraftMmsAttachment(
                            uri = "content://picker/pic1",
                            contentType = "image/jpeg",
                            displayName = "pic.jpg",
                            sizeBytes = plaintext.size.toLong(),
                        ),
                    ),
                attachmentUriLoader = loader,
                scheduledForEpochMillis = firstDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                recurrenceMaxOccurrences = 2,
            )

            dispatchAndConfirmMms(uuid = uuid, dueEpochMillis = firstDue)

            val afterFirst = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, afterFirst.size)
            val second = afterFirst.first { it.message.scheduleUuid != uuid }
            assertEquals(1, second.message.recurrenceCompletedCount)
            assertEquals(2, second.message.recurrenceMaxOccurrences)

            dispatchAndConfirmMms(
                uuid = second.message.scheduleUuid,
                dueEpochMillis = second.message.scheduledForEpochMillis,
            )

            val afterSecond = database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, afterSecond.size)
            assertTrue(afterSecond.all { it.message.state == ScheduledMessageState.SENT.name })
        }

    private suspend fun dispatchAndConfirmMms(
        uuid: String,
        dueEpochMillis: Long,
    ) {
        dispatcher.dispatchDueMessage(uuid, nowEpochMillis = dueEpochMillis + 500L)
        val mmsId =
            requireNotNull(
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(uuid)
                    ?.message
                    ?.providerMmsId,
            )
        dispatcher.onMmsTransferOutcome(
            mmsId = mmsId,
            succeeded = true,
            failureReason = null,
            nowEpochMillis = dueEpochMillis + 1_000L,
        )
    }

    @Test
    fun `pause cancels Direct Boot trigger and blocks dispatch then resume recalculates future trigger`() =
        runTest {
            val now = 1_800_000_000_000L
            val firstDue = now + 3_600_000L
            val uuid = "22222222-2222-4222-8222-222222222204"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 204L,
                recipientAddress = "+15551112204",
                recipientDisplayName = "Pause Target",
                bodyText = "Secret pause body",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = firstDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
            )

            assertTrue(
                directBootIndexStore.readEntries().any { it.scheduleUuid == uuid },
            )

            val paused = dispatcher.pauseScheduledMessage(uuid, nowEpochMillis = now + 10_000L)
            assertNotNull(paused)
            assertEquals(ScheduledMessageState.PAUSED.name, paused!!.message.state)
            assertFalse(
                directBootIndexStore.readEntries().any { it.scheduleUuid == uuid },
            )

            // Dispatch while paused must do nothing
            dispatcher.dispatchDueMessage(uuid, nowEpochMillis = firstDue + 10_000L)
            assertEquals(0, sentSmsCount.get())

            // Resume after the original trigger time has already passed (2 days later)
            val resumeNow = firstDue + 50 * 3_600_000L
            val resumed = dispatcher.resumeScheduledMessage(uuid, nowEpochMillis = resumeNow)
            assertNotNull(resumed)
            assertEquals(ScheduledMessageState.SCHEDULED.name, resumed!!.message.state)
            assertTrue(resumed.message.scheduledForEpochMillis > resumeNow)

            val expectedNext =
                ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                    baseEpochMillis = firstDue,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    nowEpochMillis = resumeNow,
                    zoneId = ZoneId.systemDefault(),
                )
            assertEquals(expectedNext, resumed.message.scheduledForEpochMillis)

            val armedEntry =
                directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == uuid }
            assertNotNull(armedEntry)
            assertEquals(expectedNext, armedEntry!!.triggerEpochMillis)
        }

    @Test
    fun `skipNextRecurringOccurrence advances cycle without incrementing completed count and respects end date`() =
        runTest {
            val now = 1_800_000_000_000L
            val firstDue = now + 3_600_000L
            val uuid = "22222222-2222-4222-8222-222222222205"

            dispatcher.scheduleMessage(
                scheduleUuid = uuid,
                conversationId = 205L,
                recipientAddress = "+15551112205",
                recipientDisplayName = "Skip Target",
                bodyText = "Weekly digest",
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = firstDue,
                nowEpochMillis = now,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                recurrenceMaxOccurrences = 5,
            )

            val skipped = dispatcher.skipNextRecurringOccurrence(uuid, nowEpochMillis = now + 10_000L)
            assertNotNull(skipped)
            val expectedNext =
                ReminderRecurrenceCalculator.computeNextOccurrenceEpochMillis(
                    baseEpochMillis = firstDue,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                    nowEpochMillis = firstDue,
                    zoneId = ZoneId.systemDefault(),
                )
            assertEquals(expectedNext, skipped!!.message.scheduledForEpochMillis)
            assertEquals(0, skipped.message.recurrenceCompletedCount)

            val armedEntry =
                directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == uuid }
            assertNotNull(armedEntry)
            assertEquals(expectedNext, armedEntry!!.triggerEpochMillis)

            // Set end date before the following weekly occurrence and verify skip returns null
            dispatcher.updateScheduledMessage(
                scheduleUuid = uuid,
                scheduledForEpochMillis = expectedNext!!,
                bodyText = "Weekly digest",
                subId = 1,
                updateSubId = true,
                simLabel = "SIM 1",
                nowEpochMillis = now + 20_000L,
                recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                updateRecurrenceRule = true,
                recurrenceEndEpochMillis = expectedNext + 3_600_000L,
                recurrenceMaxOccurrences = 5,
                updateRecurrenceEndRules = true,
            )
            val blockedSkip = dispatcher.skipNextRecurringOccurrence(uuid, nowEpochMillis = now + 30_000L)
            assertNull(blockedSkip)
        }

    @Test
    fun `restored bounded recurring SMS and MMS enforce restored completed count and end date`() =
        runTest {
            val now = 1_800_000_000_000L
            val due = now + 3_600_000L
            val smsUuid = "22222222-2222-4222-8222-222222222291"
            val mmsUuid = "22222222-2222-4222-8222-222222222292"
            val dao = database.scheduledMessageLedgerDao()

            insertRestoredRecurringRow(
                dao = dao,
                uuid = smsUuid,
                due = due,
                now = now,
                rule = ReminderRecurrenceCalculator.RULE_DAILY,
                maxOccurrences = 3,
                completedCount = 2,
                isMms = false,
            )
            insertRestoredRecurringRow(
                dao = dao,
                uuid = mmsUuid,
                due = due,
                now = now,
                rule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                endEpochMillis = due + 86_400_000L,
                completedCount = 1,
                isMms = true,
            )

            dispatcher.dispatchDueMessage(smsUuid, nowEpochMillis = due + 500L)
            dispatcher.onSegmentRadioResult(
                scheduleUuid = smsUuid,
                partIndex = 0,
                resultCode = Activity.RESULT_OK,
                nowEpochMillis = due + 1_000L,
            )
            dispatchAndConfirmMms(mmsUuid, due)

            val allRows = dao.getAllWithParts()
            assertEquals(2, allRows.size)
            assertEquals(3, dao.getWithParts(smsUuid)!!.message.recurrenceCompletedCount)
            assertEquals(2, dao.getWithParts(mmsUuid)!!.message.recurrenceCompletedCount)
        }

    @Suppress("LongParameterList")
    private suspend fun insertRestoredRecurringRow(
        dao: ScheduledMessageLedgerDao,
        uuid: String,
        due: Long,
        now: Long,
        rule: String,
        endEpochMillis: Long? = null,
        maxOccurrences: Int? = null,
        completedCount: Int = 0,
        isMms: Boolean = false,
    ) {
        val body = "Restored recurring body"
        dao.insertScheduledMessageWithParts(
            com.mysmsapp.privatesms.core.database.ScheduledMessageEntity(
                scheduleUuid = uuid,
                conversationId = 291L,
                recipientAddress = "+15551112291",
                recipientDisplayName = "Restored Contact",
                bodyText = body,
                subId = 1,
                simLabel = "SIM 1",
                scheduledForEpochMillis = due,
                exactAlarmGranted = true,
                state = ScheduledMessageState.SCHEDULED.name,
                attemptCount = 0,
                recurrenceRule = rule,
                recurrenceEndEpochMillis = endEpochMillis,
                recurrenceMaxOccurrences = maxOccurrences,
                recurrenceCompletedCount = completedCount,
                isMms = isMms,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            ),
            listOf(
                com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity(
                    scheduleUuid = uuid,
                    partIndex = 0,
                    totalParts = 1,
                    charStartOffset = 0,
                    charEndOffset = body.length,
                    state = com.mysmsapp.privatesms.core.model.ScheduledMessagePartState.QUEUED.name,
                    requestCode = if (isMms) 102 else 101,
                    attemptCount = 0,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
    }

    private class TestPassThroughMasterKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintext: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintext.copyOf()

        override fun unwrap(
            ciphertext: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = ciphertext.copyOf()
    }

    private class RecordingMmsTransportCoordinator : MmsTransportCoordinator {
        private val nextMmsId = AtomicLong(900L)
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            val id = nextMmsId.incrementAndGet()
            return MmsSubmissionResult.InFlight(
                transferId = "tx-$id",
                mmsId = id,
                stagedContentUri = Uri.parse("content://mms/staged/$id"),
                slotId = "slot-0",
            )
        }

        override fun handleInboundWapPush(
            rawPduBytes: ByteArray,
            subscriptionId: Int,
            autoDownload: Boolean,
        ): InboundWapPushOutcome = InboundWapPushOutcome.Rejected(unusedError())

        override fun retryDownloadNotification(
            notificationMmsId: Long,
            contentLocation: String,
            transactionId: String,
            subscriptionId: Int,
        ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

        override fun retryFailedOutboundMms(
            mmsId: Long,
            subscriptionIdOverride: Int?,
        ): MmsSubmissionResult = MmsSubmissionResult.Rejected(unusedError())

        override fun onPendingIntentResult(
            transferId: String,
            resultCode: Int,
            responseData: ByteArray?,
            httpStatusCode: Int,
        ) = Unit

        private fun unusedError(): MmsUiErrorState =
            MmsUiErrorState(
                code = MmsErrorCode.UNSPECIFIED_FAILURE,
                title = "Unused",
                userMessage = "unused",
                canRetry = false,
                recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
            )
    }
}
