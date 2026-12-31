package com.mysmsapp.privatesms.core.telephony.schedule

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
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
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
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1309ScheduledMmsGuardsTest {
    private lateinit var harness: WaveN1309TelephonyHarness

    @Before
    fun setUp() {
        harness = createWaveN1309TelephonyHarness()
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun scheduleMmsRejectsEmptyPayloadAndUnreadablePhotoOnlySourceWithoutDbWriteOrAlarm() =
        runTest {
            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val dao = harness.database.scheduledMessageLedgerDao()
            val missingAttachment = missingAttachmentEntity(now)

            try {
                harness.dispatcher.scheduleMmsMessage(
                    conversationId = 201L,
                    recipientAddresses = listOf("+15550001234"),
                    recipientDisplayName = "Photo Only",
                    bodyText = "   ",
                    mmsSubject = "   ",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    sourceStagedAttachments = listOf(missingAttachment),
                )
                fail("Expected ScheduledMmsAttachmentStagingException for unreadable photo-only source")
            } catch (_: ScheduledMmsAttachmentStagingException) {
                // Expected
            }

            try {
                harness.dispatcher.scheduleMmsMessage(
                    conversationId = 201L,
                    recipientAddresses = listOf("+15550001234"),
                    recipientDisplayName = "Empty MMS",
                    bodyText = "",
                    mmsSubject = null,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )
                fail("Expected IllegalArgumentException for completely empty MMS payload")
            } catch (_: IllegalArgumentException) {
                // Expected
            }

            assertTrue("No rows should be persisted on rejected MMS schedules", dao.getAllWithParts().isEmpty())
            assertTrue("No Direct Boot triggers should be armed", harness.directBootIndexStore.readEntries().isEmpty())

            val subjectFallback =
                harness.dispatcher.scheduleMmsMessage(
                    conversationId = 201L,
                    recipientAddresses = listOf("+15550001234"),
                    recipientDisplayName = "Subject Fallback",
                    bodyText = "",
                    mmsSubject = "Invoice attached",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    sourceStagedAttachments = listOf(missingAttachment),
                )
            assertEquals("Invoice attached", subjectFallback.message.mmsSubject)
            assertEquals(0, subjectFallback.message.attachmentCount)
            assertEquals(1, dao.getAllWithParts().size)
        }

    @Test
    fun scheduleMessageAndMmsClearExpiredRecurrenceEndDateAndAllowNextOccurrence() =
        runTest {
            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val expiredEnd = due - 1_000L
            val futureEnd = due + 7L * 24L * 60L * 60L * 1_000L

            val smsExpired =
                harness.dispatcher.scheduleMessage(
                    conversationId = 301L,
                    recipientAddress = "+15550003331",
                    recipientDisplayName = "SMS Expired End",
                    bodyText = "Daily ping",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    recurrenceEndEpochMillis = expiredEnd,
                )
            assertNull("Expired recurrenceEndEpochMillis must be cleared on SMS", smsExpired.message.recurrenceEndEpochMillis)

            val smsFuture =
                harness.dispatcher.scheduleMessage(
                    conversationId = 302L,
                    recipientAddress = "+15550003332",
                    recipientDisplayName = "SMS Future End",
                    bodyText = "Daily ping future",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    recurrenceEndEpochMillis = futureEnd,
                )
            assertEquals(futureEnd, smsFuture.message.recurrenceEndEpochMillis)

            val mmsExpired =
                harness.dispatcher.scheduleMmsMessage(
                    conversationId = 303L,
                    recipientAddresses = listOf("+15550003333"),
                    recipientDisplayName = "MMS Expired End",
                    bodyText = "Recurring MMS",
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
                    recurrenceEndEpochMillis = due,
                )
            assertNull("Non-future recurrenceEndEpochMillis must be cleared on MMS", mmsExpired.message.recurrenceEndEpochMillis)

            assertTrue(harness.dispatcher.dispatchDueMessage(mmsExpired.message.scheduleUuid, nowEpochMillis = due))
            val inFlight = harness.database.scheduledMessageLedgerDao().getWithParts(mmsExpired.message.scheduleUuid)!!
            harness.dispatcher.onMmsTransferOutcome(
                mmsId = inFlight.message.providerMmsId!!,
                succeeded = true,
                nowEpochMillis = due + 1_000L,
            )
            val allForConversation =
                harness.database
                    .scheduledMessageLedgerDao()
                    .getAllWithParts()
                    .filter { it.message.conversationId == 303L }
            assertEquals(2, allForConversation.size)
            assertTrue(allForConversation.any { it.message.state == ScheduledMessageState.SCHEDULED.name })
        }
}

private class WaveN1309TelephonyHarness(
    val database: PrivateSmsDatabase,
    val directBootIndexStore: DirectBootTriggerIndexStore,
    val dispatcher: ScheduledSmsRadioDispatcher,
    private val dbFile: File,
    private val filesRoot: File,
) {
    fun close() {
        database.close()
        dbFile.delete()
        filesRoot.deleteRecursively()
    }
}

private fun createWaveN1309TelephonyHarness(): WaveN1309TelephonyHarness {
    val context: Context = ApplicationProvider.getApplicationContext<Application>()
    context
        .createDeviceProtectedStorageContext()
        .noBackupFilesDir
        .listFiles()
        ?.forEach { it.deleteRecursively() }
    val filesRoot = File(context.filesDir, "wave_n1309_test_${UUID.randomUUID()}").apply { mkdirs() }
    val dbFile = File(context.cacheDir, "wave_n1309_mms_${UUID.randomUUID()}.db").apply { delete() }
    val database =
        Room
            .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .allowMainThreadQueries()
            .build()
    val directBootIndexStore = waveN1309DirectBootStore(context)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)

    val attachmentStore =
        ScheduledMmsAttachmentStore(
            TinkStreamingAttachmentCrypto(filesRoot, WaveN1309PassThroughMasterKeyWrapper()),
        )
    val dispatcher = createWaveN1309Dispatcher(context, database, directBootIndexStore, attachmentStore)
    return WaveN1309TelephonyHarness(database, directBootIndexStore, dispatcher, dbFile, filesRoot)
}

