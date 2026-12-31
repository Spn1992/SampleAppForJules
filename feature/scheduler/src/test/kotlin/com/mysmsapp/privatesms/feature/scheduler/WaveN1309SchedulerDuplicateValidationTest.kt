package com.mysmsapp.privatesms.feature.scheduler

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageAttachmentEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageRecipientsCodec
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderRecurrenceCalculator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1309SchedulerDuplicateValidationTest {
    private lateinit var harness: DuplicateValidationHarness

    @Before
    fun setUp() {
        harness = createDuplicateValidationHarness()
    }

    @After
    fun tearDown() {
        harness.close()
    }

    @Test
    fun viewModel_onDuplicatePhotoOnlyMmsWithUnreadableAttachment_failsCleanlyWithErrorAndZeroDbWrites() =
        runWithUnconfinedMain {
            val now = System.currentTimeMillis()
            val photoOnlyUuid = "ffffffff-6666-4666-8666-666666666666"
            harness.database.scheduledMessageLedgerDao().replaceScheduledMessageWithPartsAndAttachments(
                message =
                    mmsEntity(
                        uuid = photoOnlyUuid,
                        conversationId = 404L,
                        recipient = "+15550104444",
                        displayName = "Photo Only",
                        subject = null,
                        scheduledAt = now + 3_600_000L,
                        state = ScheduledMessageState.SCHEDULED,
                        now = now,
                    ),
                parts = emptyList(),
                attachments = listOf(unreadableAttachment(photoOnlyUuid, "att-unreadable", "gone.jpg", now)),
            )

            val viewModel = harness.buildViewModel()
            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = photoOnlyUuid,
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )

            val allRows = harness.database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals("Photo-only MMS with unreadable attachment must not persist an empty copy", 1, allRows.size)
            assertTrue(
                "No Direct Boot trigger should be armed for rejected duplicate",
                harness.directBootIndexStore.readEntries().isEmpty(),
            )
            val errorState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.errorMessageRes == R.string.scheduler_error_duplicate }
                }
            assertEquals(R.string.scheduler_error_duplicate, errorState.errorMessageRes)
        }

    @Test
    fun viewModel_onDuplicateSubjectOnlyMmsWithUnreadableAttachment_duplicatesWithMissingAttachmentsBanner() =
        runWithUnconfinedMain {
            val now = System.currentTimeMillis()
            val subjectMmsUuid = "ffffffff-7777-4777-8777-777777777777"
            harness.database.scheduledMessageLedgerDao().replaceScheduledMessageWithPartsAndAttachments(
                message =
                    mmsEntity(
                        uuid = subjectMmsUuid,
                        conversationId = 405L,
                        recipient = "+15550105551",
                        displayName = "Subject Only",
                        subject = "Agenda",
                        scheduledAt = now - 3_600_000L,
                        state = ScheduledMessageState.SENT,
                        now = now,
                    ),
                parts = emptyList(),
                attachments = listOf(unreadableAttachment(subjectMmsUuid, "att-subject-missing", "agenda.jpg", now)),
            )

            val viewModel = harness.buildViewModel()
            viewModel.onDuplicateScheduledMessage(
                sourceScheduleUuid = subjectMmsUuid,
                scheduledForEpochMillis = now + 7_200_000L,
                nowEpochMillis = now,
            )

            val allRows = harness.database.scheduledMessageLedgerDao().getAllWithParts()
            assertEquals(2, allRows.size)
            val copy = allRows.first { it.message.scheduleUuid != subjectMmsUuid }
            assertEquals("Agenda", copy.message.mmsSubject)
            assertEquals(0, copy.message.attachmentCount)
            val statusState =
                withTimeout(5_000L) {
                    viewModel.uiState.first {
                        it.statusMessageDisplay is SchedulerStatusMessage.DuplicatedWithoutAttachments
                    }
                }
            assertTrue(statusState.statusMessageDisplay is SchedulerStatusMessage.DuplicatedWithoutAttachments)
        }

    @Test
    fun sentFallbackTarget_preservesSubIdSimLabelScheduleTimeAndRecurrenceMetadata() =
        runWithUnconfinedMain {
            val now = System.currentTimeMillis()
            val sentUuid = "ffffffff-8888-4888-8888-888888888888"
            val scheduledTime = now - 86_400_000L
            harness.database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(
                ScheduledMessageEntity(
                    scheduleUuid = sentUuid,
                    conversationId = 406L,
                    recipientAddress = "+15550108888",
                    recipientDisplayName = "Devika",
                    bodyText = "Weekly rent reminder",
                    subId = 2,
                    simLabel = "SIM 2",
                    scheduledForEpochMillis = scheduledTime,
                    exactAlarmGranted = true,
                    state = ScheduledMessageState.SENT.name,
                    attemptCount = 1,
                    createdAtEpochMillis = scheduledTime - 60_000L,
                    updatedAtEpochMillis = scheduledTime + 1_000L,
                    recurrenceRule = ReminderRecurrenceCalculator.RULE_WEEKLY,
                ),
                emptyList(),
            )

            val viewModel = harness.buildViewModel()
            val loaded =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.sentItems.any { item -> item.scheduleUuid == sentUuid } }
                }
            val sentItem = loaded.sentItems.first { it.scheduleUuid == sentUuid }
            assertEquals(2, sentItem.subId)
            assertEquals("SIM 2", sentItem.simBadgeLabel)
            assertEquals(scheduledTime, sentItem.scheduledForEpochMillis)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, sentItem.recurrenceRule)

            val fallbackTarget =
                resolveActionSheetTarget(
                    state = loaded.copy(editableDetailsByUuid = emptyMap()),
                    scheduleUuid = sentUuid,
                )
            assertNotNull(fallbackTarget)
            assertEquals(2, fallbackTarget!!.subId)
            assertEquals("SIM 2", fallbackTarget.simLabel)
            assertEquals(scheduledTime, fallbackTarget.scheduledForEpochMillis)
            assertEquals(ReminderRecurrenceCalculator.RULE_WEEKLY, fallbackTarget.recurrenceRule)
            assertTrue(fallbackTarget.isSentHistory)
        }

    @Test
    fun duplicateRecurringMessage_clearsExpiredEndDateAndPreservesFutureEndDate() =
        runWithUnconfinedMain {
            val now = System.currentTimeMillis()
            val expiredSourceUuid = "ffffffff-9999-4999-8999-999999999991"
            val activeSourceUuid = "ffffffff-9999-4999-8999-999999999992"
            val expiredEnd = now - 3_600_000L
            val futureEnd = now + 7L * 24L * 60L * 60L * 1_000L
            val newScheduledTime = now + 3_600_000L

            harness.database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(
                recurringEntity(expiredSourceUuid, 501L, now - 86_400_000L, ScheduledMessageState.SENT, expiredEnd),
                emptyList(),
            )
            harness.database.scheduledMessageLedgerDao().replaceScheduledMessageWithParts(
                recurringEntity(activeSourceUuid, 502L, now + 1_800_000L, ScheduledMessageState.SCHEDULED, futureEnd),
                emptyList(),
            )

            val viewModel = harness.buildViewModel()
            viewModel.onDuplicateScheduledMessage(expiredSourceUuid, newScheduledTime, nowEpochMillis = now)
            viewModel.onDuplicateScheduledMessage(activeSourceUuid, newScheduledTime, nowEpochMillis = now)

            val allRows = harness.database.scheduledMessageLedgerDao().getAllWithParts()
            val expiredCopy = allRows.first { it.message.conversationId == 501L && it.message.scheduleUuid != expiredSourceUuid }
            val activeCopy = allRows.first { it.message.conversationId == 502L && it.message.scheduleUuid != activeSourceUuid }
            assertNull(expiredCopy.message.recurrenceEndEpochMillis)
            assertEquals(futureEnd, activeCopy.message.recurrenceEndEpochMillis)
        }
}

