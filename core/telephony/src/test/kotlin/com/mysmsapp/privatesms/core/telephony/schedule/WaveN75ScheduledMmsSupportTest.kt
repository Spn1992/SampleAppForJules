package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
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
import com.mysmsapp.privatesms.core.security.listStoredCiphertextFiles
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN75ScheduledMmsSupportTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var filesRoot: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var attachmentCrypto: TinkStreamingAttachmentCrypto
    private lateinit var attachmentStore: ScheduledMmsAttachmentStore
    private lateinit var fakeMmsTransport: RecordingMmsTransportCoordinator
    private lateinit var smsRoleHeld: AtomicBoolean
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher
    private lateinit var coordinator: DirectBootScheduleCoordinator

    @Before
    @Suppress("LongMethod")
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        filesRoot = File(context.filesDir, "wave_n75_test_${UUID.randomUUID()}").apply { mkdirs() }
        dbFile = File(context.cacheDir, "wave_n75_scheduled_mms_test.db").apply { delete() }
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

        attachmentCrypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = filesRoot,
                keyWrapper = TestPassThroughMasterKeyWrapper(),
            )
        attachmentStore = ScheduledMmsAttachmentStore(attachmentCrypto)
        fakeMmsTransport = RecordingMmsTransportCoordinator()
        smsRoleHeld = AtomicBoolean(true)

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

                override fun isSmsRoleHeld(): Boolean = smsRoleHeld.get()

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
                ) = Unit

                override fun sendMultipart(
                    subId: Int?,
                    recipientAddress: String,
                    parts: List<String>,
                    sentIntents: List<PendingIntent>,
                ) = Unit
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
                ledgerDaoProvider =
                    Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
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
    @Suppress("LongMethod")
    fun scheduleMmsEncryptsAttachmentsInAppFilesDirAndDispatchesAfterSourceUriRevoked() =
        runTest {
            val plaintext = "PRIVATE-IMAGE-PAYLOAD-N75".encodeToByteArray()
            val uriRevoked = AtomicBoolean(false)
            val loader =
                fakeLoader { uri ->
                    if (uriRevoked.get() || uri.toString() != "content://picker/photo1") {
                        null
                    } else {
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = plaintext,
                            filename = "secret_alice_photo.jpg",
                        )
                    }
                }
            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val bundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 101L,
                    recipientAddresses = listOf("+15550001111", "+15550002222"),
                    recipientDisplayName = "Alice, Bob",
                    bodyText = "Group photo",
                    mmsSubject = "Weekend Trip",
                    attachments =
                        listOf(
                            DraftMmsAttachment(
                                uri = "content://picker/photo1",
                                contentType = "image/jpeg",
                                displayName = "secret_alice_photo.jpg",
                                sizeBytes = plaintext.size.toLong(),
                            ),
                        ),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )

            assertTrue(bundle.message.isMms)
            assertEquals("Weekend Trip", bundle.message.mmsSubject)
            assertEquals(1, bundle.message.attachmentCount)
            assertEquals(listOf("+15550001111", "+15550002222"), bundle.message.resolvedRecipients())
            assertEquals(1, bundle.orderedAttachments.size)

            val staged = bundle.orderedAttachments.single()
            assertTrue(
                staged.relativeFilePath.startsWith(
                    "${TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME}/",
                ),
            )
            // Filename must not contain PII or original display name.
            assertFalse(staged.relativeFilePath.contains("secret_alice_photo"))
            assertFalse(staged.relativeFilePath.contains("5550001111"))

            val ciphertextFile = File(filesRoot, staged.relativeFilePath)
            assertTrue(ciphertextFile.exists())
            val rawDiskBytes = ciphertextFile.readBytes()
            assertFalse(
                "Ciphertext on disk must not contain plaintext bytes",
                rawDiskBytes.decodeToString().contains("PRIVATE-IMAGE-PAYLOAD-N75"),
            )

            // Revoke original picker URI before due time.
            uriRevoked.set(true)

            val dispatched = dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due)
            assertTrue(dispatched)
            assertEquals(1, fakeMmsTransport.requests.size)

            val request = fakeMmsTransport.requests.single()
            assertEquals(listOf("+15550001111", "+15550002222"), request.recipients)
            assertEquals("Weekend Trip", request.subject)
            assertEquals("Group photo", request.textBody)
            assertEquals(1, request.attachments.size)
            assertArrayEquals(plaintext, request.attachments.single().bytes)

            // Row should be SENDING with providerMmsId correlated; duplicate dispatch is a no-op.
            val inFlight = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENDING.name, inFlight.message.state)
            assertNotNull(inFlight.message.providerMmsId)
            val duplicate = dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due + 1_000L)
            assertFalse(duplicate)
            assertEquals(1, fakeMmsTransport.requests.size)

            // Async lifecycle success transitions to SENT and deletes staged ciphertext file.
            val outcomeState =
                dispatcher.onMmsTransferOutcome(
                    mmsId = inFlight.message.providerMmsId!!,
                    succeeded = true,
                    nowEpochMillis = due + 2_000L,
                )
            assertEquals(ScheduledMessageState.SENT, outcomeState)
            val completed = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.SENT.name, completed.message.state)
            assertFalse("Staged ciphertext should be deleted after send completion", ciphertextFile.exists())
        }

    @Test
    fun scheduleMmsFailsStrictlyAndRollsBackPartialFilesWhenAttachmentUnreadable() =
        runTest {
            val loader =
                fakeLoader { uri ->
                    when (uri.toString()) {
                        "content://picker/good" ->
                            MmsAttachmentInput(
                                contentType = "image/png",
                                bytes = "ok".encodeToByteArray(),
                                filename = "good.png",
                            )
                        else -> null
                    }
                }
            val now = 1_750_000_000_000L
            try {
                dispatcher.scheduleMmsMessage(
                    conversationId = 102L,
                    recipientAddresses = listOf("+15550003333"),
                    recipientDisplayName = "Charlie",
                    bodyText = "",
                    attachments =
                        listOf(
                            DraftMmsAttachment("content://picker/good", "image/png", "good.png", 2L),
                            DraftMmsAttachment("content://picker/missing", "image/png", "missing.png", 10L),
                        ),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )
                fail("Expected ScheduledMmsAttachmentStagingException for unreadable attachment")
            } catch (_: ScheduledMmsAttachmentStagingException) {
                // Expected
            }

            val stagedFiles =
                listStoredCiphertextFiles(
                    appFilesDir = filesRoot,
                    subdirectory = TinkStreamingAttachmentCrypto.SCHEDULED_MMS_ATTACHMENTS_DIR_NAME,
                )
            assertTrue("No partial staged files should remain after strict failure", stagedFiles.isEmpty())
        }

    @Test
    fun failedMmsTransferMarksNeedsAttentionPreservesFilesAndRetriesWithoutRepicking() =
        runTest {
            val payload = "RETRY-MEDIA-BYTES".encodeToByteArray()
            val uriAvailable = AtomicBoolean(true)
            val loader =
                fakeLoader {
                    if (uriAvailable.get()) {
                        MmsAttachmentInput(contentType = "image/jpeg", bytes = payload, filename = "retry.jpg")
                    } else {
                        null
                    }
                }
            val now = 1_750_000_000_000L
            val due = now + 60_000L

            val bundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 103L,
                    recipientAddresses = listOf("+15550004444"),
                    recipientDisplayName = "Dana",
                    bodyText = "Retry test",
                    attachments =
                        listOf(
                            DraftMmsAttachment("content://picker/retry", "image/jpeg", "retry.jpg", 17L),
                        ),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            uriAvailable.set(false)

            // First dispatch succeeds in submission, then async carrier callback fails.
            assertTrue(dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due))
            val mmsId1 =
                database
                    .scheduledMessageLedgerDao()
                    .getWithParts(bundle.message.scheduleUuid)!!
                    .message.providerMmsId!!
            dispatcher.onMmsTransferOutcome(mmsId = mmsId1, succeeded = false, nowEpochMillis = due + 1_000L)

            val failed = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, failed.message.state)
            assertTrue("Staged file must remain for retry after failure", stagedFile.exists())

            // Retry dispatches again without re-picking, reusing the existing providerMmsId.
            val retryDispatched = dispatcher.retryFailedParts(bundle.message.scheduleUuid, nowEpochMillis = due + 2_000L)
            assertEquals(1, retryDispatched)
            assertEquals(1, fakeMmsTransport.requests.size)
            assertEquals(listOf(mmsId1), fakeMmsTransport.retriedMmsIds)

            val retried = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            val mmsId2 = retried.message.providerMmsId!!
            assertEquals(mmsId1, mmsId2)
            assertNotEquals("tx-$mmsId1", retried.message.mmsTransferId)
            dispatcher.onMmsTransferOutcome(mmsId = mmsId2, succeeded = true, nowEpochMillis = due + 3_000L)
            assertFalse("Staged file should be cleaned up once retry succeeds", stagedFile.exists())
        }

    @Test
    fun editPreservesStagedFilesCancelDeletesThemAndErasureWipesDirectory() =
        runTest {
            val payload = "LIFECYCLE-BYTES".encodeToByteArray()
            val loader = fakeLoader { MmsAttachmentInput(contentType = "image/png", bytes = payload, filename = "e1.png") }
            val now = 1_750_000_000_000L

            val first =
                dispatcher.scheduleMmsMessage(
                    conversationId = 104L,
                    recipientAddresses = listOf("+15550005555"),
                    recipientDisplayName = "Eve",
                    bodyText = "Initial",
                    attachments = listOf(DraftMmsAttachment("content://picker/e1", "image/png", "e1.png", 15L)),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = now + 60_000L,
                    nowEpochMillis = now,
                )
            val firstFile = File(filesRoot, first.orderedAttachments.single().relativeFilePath)
            assertTrue(firstFile.exists())

            // Reschedule / edit keeps staged file intact.
            val updated =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = first.message.scheduleUuid,
                    scheduledForEpochMillis = now + 120_000L,
                    bodyText = "Edited caption",
                    nowEpochMillis = now + 1_000L,
                )
            assertNotNull(updated)
            assertTrue(updated!!.message.isMms)
            assertEquals(1, updated.orderedAttachments.size)
            assertTrue("Edit/reschedule must preserve staged file", firstFile.exists())

            // Cancel deletes staged file.
            dispatcher.cancelScheduledMessage(first.message.scheduleUuid, nowEpochMillis = now + 2_000L)
            assertFalse("Cancel must delete staged file", firstFile.exists())

            // Schedule a second MMS and trigger full erasure notifier.
            val second =
                dispatcher.scheduleMmsMessage(
                    conversationId = 105L,
                    recipientAddresses = listOf("+15550006666"),
                    recipientDisplayName = "Frank",
                    bodyText = "Erase me",
                    attachments = listOf(DraftMmsAttachment("content://picker/e2", "image/png", "e2.png", 15L)),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = now + 180_000L,
                    nowEpochMillis = now + 3_000L,
                )
            val secondFile = File(filesRoot, second.orderedAttachments.single().relativeFilePath)
            assertTrue(secondFile.exists())

            DatabaseDataErasureNotifier.notifyAllAppDataErased()
            assertFalse("Data erasure must delete all staged scheduled MMS files", secondFile.exists())
        }

    @Test
    fun missingSmsRoleMarksNeedsAttentionAndPreservesStagedFiles() =
        runTest {
            val loader =
                fakeLoader {
                    MmsAttachmentInput(contentType = "image/png", bytes = "ROLE-TEST".encodeToByteArray(), filename = "g1.png")
                }
            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val bundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 106L,
                    recipientAddresses = listOf("+15550007777"),
                    recipientDisplayName = "Grace",
                    bodyText = "Role check",
                    attachments = listOf(DraftMmsAttachment("content://picker/g1", "image/png", "g1.png", 9L)),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)

            smsRoleHeld.set(false)
            val dispatched = dispatcher.dispatchDueMessage(bundle.message.scheduleUuid, nowEpochMillis = due)
            assertFalse(dispatched)
            val updated = database.scheduledMessageLedgerDao().getWithParts(bundle.message.scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, updated.message.state)
            assertEquals(0, fakeMmsTransport.requests.size)
            assertTrue("Staged file must remain intact when role check fails", stagedFile.exists())
        }

    @Test
    fun dispatchDueMmsFailsToFailedStateWhenAttachmentCountPositiveButOrderedAttachmentsEmpty() =
        runTest {
            val now = 1_750_000_000_000L
            val due = now + 60_000L
            val scheduleUuid = UUID.randomUUID().toString().lowercase()
            val dao = database.scheduledMessageLedgerDao()
            dao.replaceScheduledMessageWithPartsAndAttachments(
                message =
                    com.mysmsapp.privatesms.core.database.ScheduledMessageEntity(
                        scheduleUuid = scheduleUuid,
                        conversationId = 202L,
                        recipientAddress = "+15550001111",
                        recipientDisplayName = "Alice, Bob",
                        bodyText = "Photo should not send stripped",
                        subId = 1,
                        simLabel = "SIM 1",
                        scheduledForEpochMillis = due,
                        exactAlarmGranted = true,
                        state = ScheduledMessageState.SCHEDULED.name,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isMms = true,
                        mmsSubject = "Stripped Guard",
                        groupRecipientsJson = """["+15550001111","+15550002222"]""",
                        attachmentCount = 1,
                    ),
                parts =
                    listOf(
                        com.mysmsapp.privatesms.core.database.ScheduledMessagePartEntity(
                            scheduleUuid = scheduleUuid,
                            partIndex = 0,
                            totalParts = 1,
                            charStartOffset = 0,
                            charEndOffset = "Photo should not send stripped".length,
                            state = com.mysmsapp.privatesms.core.model.ScheduledMessagePartState.QUEUED.name,
                            requestCode = 42,
                            attemptCount = 0,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                attachments = emptyList(),
            )

            val dispatched = dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = due)
            assertFalse(dispatched)
            assertEquals(0, fakeMmsTransport.requests.size)
            val updated = dao.getWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.FAILED.name, updated.message.state)
            assertEquals(
                ScheduledSmsRadioDispatcher.FAILURE_REASON_STAGED_ATTACHMENT_UNAVAILABLE,
                updated.orderedParts.single().failureReason,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun editingFailedMmsClearsCorrelationIgnoresLateOutcomeAndSendsEditedContentOnRetry() =
        runTest {
            val payload = "EDITED-RETRY-PAYLOAD".encodeToByteArray()
            val loader =
                fakeLoader {
                    MmsAttachmentInput(contentType = "image/jpeg", bytes = payload, filename = "edited.jpg")
                }
            val now = 1_750_000_000_000L
            val firstDue = now + 60_000L

            val bundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 107L,
                    recipientAddresses = listOf("+15550008888"),
                    recipientDisplayName = "Heidi",
                    bodyText = "Original caption",
                    mmsSubject = "Original subject",
                    attachments =
                        listOf(
                            DraftMmsAttachment("content://picker/edited", "image/jpeg", "edited.jpg", 20L),
                        ),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = firstDue,
                    nowEpochMillis = now,
                )
            val scheduleUuid = bundle.message.scheduleUuid
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            val dao = database.scheduledMessageLedgerDao()

            // Initial dispatch correlates providerMmsId and mmsTransferId, then fails asynchronously.
            assertTrue(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = firstDue))
            val inFlight = dao.getWithParts(scheduleUuid)!!
            val staleProviderMmsId = inFlight.message.providerMmsId!!
            assertNotNull(inFlight.message.mmsTransferId)
            dispatcher.onMmsTransferOutcome(
                mmsId = staleProviderMmsId,
                succeeded = false,
                nowEpochMillis = firstDue + 1_000L,
            )
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, dao.getWithParts(scheduleUuid)!!.message.state)

            // Editing the failed MMS must clear correlation IDs while preserving staged attachments.
            val editedDue = firstDue + 120_000L
            val edited =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = scheduleUuid,
                    scheduledForEpochMillis = editedDue,
                    bodyText = "Edited caption",
                    mmsSubject = "Edited subject",
                    updateMmsSubject = true,
                    nowEpochMillis = firstDue + 2_000L,
                )
            assertNotNull(edited)
            assertEquals(ScheduledMessageState.SCHEDULED.name, edited!!.message.state)
            assertNull(edited.message.providerMmsId)
            assertNull(edited.message.mmsTransferId)
            assertTrue("Staged file must remain intact after edit", stagedFile.exists())

            // A late carrier callback for the old providerMmsId must be ignored.
            val lateOutcome =
                dispatcher.onMmsTransferOutcome(
                    mmsId = staleProviderMmsId,
                    succeeded = true,
                    nowEpochMillis = firstDue + 3_000L,
                )
            assertNull(lateOutcome)
            val afterLateOutcome = dao.getWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.SCHEDULED.name, afterLateOutcome.message.state)
            assertNull(afterLateOutcome.message.providerMmsId)
            assertTrue("Late callback for old providerMmsId must not delete staged file", stagedFile.exists())

            // Simulate a pre-send failure (missing SMS role) when the edited message becomes due.
            smsRoleHeld.set(false)
            assertFalse(dispatcher.dispatchDueMessage(scheduleUuid, nowEpochMillis = editedDue))
            val failedAfterEdit = dao.getWithParts(scheduleUuid)!!
            assertEquals(ScheduledMessageState.NEEDS_ATTENTION.name, failedAfterEdit.message.state)
            assertNull(failedAfterEdit.message.providerMmsId)
            assertEquals(1, fakeMmsTransport.requests.size)

            // Restore SMS role and manually retry: must send fresh edited content, not retry stale ID.
            smsRoleHeld.set(true)
            val retriedCount = dispatcher.retryFailedParts(scheduleUuid, nowEpochMillis = editedDue + 1_000L)
            assertEquals(1, retriedCount)
            assertTrue("Retry after edit must not reuse stale providerMmsId", fakeMmsTransport.retriedMmsIds.isEmpty())
            assertEquals(2, fakeMmsTransport.requests.size)
            val editedRequest = fakeMmsTransport.requests.last()
            assertEquals("Edited caption", editedRequest.textBody)
            assertEquals("Edited subject", editedRequest.subject)
            assertEquals(1, editedRequest.attachments.size)
            assertArrayEquals(payload, editedRequest.attachments.single().bytes)

            val newProviderMmsId = dao.getWithParts(scheduleUuid)!!.message.providerMmsId!!
            assertNotEquals(staleProviderMmsId, newProviderMmsId)
            assertEquals(
                ScheduledMessageState.SENT,
                dispatcher.onMmsTransferOutcome(
                    mmsId = newProviderMmsId,
                    succeeded = true,
                    nowEpochMillis = editedDue + 2_000L,
                ),
            )
            assertFalse("Staged file should be deleted once edited retry succeeds", stagedFile.exists())
        }

    @Test
    @Suppress("LongMethod")
    fun onMmsTransferOutcomeIgnoresScheduledAndPausedRowsWithStaleProviderMmsId() =
        runTest {
            val payload = "LEGACY-CORRELATION-PAYLOAD".encodeToByteArray()
            val loader =
                fakeLoader {
                    MmsAttachmentInput(contentType = "image/png", bytes = payload, filename = "legacy.png")
                }
            val now = 1_750_000_000_000L
            val due = now + 60_000L

            val bundle =
                dispatcher.scheduleMmsMessage(
                    conversationId = 108L,
                    recipientAddresses = listOf("+15550009999"),
                    recipientDisplayName = "Ivan",
                    bodyText = "Legacy stale correlation",
                    attachments =
                        listOf(
                            DraftMmsAttachment("content://picker/legacy", "image/png", "legacy.png", 26L),
                        ),
                    attachmentUriLoader = loader,
                    scheduledForEpochMillis = due,
                    nowEpochMillis = now,
                )
            val scheduleUuid = bundle.message.scheduleUuid
            val stagedFile = File(filesRoot, bundle.orderedAttachments.single().relativeFilePath)
            val dao = database.scheduledMessageLedgerDao()
            val legacyProviderMmsId = 777L

            // Simulate a legacy pre-fix row retaining a stale providerMmsId while SCHEDULED.
            dao.replaceScheduledMessageWithParts(
                message =
                    bundle.message.copy(
                        providerMmsId = legacyProviderMmsId,
                        mmsTransferId = "legacy-tx-777",
                        state = ScheduledMessageState.SCHEDULED.name,
                    ),
                parts = bundle.orderedParts,
            )
            assertNull(
                dispatcher.onMmsTransferOutcome(
                    mmsId = legacyProviderMmsId,
                    succeeded = true,
                    nowEpochMillis = now + 1_000L,
                ),
            )
            assertEquals(ScheduledMessageState.SCHEDULED.name, dao.getWithParts(scheduleUuid)!!.message.state)
            assertTrue("SCHEDULED row must ignore late callback and keep staged file", stagedFile.exists())

            // PAUSED row with stale providerMmsId must also ignore late callbacks.
            dao.updateMessageState(
                scheduleUuid = scheduleUuid,
                state = ScheduledMessageState.PAUSED.name,
                updatedAtEpochMillis = now + 2_000L,
            )
            assertNull(
                dispatcher.onMmsTransferOutcome(
                    mmsId = legacyProviderMmsId,
                    succeeded = false,
                    nowEpochMillis = now + 3_000L,
                ),
            )
            assertEquals(ScheduledMessageState.PAUSED.name, dao.getWithParts(scheduleUuid)!!.message.state)
            assertTrue("PAUSED row must ignore late callback and keep staged file", stagedFile.exists())

            // Unedited NEEDS_ATTENTION row with matching providerMmsId still accepts legitimate late outcomes.
            dao.updateMessageState(
                scheduleUuid = scheduleUuid,
                state = ScheduledMessageState.NEEDS_ATTENTION.name,
                updatedAtEpochMillis = now + 4_000L,
            )
            assertEquals(
                ScheduledMessageState.SENT,
                dispatcher.onMmsTransferOutcome(
                    mmsId = legacyProviderMmsId,
                    succeeded = true,
                    nowEpochMillis = now + 5_000L,
                ),
            )
            assertEquals(ScheduledMessageState.SENT.name, dao.getWithParts(scheduleUuid)!!.message.state)
            assertFalse("Staged file should be deleted when late success resolves NEEDS_ATTENTION", stagedFile.exists())
        }

    private fun fakeLoader(read: (Uri) -> MmsAttachmentInput?): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment? = null

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? = read(uri)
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
        private val nextMmsId = AtomicLong(500L)
        private val nextRetryTransferSeq = AtomicLong(0L)
        val requests = mutableListOf<OutboundMmsRequest>()
        val retriedMmsIds = mutableListOf<Long>()
        override val transferStates: StateFlow<Map<String, MmsTransferState>> = MutableStateFlow(emptyMap())

        override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
            requests += request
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
        ): MmsSubmissionResult {
            retriedMmsIds += mmsId
            val seq = nextRetryTransferSeq.incrementAndGet()
            return MmsSubmissionResult.InFlight(
                transferId = "retry-tx-$mmsId-$seq",
                mmsId = mmsId,
                stagedContentUri = Uri.parse("content://mms/staged/$mmsId"),
                slotId = "slot-retry-$seq",
            )
        }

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