private fun waveN1309DirectBootStore(context: Context): DirectBootTriggerIndexStore {
    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    return DirectBootTriggerIndexStore(
        context = context,
        wrappingKeyProvider =
            object : DirectBootWrappingKeyProvider {
                override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
            },
    )
}

private fun createWaveN1309Dispatcher(
    context: Context,
    database: PrivateSmsDatabase,
    directBootIndexStore: DirectBootTriggerIndexStore,
    attachmentStore: ScheduledMmsAttachmentStore,
): ScheduledSmsRadioDispatcher {
    val fakeMmsTransport = WaveN1309RecordingMmsTransport()
    val exactAlarmCapability = waveN1309ExactAlarmCapability()
    val notificationHelper = ScheduleNotificationHelper(context)
    lateinit var coordinator: DirectBootScheduleCoordinator
    lateinit var dispatcher: ScheduledSmsRadioDispatcher
    dispatcher =
        ScheduledSmsRadioDispatcher(
            context = context,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport = waveN1309SmsRadioTransport(),
            providerStore = TelephonySmsProviderStore(context, waveN1309InboxSorter()),
            smsRoleController = waveN1309SmsRoleController(context),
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
            fallbackWorkScheduler = waveN1309FallbackWorkScheduler(),
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { dispatcher },
            ioDispatcher = Dispatchers.Unconfined,
        )
    return dispatcher
}

private fun waveN1309FallbackWorkScheduler(): FallbackWorkScheduler =
    object : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }

private fun missingAttachmentEntity(now: Long): ScheduledMessageAttachmentEntity =
    ScheduledMessageAttachmentEntity(
        attachmentUuid = "missing-att-1",
        scheduleUuid = "source-photo-only-uuid",
        sortOrder = 0,
        contentType = "image/jpeg",
        displayName = "gone.jpg",
        relativeFilePath = "scheduled_mms_attachments/missing_photo_only.tink",
        plaintextSha256 = "abc",
        ciphertextSha256 = "def",
        plaintextByteSize = 512L,
        associatedData = "privatesms:scheduled-mms:source-photo-only-uuid:missing-att-1",
        createdAtEpochMillis = now - 10_000L,
    )

private fun waveN1309ExactAlarmCapability(): ExactAlarmCapability =
    object : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = true

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

private fun waveN1309SmsRoleController(context: Context): SmsRoleController =
    object : SmsRoleController {
        override val packageName: String = context.packageName
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

private fun waveN1309InboxSorter(): BackgroundInboxSorter =
    object : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

private fun waveN1309SmsRadioTransport(): SmsRadioTransport =
    object : SmsRadioTransport {
        override fun sendSinglePart(
            subId: Int?,
            recipientAddress: String,
            text: String,
            sentIntent: PendingIntent,
        ) = Unit

        override fun sendMultipart(
            subId: Int?,
            recipientAddress: String,
            parts: List<String>,
            sentIntents: List<PendingIntent>,
        ) = Unit
    }

private class WaveN1309PassThroughMasterKeyWrapper : MasterKeyWrapper {
    override fun wrap(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray = plaintext.copyOf()

    override fun unwrap(
        ciphertext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray = ciphertext.copyOf()
}

private class WaveN1309RecordingMmsTransport : MmsTransportCoordinator {
    private val nextMmsId = AtomicLong(500L)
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
        )
}
