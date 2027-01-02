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
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LongMethod")
class ScheduledSmsRadioDispatcherPendingCancelSuppressionTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var fakeMmsTransport: RecordingMmsTransport
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        filesRoot = File(context.filesDir, "pending_cancel_test_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "pending_cancel_test_${System.nanoTime()}.db").apply { delete() }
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
                keyWrapper = PassThroughMasterKeyWrapper(),
            )
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)
        fakeMmsTransport = RecordingMmsTransport()

        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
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

        dispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = NoOpSmsRadioTransport(),
                providerStore = TelephonySmsProviderStore(context, inboxSorter),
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
                notificationHelper = ScheduleNotificationHelper(context),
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
    fun suppressAndRestorePendingCancel_blocksDispatchAndPreservesStagedMmsAttachments() =
        runTest {
            val now = 1_800_000_000_000L
            val dueAt = now + 60_000L
            val scheduleUuid = "11111111-2222-4333-8444-555555555501"
            val attachmentBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)

            val bundle =
                dispatcher.scheduleMmsMessage(
                    scheduleUuid = scheduleUuid,
                    conversationId = 55L,
                    recipientAddresses = listOf("+15550105555"),
                    recipientDisplayName = "Maya",
                    bodyText = "Photo attached",
                    mmsSubject = "Trip",
                    attachments =
                        listOf(
                            DraftMmsAttachment(
                                uri = "content://test/photo.jpg",
                                contentType = "image/jpeg",
                                displayName = "photo.jpg",
                                sizeBytes = attachmentBytes.size.toLong(),
                            ),
                        ),
                    attachmentUriLoader =
                        object : MmsAttachmentUriLoader {
                            override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

                            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                                MmsAttachmentInput(
                                    contentType = "image/jpeg",
                                    filename = "photo.jpg",
                                    bytes = attachmentBytes,
                                )
                        },
                    subId = 1,
                    simLabel = "SIM 1",
                    scheduledForEpochMillis = dueAt,
                    nowEpochMillis = now,
                )

            val ciphertextFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            assertNotNull(directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == scheduleUuid })
            assertTrue("Staged MMS ciphertext file must exist", ciphertextFile.exists())

            // Suppress during undo grace window
            dispatcher.suppressTriggerForPendingCancel(scheduleUuid = scheduleUuid, nowEpochMillis = now + 1_000L)

            assertNull(
                "Trigger must be removed from Direct Boot index during pending cancel grace window",
                directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == scheduleUuid },
            )
            assertNotNull(
                "DB row must remain intact during pending cancel grace window",
                database.scheduledMessageLedgerDao().getWithParts(scheduleUuid),
            )
            assertTrue(
                "Encrypted staged MMS attachment must remain intact during pending cancel grace window",
                ciphertextFile.exists(),
            )

            // Alarm firing while suppressed must NOT dispatch
            val suppressedDispatched =
                dispatcher.dispatchDueMessage(
                    scheduleUuid = scheduleUuid,
                    nowEpochMillis = dueAt,
                )
            assertEquals(false, suppressedDispatched)
            assertEquals(0, fakeMmsTransport.submissions.size)
            assertEquals(
                ScheduledMessageState.SCHEDULED.name,
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(scheduleUuid)
                    ?.message
                    ?.state,
            )

            // Undo: restore trigger and verify dispatch works with staged attachment intact
            dispatcher.restoreTriggerFromPendingCancel(scheduleUuid = scheduleUuid, nowEpochMillis = now + 2_000L)
            assertNotNull(
                "Trigger must be re-armed after restoring from pending cancel",
                directBootIndexStore.readEntries().firstOrNull { it.scheduleUuid == scheduleUuid },
            )
            assertTrue(ciphertextFile.exists())

            val dispatched =
                dispatcher.dispatchDueMessage(
                    scheduleUuid = scheduleUuid,
                    nowEpochMillis = dueAt,
                )
            assertTrue("Expected dispatch to succeed after pending cancel restoration", dispatched)
            assertEquals(1, fakeMmsTransport.submissions.size)
            assertTrue(
                fakeMmsTransport.submissions
                    .first()
                    .attachments
                    .isNotEmpty(),
            )
        }

    private class PassThroughMasterKeyWrapper : MasterKeyWrapper {
        override fun wrap(
            plaintextKey: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = plaintextKey.copyOf()

        override fun unwrap(
            wrappedBlob: ByteArray,
            associatedData: ByteArray,
        ): ByteArray = wrappedBlob.copyOf()
    }

    private class NoOpSmsRadioTransport : SmsRadioTransport {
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

    private class RecordingMmsTransport : MmsTransportCoordinator {
        private val nextMmsId = AtomicLong(500L)
        val submissions = mutableListOf<OutboundMmsRequest>()
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            submissions += request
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
}