private class DuplicateValidationHarness(
    val database: PrivateSmsDatabase,
    val directBootIndexStore: DirectBootTriggerIndexStore,
    private val dispatcher: ScheduledSmsRadioDispatcher,
    private val coordinator: DirectBootScheduleCoordinator,
    private val exactAlarmCapability: ExactAlarmCapability,
    private val dbFile: File,
) {
    private val viewModelStore = ViewModelStore()

    fun buildViewModel(): SchedulerViewModel {
        val dispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Main.immediate
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        return ViewModelProvider(
            viewModelStore,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SchedulerViewModel(
                        ledgerDao = database.scheduledMessageLedgerDao(),
                        coordinator = coordinator,
                        radioDispatcher = dispatcher,
                        exactAlarmCapability = exactAlarmCapability,
                        appContext = ApplicationProvider.getApplicationContext(),
                        dispatcherProvider = dispatcherProvider,
                        vaultTrashDao = database.vaultTrashDao(),
                    ) as T
            },
        )["vm_${UUID.randomUUID()}", SchedulerViewModel::class.java]
    }

    fun close() {
        viewModelStore.clear()
        database.close()
        dbFile.delete()
    }
}

private fun createDuplicateValidationHarness(): DuplicateValidationHarness {
    val appContext: Application = ApplicationProvider.getApplicationContext()
    appContext
        .createDeviceProtectedStorageContext()
        .noBackupFilesDir
        .listFiles()
        ?.forEach { it.deleteRecursively() }
    val dbFile = File(appContext.cacheDir, "wave_n1309_dup_${UUID.randomUUID()}.db").apply { delete() }
    val database =
        Room
            .databaseBuilder(appContext, PrivateSmsDatabase::class.java, dbFile.absolutePath)
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .allowMainThreadQueries()
            .build()
    val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val directBootIndexStore =
        DirectBootTriggerIndexStore(
            context = appContext,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    val exactAlarmCapability =
        object : ExactAlarmCapability {
            override fun canScheduleExactAlarms(): Boolean = true

            override fun createRequestExactAlarmIntent(): Intent = Intent()
        }
    val (dispatcher, coordinator) =
        createDuplicateTestDispatcher(appContext, database, directBootIndexStore, exactAlarmCapability)
    return DuplicateValidationHarness(
        database = database,
        directBootIndexStore = directBootIndexStore,
        dispatcher = dispatcher,
        coordinator = coordinator,
        exactAlarmCapability = exactAlarmCapability,
        dbFile = dbFile,
    )
}

private fun createDuplicateTestDispatcher(
    appContext: Application,
    database: PrivateSmsDatabase,
    directBootIndexStore: DirectBootTriggerIndexStore,
    exactAlarmCapability: ExactAlarmCapability,
): Pair<ScheduledSmsRadioDispatcher, DirectBootScheduleCoordinator> {
    val notificationHelper = ScheduleNotificationHelper(appContext)
    val smsRoleController = duplicateTestSmsRoleController(appContext)
    val providerStore = TelephonySmsProviderStore(appContext, duplicateTestInboxSorter())
    val smsRadioTransport = duplicateTestRadioTransport()
    lateinit var coordinator: DirectBootScheduleCoordinator
    lateinit var dispatcher: ScheduledSmsRadioDispatcher
    dispatcher =
        ScheduledSmsRadioDispatcher(
            context = appContext,
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            smsRadioTransport = smsRadioTransport,
            providerStore = providerStore,
            smsRoleController = smsRoleController,
            coordinatorProvider = Provider { coordinator },
            ioDispatcher = Dispatchers.Unconfined,
            vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
        )
    coordinator =
        DirectBootScheduleCoordinator(
            context = appContext,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                },
            fallbackWorkScheduler = duplicateTestFallbackScheduler(),
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { dispatcher },
            ioDispatcher = Dispatchers.Unconfined,
        )
    return dispatcher to coordinator
}

