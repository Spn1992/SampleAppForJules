package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.HiddenMessageSummaryCounts
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.InboundMessagePostPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsErrorCode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsRecoveryAction
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundMmsDownloadFailedEvent
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.ExtractedReminderRequest
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
class CoreTelephonyLoopFindingsRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun authorizedGuard(): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState =
                        MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit

                    override fun isOnboardingCompletedSync(): Boolean = true
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )

    private class NoOpInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.BlockedUntilOnboardingComplete)

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    @Test
    @Suppress("LongMethod")
    fun `Finding 1 - vaulting an SMS purges its reminders and alarms and prevents re-extraction`() =
        runTest {
            val now = 1_765_000_000_000L
            val cancelledFallback = mutableListOf<String>()
            val fallbackScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) {
                        cancelledFallback += uniqueKey
                    }
                }

            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val indexStore =
                DirectBootTriggerIndexStore(
                    context = context,
                    wrappingKeyProvider =
                        object : DirectBootWrappingKeyProvider {
                            override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                        },
                )
            val coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = indexStore,
                    notificationHelper = ScheduleNotificationHelper(context),
                    exactAlarmCapability =
                        object : ExactAlarmCapability {
                            override fun canScheduleExactAlarms(): Boolean = true

                            override fun createRequestExactAlarmIntent(): Intent = Intent()
                        },
                    userUnlockedChecker =
                        object : UserUnlockedChecker {
                            override fun isUserUnlocked(): Boolean = true
                        },
                    fallbackWorkScheduler = fallbackScheduler,
                    reminderDaoProvider = Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
                    ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { error("Not used in reminder tests") },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("vault_rem_provider"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_rem_crypto"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { now },
                    reminderCleanupHook =
                        ReminderCleanupHook { smsRowIds ->
                            coordinator.purgeRemindersForSourceMessageIds(smsRowIds)
                        },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )

            val smsId = provider.seedSms(address = "+919800001111", body = "Credit card bill due tomorrow")
            reconciler.reconcileWithProvider()
            val metaId =
                db
                    .vaultTrashDao()
                    .getMessagesByState(
                        com.mysmsapp.privatesms.core.model.MessageStorageState.PROVIDER_BACKED,
                    ).single()
                    .messageMetaId

            val reminderId = UUID.randomUUID().toString()
            val scheduleId = UUID.randomUUID().toString()
            db.reminderScheduleDao().upsertReminderWithSchedule(
                reminder =
                    ReminderEntity(
                        reminderId = reminderId,
                        sourceMessageId = smsId,
                        reminderType = ReminderType.BILL.name,
                        title = "Credit card bill",
                        eventEpochMillis = now + 86_400_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                schedule =
                    ReminderScheduleEntity(
                        scheduleId = scheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now + 3_600_000L,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
            )

            // Move SMS into Private Vault
            stateMachine.lockToVault(listOf(metaId))

            assertTrue(
                "Expected fallback work to be cancelled for scheduleId=$scheduleId (cancelled=$cancelledFallback)",
                cancelledFallback.any { it.contains(scheduleId) },
            )
            assertNull(db.reminderScheduleDao().getReminderWithSchedules(reminderId))
            assertTrue(
                db
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .isEmpty(),
            )

            // Re-running scheduleExtractedReminders for the vaulted SMS must skip it
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        ExtractedReminderRequest(
                            reminderId = UUID.randomUUID().toString(),
                            sourceMessageId = smsId,
                            reminderType = ReminderType.BILL,
                            title = "Should be skipped",
                            providerName = "HDFC",
                            eventEpochMillis = now + 86_400_000L,
                            triggerEpochMillisList = listOf(now + 3_600_000L),
                        ),
                    ),
                nowEpochMillis = now,
            )
            assertTrue(
                "Suppressed SMS must not be re-scheduled as a reminder",
                db
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun `Finding 2 - TelephonySyncReconciler skips hidden count query when includeHiddenCounts is false`() =
        runTest {
            val baseDao = db.vaultTrashDao()
            val summaryCountCalls = AtomicInteger(0)
            val pageCalls = AtomicInteger(0)
            val spyDao =
                object : VaultTrashDao by baseDao {
                    override suspend fun getHiddenMessageSummaryCounts(): HiddenMessageSummaryCounts {
                        summaryCountCalls.incrementAndGet()
                        return baseDao.getHiddenMessageSummaryCounts()
                    }

                    override suspend fun getHiddenMessageMetasPage(
                        afterMessageMetaId: Long,
                        limit: Int,
                    ): List<MessageMetaEntity> {
                        pageCalls.incrementAndGet()
                        return baseDao.getHiddenMessageMetasPage(afterMessageMetaId, limit)
                    }
                }
            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("reconciler_counts"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("reconciler_crypto"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = spyDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_765_000_000_000L },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = spyDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { 1_765_000_000_000L },
                )

            val smsId = provider.seedSms(address = "+919800001234", body = "Inbound SMS")
            reconciler.reconcileWithProvider(
                triggeredUri = "content://sms/$smsId",
                includeHiddenCounts = false,
            )
            assertEquals(0, summaryCountCalls.get())
            assertEquals(0, pageCalls.get())

            reconciler.reconcileWithProvider(
                triggeredUri = "content://sms/$smsId",
                includeHiddenCounts = true,
            )
            assertEquals(1, summaryCountCalls.get())
            assertEquals(0, pageCalls.get())
        }

    @Test
    @Suppress("LongMethod")
    fun `Finding 4 - failed MMS download reconciles vault and routes unknown sender to quarantine without posting notification`() =
        runTest {
            val now = 1_765_000_000_000L
            // Enable unknown-sender quarantine in AppMetadata
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = TelephonyMetadataPreferenceReader.KEY_QUARANTINE_UNKNOWN_SENDERS,
                    metadataValue = "true",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            val failedNotified = AtomicInteger(0)
            val recordingDispatcher =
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
                    ) {
                        failedNotified.incrementAndGet()
                    }
                }

            val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("mms_fail_provider"))
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("mms_fail_crypto"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { now },
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = db.vaultTrashDao(),
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { now },
                )
            val unknownContactsResolver =
                object : ContactsResolver by EmptyContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun isSavedContact(phoneNumber: String): Boolean = false
                }
            val sorter = NoOpInboxSorter()
            val hooks =
                DefaultMmsTransferLifecycleHooks(
                    notificationDispatcher = recordingDispatcher,
                    backgroundInboxSorter = sorter,
                    postPersistenceCoordinator =
                        InboundMessagePostPersistenceCoordinator(
                            context = null,
                            notificationDispatcher = recordingDispatcher,
                            backgroundInboxSorter = sorter,
                            telephonySyncReconciler = reconciler,
                            contactsResolver = unknownContactsResolver,
                            preferenceReader = TelephonyMetadataPreferenceReader(context = context, appMetadataDao = db.appMetadataDao()),
                            passbookDao = db.passbookDao(),
                            threadTriageStateDao = db.threadTriageStateDao(),
                            trustedSenderDao = db.trustedSenderDao(),
                            isUserUnlocked = { true },
                        ),
                )

            hooks.onInboundMmsDownloadFailedSuspend(
                InboundMmsDownloadFailedEvent(
                    mmsId = 777L,
                    mmsUri = Uri.parse("content://mms/777"),
                    subscriptionId = 1,
                    threadId = 88L,
                    senderAddress = "+919999888877",
                    subject = "MMS subject",
                    error =
                        MmsUiErrorState(
                            code = MmsErrorCode.MOBILE_DATA_DISABLED,
                            title = "Download failed",
                            userMessage = "Temporary network error",
                            canRetry = true,
                            recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
                        ),
                    occurredAtEpochMs = now,
                ),
            )

            assertEquals("Quarantined failed MMS must not post failed notification", 0, failedNotified.get())
            val quarantinedMessages = db.passbookDao().observeMessagesBySender("+919999888877").first()
            assertTrue(
                "Expected failed MMS from unknown sender to be persisted in quarantine",
                quarantinedMessages.any { it.smsId == "mms:777" },
            )
            val triage = db.threadTriageStateDao().getByThreadKey("thread:88")
            assertNotNull("Expected thread triage row for quarantined failed MMS", triage)
        }

    @Test
    @Suppress("LongMethod")
    fun `Finding 5 - BackgroundInboxSorter refreshes in-place MMS status transitions and reconciles drafts past watermarks`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(MutableSmsAndDraftProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(MutableMmsStatusProvider::class.java, "mms")
            smsProvider.clear()
            mmsProvider.clear()

            val now = 1_765_000_000_000L
            // Seed MMS row 10 initially as NOTIFICATION_IND (DOWNLOADING)
            mmsProvider.upsertMms(
                id = 10L,
                threadId = 100L,
                dateSec = now / 1000L,
                subject = "Photo",
                messageType = 130, // NOTIFICATION_IND
                status = 129, // DOWNLOADING
                sender = "+919811112222",
                textPart = "",
            )
            // Seed SMS inbox row 1 and draft row 2
            smsProvider.upsertSms(
                id = 1L,
                threadId = 200L,
                address = "+919833334444",
                body = "Hello there",
                dateMs = now - 5_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_INBOX,
            )
            smsProvider.upsertSms(
                id = 2L,
                threadId = 200L,
                address = "+919833334444",
                body = "Initial draft text",
                dateMs = now,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )

            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                )

            // Initial sync advances both watermarks to SMS=2, MMS=10
            val initial = loader.loadThreadsReadOnly()
            assertEquals(10L, watermarkStore.getLastMmsId())
            assertEquals(2L, watermarkStore.getLastSmsId())
            assertEquals(MmsDownloadState.DOWNLOADING, initial.first { it.threadId == 100L }.mmsDownloadState)
            assertEquals("Initial draft text", loader.draftsByThreadKey.value["thread:200"]?.draftBody)

            // 1) Mutate MMS row 10 IN PLACE (same _id=10 <= watermark 10): downloaded RETRIEVE_CONF!
            mmsProvider.upsertMms(
                id = 10L,
                threadId = 100L,
                dateSec = now / 1000L,
                subject = "Photo",
                messageType = 132, // RETRIEVE_CONF
                status = 0, // DOWNLOADED
                sender = "+919811112222",
                textPart = "Downloaded MMS caption",
            )
            // 2) Mutate draft row 2 IN PLACE (same _id=2 <= watermark 2)
            smsProvider.upsertSms(
                id = 2L,
                threadId = 200L,
                address = "+919833334444",
                body = "Updated draft body",
                dateMs = now + 2_000L,
                read = 1,
                type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
            )

            // Second sync must detect BOTH in-place updates despite watermarks!
            val afterInPlaceUpdate = loader.loadThreadsReadOnly()
            val mmsThread = afterInPlaceUpdate.first { it.threadId == 100L }
            assertEquals(MmsDownloadState.DOWNLOADED, mmsThread.mmsDownloadState)
            assertTrue(
                "Expected downloaded MMS snippet to update (actual=${mmsThread.snippet})",
                mmsThread.snippet.contains("Downloaded MMS caption") || mmsThread.snippet.contains("Photo"),
            )
            assertEquals("Updated draft body", loader.draftsByThreadKey.value["thread:200"]?.draftBody)

            // 3) Simulate cold restart (new loader instance with same Room DB & watermarks) -> draft must re-hydrate!
            val restartedLoader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                )
            restartedLoader.loadThreadsReadOnly()
            assertEquals("Updated draft body", restartedLoader.draftsByThreadKey.value["thread:200"]?.draftBody)

            // 4) Delete the draft -> draftsByThreadKey must prune it!
            smsProvider.deleteSms(2L)
            restartedLoader.loadThreadsReadOnly()
            assertNull(restartedLoader.draftsByThreadKey.value["thread:200"])
        }

    @Test
    fun `Wave N235 - batch MMS hydration prefers recipients for outbound MMS and keeps FROM for inbound MMS`() =
        runTest {
            verifyOutboundAndInboundMmsSenderResolution(supportBatchAddr = true)
        }

    @Test
    fun `Wave N235 - single-row MMS fallback prefers recipients for outbound MMS and keeps FROM for inbound MMS`() =
        runTest {
            verifyOutboundAndInboundMmsSenderResolution(supportBatchAddr = false)
        }

    @Test
    @Suppress("LongMethod")
    fun `Wave N235 - queryMmsByIdsSafely refresh preserves outbound direction and recipient resolution`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(MutableSmsAndDraftProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(MutableMmsStatusProvider::class.java, "mms")
            smsProvider.clear()
            mmsProvider.clear()
            mmsProvider.supportBatchAddr = true

            val now = 1_765_000_000_000L
            val selfNumber = "+919800000001"
            val recipientNumber = "+919800000002"
            val inboundSender = "+919800000003"

            // 1) Outbound MMS with real FROM + TO, initially in transient failure so refreshPendingMmsStatusTransitions queries it
            mmsProvider.upsertMms(
                id = 21L,
                threadId = 301L,
                dateSec = now / 1000L,
                subject = "Outbound photo",
                messageType = 128, // SEND_REQ
                status = 130, // TRANSIENT_FAILURE -> RETRYABLE_FAILURE
                sender = selfNumber,
                textPart = "Sending photo",
                messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
                addresses = listOf(selfNumber to MMS_ADDR_TYPE_FROM, recipientNumber to MMS_ADDR_TYPE_TO),
            )
            // 2) Outbound MMS without valid recipients, initially in transient failure
            mmsProvider.upsertMms(
                id = 22L,
                threadId = 302L,
                dateSec = (now - 1_000L) / 1000L,
                subject = "Outbound no recipient",
                messageType = 128,
                status = 130,
                sender = selfNumber,
                textPart = "Missing recipient",
                messageBox = Telephony.Mms.MESSAGE_BOX_FAILED,
                addresses =
                    listOf(
                        selfNumber to MMS_ADDR_TYPE_FROM,
                        MMS_INSERT_ADDRESS_TOKEN to MMS_ADDR_TYPE_TO,
                    ),
            )
            // 3) Inbound MMS, initially downloading
            mmsProvider.upsertMms(
                id = 23L,
                threadId = 303L,
                dateSec = (now - 2_000L) / 1000L,
                subject = "Inbound photo",
                messageType = 130, // NOTIFICATION_IND -> DOWNLOADING
                status = 129,
                sender = inboundSender,
                textPart = "",
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                addresses = listOf(inboundSender to MMS_ADDR_TYPE_FROM, selfNumber to MMS_ADDR_TYPE_TO),
            )

            val watermarkStore = InMemoryTelephonySyncWatermarkStore()
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                    watermarkStore = watermarkStore,
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals(23L, watermarkStore.getLastMmsId())
            assertEquals(recipientNumber, initial.first { it.threadId == 301L }.senderAddress)
            assertEquals(true, initial.first { it.threadId == 301L }.isLatestMessageOutbound)
            assertEquals(selfNumber, initial.first { it.threadId == 302L }.senderAddress)
            assertEquals(true, initial.first { it.threadId == 302L }.isLatestMessageOutbound)
            assertEquals(inboundSender, initial.first { it.threadId == 303L }.senderAddress)
            assertEquals(false, initial.first { it.threadId == 303L }.isLatestMessageOutbound)

            // Transition all three rows in-place (same _id <= watermark) so refreshPendingMmsStatusTransitions calls queryMmsByIdsSafely
            mmsProvider.upsertMms(
                id = 21L,
                threadId = 301L,
                dateSec = now / 1000L,
                subject = "Outbound photo",
                messageType = 128,
                status = 0, // DOWNLOADED / settled
                sender = selfNumber,
                textPart = "Sent photo",
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                addresses = listOf(selfNumber to MMS_ADDR_TYPE_FROM, recipientNumber to MMS_ADDR_TYPE_TO),
            )
            mmsProvider.upsertMms(
                id = 22L,
                threadId = 302L,
                dateSec = (now - 1_000L) / 1000L,
                subject = "Outbound no recipient",
                messageType = 128,
                status = 0,
                sender = selfNumber,
                textPart = "Settled without recipient",
                messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                addresses =
                    listOf(
                        selfNumber to MMS_ADDR_TYPE_FROM,
                        MMS_INSERT_ADDRESS_TOKEN to MMS_ADDR_TYPE_TO,
                    ),
            )
            mmsProvider.upsertMms(
                id = 23L,
                threadId = 303L,
                dateSec = (now - 2_000L) / 1000L,
                subject = "Inbound photo",
                messageType = 132, // RETRIEVE_CONF -> DOWNLOADED
                status = 0,
                sender = inboundSender,
                textPart = "Downloaded inbound caption",
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                addresses = listOf(inboundSender to MMS_ADDR_TYPE_FROM, selfNumber to MMS_ADDR_TYPE_TO),
            )

            val refreshed = loader.loadThreadsReadOnly()
            val refreshedOutbound = refreshed.first { it.threadId == 301L }
            val refreshedOutboundFallback = refreshed.first { it.threadId == 302L }
            val refreshedInbound = refreshed.first { it.threadId == 303L }

            assertEquals(MmsDownloadState.DOWNLOADED, refreshedOutbound.mmsDownloadState)
            assertEquals(recipientNumber, refreshedOutbound.senderAddress)
            assertEquals(true, refreshedOutbound.isLatestMessageOutbound)

            assertEquals(MmsDownloadState.DOWNLOADED, refreshedOutboundFallback.mmsDownloadState)
            assertEquals(selfNumber, refreshedOutboundFallback.senderAddress)
            assertEquals(true, refreshedOutboundFallback.isLatestMessageOutbound)

            assertEquals(MmsDownloadState.DOWNLOADED, refreshedInbound.mmsDownloadState)
            assertEquals(inboundSender, refreshedInbound.senderAddress)
            assertEquals(false, refreshedInbound.isLatestMessageOutbound)
        }

    @Suppress("LongMethod")
    private suspend fun verifyOutboundAndInboundMmsSenderResolution(supportBatchAddr: Boolean) {
        val smsProvider = Robolectric.setupContentProvider(MutableSmsAndDraftProvider::class.java, "sms")
        val mmsProvider = Robolectric.setupContentProvider(MutableMmsStatusProvider::class.java, "mms")
        smsProvider.clear()
        mmsProvider.clear()
        mmsProvider.supportBatchAddr = supportBatchAddr

        val now = 1_765_000_000_000L
        val selfNumber = "+919810000001"
        val recipientTo = "+919810000002"
        val recipientCc = "+919810000003"
        val inboundFrom = "+919810000004"

        // Outbound MMS with real FROM + insert-address-token + real TO recipient
        mmsProvider.upsertMms(
            id = 11L,
            threadId = 401L,
            dateSec = now / 1000L,
            subject = "Outbound with TO",
            messageType = 128,
            status = 0,
            sender = selfNumber,
            textPart = "Sent to counterparty",
            messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
            addresses =
                listOf(
                    selfNumber to MMS_ADDR_TYPE_FROM,
                    MMS_INSERT_ADDRESS_TOKEN to MMS_ADDR_TYPE_TO,
                    recipientTo to MMS_ADDR_TYPE_TO,
                ),
        )
        // Outbound MMS with real FROM + CC recipient (no TO)
        mmsProvider.upsertMms(
            id = 12L,
            threadId = 402L,
            dateSec = (now - 1_000L) / 1000L,
            subject = "Outbound with CC",
            messageType = 128,
            status = 0,
            sender = selfNumber,
            textPart = "Sent via CC",
            messageBox = Telephony.Mms.MESSAGE_BOX_OUTBOX,
            addresses =
                listOf(
                    selfNumber to MMS_ADDR_TYPE_FROM,
                    recipientCc to MMS_ADDR_TYPE_CC,
                ),
        )
        // Outbound MMS with real FROM and no valid recipients -> falls back to FROM
        mmsProvider.upsertMms(
            id = 13L,
            threadId = 403L,
            dateSec = (now - 2_000L) / 1000L,
            subject = "Outbound without recipients",
            messageType = 128,
            status = 0,
            sender = selfNumber,
            textPart = "No recipients",
            messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
            addresses =
                listOf(
                    selfNumber to MMS_ADDR_TYPE_FROM,
                    MMS_INSERT_ADDRESS_TOKEN to MMS_ADDR_TYPE_TO,
                ),
        )
        // Inbound MMS with real FROM + TO -> keeps FROM
        mmsProvider.upsertMms(
            id = 14L,
            threadId = 404L,
            dateSec = (now - 3_000L) / 1000L,
            subject = "Inbound MMS",
            messageType = 132,
            status = 0,
            sender = inboundFrom,
            textPart = "Received photo",
            messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
            addresses =
                listOf(
                    selfNumber to MMS_ADDR_TYPE_TO,
                    inboundFrom to MMS_ADDR_TYPE_FROM,
                ),
        )

        val loader =
            ContentResolverTelephonyInboxThreadLoader(
                context = context,
                accessGuard = authorizedGuard(),
                ioDispatcher = Dispatchers.Unconfined,
                contactsResolver = EmptyContactsResolver,
                watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
            )

        val threads = loader.loadThreadsReadOnly()
        assertEquals(recipientTo, threads.first { it.threadId == 401L }.senderAddress)
        assertEquals(recipientCc, threads.first { it.threadId == 402L }.senderAddress)
        assertEquals(selfNumber, threads.first { it.threadId == 403L }.senderAddress)
        assertEquals(inboundFrom, threads.first { it.threadId == 404L }.senderAddress)
    }

    class MutableSmsAndDraftProvider : ContentProvider() {
        private data class Row(
            val id: Long,
            val threadId: Long,
            val address: String,
            val body: String,
            val dateMs: Long,
            val read: Int,
            val type: Int,
        )

        private val rows = LinkedHashMap<Long, Row>()

        fun clear() = rows.clear()

        @Suppress("LongParameterList")
        fun upsertSms(
            id: Long,
            threadId: Long,
            address: String,
            body: String,
            dateMs: Long,
            read: Int,
            type: Int,
        ) {
            rows[id] = Row(id, threadId, address, body, dateMs, read, type)
        }

        fun deleteSms(id: Long) {
            rows.remove(id)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols =
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.READ,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                )
            val cursor = MatrixCursor(cols)
            val afterId =
                if (selection?.contains("${Telephony.Sms._ID} > ?") == true) {
                    selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
            val unreadOrDraft = selection?.contains("${Telephony.Sms.READ} = 0") == true
            val includeDrafts = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
            rows.values
                .filter { row ->
                    row.id > afterId &&
                        (
                            !unreadOrDraft ||
                                (row.read == 0 && row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT) ||
                                (includeDrafts && row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT)
                        )
                }.sortedBy { it.id }
                .forEach { r ->
                    cursor.addRow(arrayOf<Any>(r.id, r.threadId, r.address, r.body, r.dateMs, r.dateMs, r.read, r.type, -1))
                }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }

    class MutableMmsStatusProvider : ContentProvider() {
        private data class MmsRow(
            val id: Long,
            val threadId: Long,
            val dateSec: Long,
            val subject: String,
            val messageType: Int,
            val status: Int,
            val sender: String,
            val textPart: String,
            val messageBox: Int,
            val addresses: List<Pair<String, Int>>,
        )

        private val rows = LinkedHashMap<Long, MmsRow>()
        var supportBatchAddr: Boolean = false

        fun clear() {
            rows.clear()
            supportBatchAddr = false
        }

        @Suppress("LongParameterList")
        fun upsertMms(
            id: Long,
            threadId: Long,
            dateSec: Long,
            subject: String,
            messageType: Int,
            status: Int,
            sender: String,
            textPart: String,
            messageBox: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
            addresses: List<Pair<String, Int>> = listOf(sender to MMS_ADDR_TYPE_FROM),
        ) {
            rows[id] = MmsRow(id, threadId, dateSec, subject, messageType, status, sender, textPart, messageBox, addresses)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val uriStr = uri.toString()
            if (uriStr.endsWith("/part")) {
                val cursor = MatrixCursor(arrayOf(Telephony.Mms.Part.MSG_ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT))
                rows.values.forEach { r ->
                    if (r.textPart.isNotEmpty()) {
                        cursor.addRow(arrayOf<Any>(r.id, "text/plain", r.textPart))
                    }
                }
                return cursor
            }
            if (uriStr.contains("/addr")) return queryAddrCursor(uri, selectionArgs)
            val cursor = MatrixCursor(mmsQueryColumns)
            val filtered =
                when {
                    selection?.contains("IN (") == true -> {
                        val ids = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
                        rows.values.filter { it.id in ids }
                    }
                    selection?.contains("${BaseColumns._ID} > ?") == true -> {
                        val afterId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
                        rows.values.filter { it.id > afterId }
                    }
                    selection?.contains("${Telephony.Mms.READ} = 0") == true -> emptyList()
                    else -> rows.values.toList()
                }
            filtered.sortedBy { it.id }.forEach { r ->
                cursor.addRow(
                    arrayOf<Any>(
                        r.id,
                        r.threadId,
                        r.dateSec,
                        r.dateSec,
                        1,
                        -1,
                        r.subject,
                        2048L,
                        r.messageType,
                        r.status,
                        r.messageBox,
                    ),
                )
            }
            return cursor
        }

        private val mmsQueryColumns =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.THREAD_ID,
                Telephony.Mms.DATE,
                Telephony.Mms.DATE_SENT,
                Telephony.Mms.READ,
                Telephony.Mms.SUBSCRIPTION_ID,
                Telephony.Mms.SUBJECT,
                Telephony.Mms.MESSAGE_SIZE,
                Telephony.Mms.MESSAGE_TYPE,
                Telephony.Mms.STATUS,
                Telephony.Mms.MESSAGE_BOX,
            )

        private fun queryAddrCursor(
            uri: Uri,
            selectionArgs: Array<out String>?,
        ): Cursor {
            val mmsId = uri.pathSegments.getOrNull(uri.pathSegments.size - 2)?.toLongOrNull()
            if (mmsId != null) {
                val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE))
                rows[mmsId]?.addresses?.forEach { (addr, type) ->
                    cursor.addRow(arrayOf<Any>(addr, type))
                }
                return cursor
            }
            if (!supportBatchAddr) {
                return MatrixCursor(arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE))
            }
            val ids = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toSet().orEmpty()
            val cursor =
                MatrixCursor(
                    arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE),
                )
            for (row in rows.values) {
                if (ids.isEmpty() || row.id in ids) {
                    row.addresses.forEach { (addr, type) ->
                        cursor.addRow(arrayOf<Any>(row.id, addr, type))
                    }
                }
            }
            return cursor
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