private fun duplicateTestSmsRoleController(appContext: Application): SmsRoleController =
    object : SmsRoleController {
        override val packageName: String = appContext.packageName
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

private fun duplicateTestInboxSorter(): BackgroundInboxSorter =
    object : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() = Unit
    }

private fun duplicateTestRadioTransport(): SmsRadioTransport =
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

private fun duplicateTestFallbackScheduler(): FallbackWorkScheduler =
    object : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }

@OptIn(ExperimentalCoroutinesApi::class)
private fun runWithUnconfinedMain(block: suspend () -> Unit) {
    Dispatchers.setMain(UnconfinedTestDispatcher())
    try {
        runBlocking { block() }
    } finally {
        Dispatchers.resetMain()
    }
}

@Suppress("LongParameterList")
private fun mmsEntity(
    uuid: String,
    conversationId: Long,
    recipient: String,
    displayName: String,
    subject: String?,
    scheduledAt: Long,
    state: ScheduledMessageState,
    now: Long,
): ScheduledMessageEntity =
    ScheduledMessageEntity(
        scheduleUuid = uuid,
        conversationId = conversationId,
        recipientAddress = recipient,
        recipientDisplayName = displayName,
        bodyText = "",
        scheduledForEpochMillis = scheduledAt,
        exactAlarmGranted = true,
        state = state.name,
        attemptCount = if (state == ScheduledMessageState.SENT) 1 else 0,
        createdAtEpochMillis = now - 7_200_000L,
        updatedAtEpochMillis = now - 3_500_000L,
        isMms = true,
        mmsSubject = subject,
        groupRecipientsJson = ScheduledMessageRecipientsCodec.encode(listOf(recipient)),
        attachmentCount = 1,
    )

private fun unreadableAttachment(
    scheduleUuid: String,
    attachmentUuid: String,
    displayName: String,
    now: Long,
): ScheduledMessageAttachmentEntity =
    ScheduledMessageAttachmentEntity(
        attachmentUuid = attachmentUuid,
        scheduleUuid = scheduleUuid,
        sortOrder = 0,
        contentType = "image/jpeg",
        displayName = displayName,
        relativeFilePath = "scheduled_mms_attachments/missing_$attachmentUuid.tink",
        plaintextSha256 = "abc",
        ciphertextSha256 = "def",
        plaintextByteSize = 1024L,
        associatedData = "privatesms:scheduled-mms:$scheduleUuid:$attachmentUuid",
        createdAtEpochMillis = now - 60_000L,
    )

private fun recurringEntity(
    uuid: String,
    conversationId: Long,
    scheduledAt: Long,
    state: ScheduledMessageState,
    recurrenceEnd: Long,
): ScheduledMessageEntity =
    ScheduledMessageEntity(
        scheduleUuid = uuid,
        conversationId = conversationId,
        recipientAddress = "+15550109991",
        recipientDisplayName = "Recurring",
        bodyText = "Recurring series",
        scheduledForEpochMillis = scheduledAt,
        exactAlarmGranted = true,
        state = state.name,
        attemptCount = if (state == ScheduledMessageState.SENT) 1 else 0,
        createdAtEpochMillis = scheduledAt - 60_000L,
        updatedAtEpochMillis = scheduledAt,
        recurrenceRule = ReminderRecurrenceCalculator.RULE_DAILY,
        recurrenceEndEpochMillis = recurrenceEnd,
    )
