package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.MasterKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN18BulkReadAndTrashPurgeTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var crypto: TinkStreamingAttachmentCrypto

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        crypto =
            TinkStreamingAttachmentCrypto(
                appFilesDir = context.filesDir,
                keyWrapper =
                    object : MasterKeyWrapper {
                        override fun wrap(
                            plaintextKey: ByteArray,
                            associatedData: ByteArray,
                        ): ByteArray = plaintextKey.copyOf()

                        override fun unwrap(
                            wrappedBlob: ByteArray,
                            associatedData: ByteArray,
                        ): ByteArray = wrappedBlob.copyOf()
                    },
            )
    }

    @After
    fun tearDown() {
        RecordingSmsMmsProvider.reset()
        database.close()
    }

    @Test
    fun `bulk markThreadsAsRead uses bounded IN updates and falls back per-thread on SQLiteException`() =
        runTest {
            Robolectric.buildContentProvider(RecordingSmsMmsProvider::class.java).create("sms")
            Robolectric.buildContentProvider(RecordingSmsMmsProvider::class.java).create("mms")

            val sorter = CountingBackgroundInboxSorter()
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = buildAuthorizedAccessGuard(),
                    backgroundInboxSorter = sorter,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val targets = (1L..25L).map { id -> ThreadReadTarget(threadId = id, fallbackAddress = "+9198000000$id") }

            val updated = repo.markThreadsAsRead(targets)
            assertTrue(updated > 0)
            // 1 SMS IN update + 1 MMS IN update instead of 50 per-thread updates
            assertEquals(1, RecordingSmsMmsProvider.smsUpdateCalls.get())
            assertEquals(1, RecordingSmsMmsProvider.mmsUpdateCalls.get())
            assertEquals(1, sorter.bulkMarkReadCalls.get())
            assertEquals(0, sorter.singleMarkReadCalls.get())

            // Now simulate OEM provider throwing SQLiteException on IN clauses -> must fall back per thread cleanly
            RecordingSmsMmsProvider.reset()
            RecordingSmsMmsProvider.throwOnInClause = true
            val smallTargets = (1L..3L).map { id -> ThreadReadTarget(threadId = id, fallbackAddress = null) }
            val fallbackUpdated = repo.markThreadsAsRead(smallTargets)
            assertTrue(fallbackUpdated > 0)
            // 1 failed batch + 3 per-thread fallback calls for SMS, and same for MMS
            assertEquals(4, RecordingSmsMmsProvider.smsUpdateCalls.get())
            assertEquals(4, RecordingSmsMmsProvider.mmsUpdateCalls.get())
        }

    @Test
    fun `markThreadAsUnread and markThreadsAsUnread skip MMS query when inbound SMS exists`() =
        runTest {
            Robolectric.buildContentProvider(RecordingSmsMmsProvider::class.java).create("sms")
            Robolectric.buildContentProvider(RecordingSmsMmsProvider::class.java).create("mms")
            RecordingSmsMmsProvider.inboundSmsByThread[10L] = 1001L
            RecordingSmsMmsProvider.inboundSmsByThread[11L] = 1002L
            RecordingSmsMmsProvider.inboundMmsByThread[12L] = 2001L

            val sorter = CountingBackgroundInboxSorter()
            val repo =
                AndroidTelephonyThreadRepository(
                    context = context,
                    accessGuard = buildAuthorizedAccessGuard(),
                    backgroundInboxSorter = sorter,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // Single-thread unread with inbound SMS -> zero MMS queries
            assertEquals(1, repo.markThreadAsUnread(threadId = 10L))
            assertEquals(1, RecordingSmsMmsProvider.smsQueryCalls.get())
            assertEquals(0, RecordingSmsMmsProvider.mmsQueryCalls.get())

            // Bulk unread across 2 SMS threads + 1 MMS-only thread -> 1 SMS batch query, 1 MMS query only for thread 12
            RecordingSmsMmsProvider.smsQueryCalls.set(0)
            RecordingSmsMmsProvider.mmsQueryCalls.set(0)
            sorter.refreshCalls.set(0)
            val bulkTargets =
                listOf(
                    ThreadReadTarget(10L, null),
                    ThreadReadTarget(11L, null),
                    ThreadReadTarget(12L, null),
                )
            val unreadCount = repo.markThreadsAsUnread(bulkTargets)
            assertEquals(3, unreadCount)
            assertEquals(1, RecordingSmsMmsProvider.smsQueryCalls.get())
            assertEquals(1, RecordingSmsMmsProvider.mmsQueryCalls.get())
            assertEquals(1, sorter.refreshCalls.get())
        }

    @Test
    fun `VaultTrashStateMachine runs cleanup hooks before deleting message_meta so failed hook retries safely`() =
        runTest {
            val now = 1_765_600_000_000L
            val metaId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 50L,
                        address = "+919800001234",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 501L,
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = now - 40L * 86_400_000L,
                        isRead = true,
                        displayTitle = "+919800001234",
                        previewSummary = "Expired trashed item",
                        purgeEligibleAtMillis = now - 1_000L,
                        createdAtMillis = now - 40L * 86_400_000L,
                        updatedAtMillis = now - 40L * 86_400_000L,
                    ),
                )

            val shouldFail = AtomicInteger(1)
            val seenMetaStillPresentDuringHook = AtomicInteger(0)
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = NoOpReadOnlyProviderGuardGateway(),
                    attachmentCrypto = crypto,
                    clockMillis = { now },
                    reminderCleanupHook = { sourceIds ->
                        if (database.vaultTrashDao().getMessageMetaById(metaId) != null) {
                            seenMetaStillPresentDuringHook.incrementAndGet()
                        }
                        if (shouldFail.getAndDecrement() > 0) {
                            throw IllegalStateException("Simulated reminder cleanup failure")
                        }
                        assertEquals(listOf(501L), sourceIds)
                    },
                )

            // First attempt fails inside reminderCleanupHook -> message_meta MUST still exist for retry
            val firstError = runCatching { stateMachine.purgeExpiredTrash() }.exceptionOrNull()
            assertNotNull(firstError)
            assertNotNull(database.vaultTrashDao().getMessageMetaById(metaId))

            // Retry succeeds -> message_meta is purged and hook saw row before deletion
            val purged = stateMachine.purgeExpiredTrash()
            assertEquals(1, purged)
            assertEquals(2, seenMetaStillPresentDuringHook.get())
            assertNull(database.vaultTrashDao().getMessageMetaById(metaId))
        }

    @Test
    @Suppress("LongMethod")
    fun `TrashPurgeWorkerFactory cancels reminders for over 1000 expired rows with zero TelephonyProvider access`() =
        runTest {
            val now = System.currentTimeMillis()
            val totalExpired = 1_050
            val expiredTime = now - 60_000L
            for (i in 1..totalExpired) {
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "+919800000001",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.TRASH_OWNED,
                        timestampMillis = expiredTime - 86_400_000L,
                        isRead = true,
                        displayTitle = "+919800000001",
                        previewSummary = "Expired #$i",
                        purgeEligibleAtMillis = expiredTime,
                        createdAtMillis = expiredTime - 86_400_000L,
                        updatedAtMillis = expiredTime - 86_400_000L,
                    ),
                )
            }

            val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val directBootIndexStore =
                DirectBootTriggerIndexStore(
                    context = context,
                    wrappingKeyProvider =
                        object : DirectBootWrappingKeyProvider {
                            override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                        },
                )
            val notificationHelper = ScheduleNotificationHelper(context)
            val exactAlarmCapability =
                object : ExactAlarmCapability {
                    override fun canScheduleExactAlarms(): Boolean = true

                    override fun createRequestExactAlarmIntent(): Intent = Intent()
                }
            val userUnlockedChecker =
                object : UserUnlockedChecker {
                    override fun isUserUnlocked(): Boolean = true
                }
            val cancelledFallbackKeys = mutableListOf<String>()
            val fallbackWorkScheduler =
                object : FallbackWorkScheduler {
                    override fun scheduleInexactFallbackWork(
                        uniqueKey: String,
                        delayMillis: Long,
                    ) = Unit

                    override fun cancelInexactFallbackWork(uniqueKey: String) {
                        cancelledFallbackKeys += uniqueKey
                    }
                }
            lateinit var coordinatorRef: DirectBootScheduleCoordinator
            val radioDispatcher =
                ScheduledSmsRadioDispatcher(
                    context = context,
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    smsRadioTransport =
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
                        },
                    providerStore =
                        TelephonySmsProviderStore(
                            context = context,
                            backgroundInboxSorter =
                                object : BackgroundInboxSorter {
                                    override val sortingState: StateFlow<InboxSortingState> =
                                        MutableStateFlow(InboxSortingState.UpToDate(0))

                                    override fun syncAuthorizationState() = Unit

                                    override fun startInitialSortIfAuthorized() = Unit
                                },
                        ),
                    smsRoleController =
                        object : SmsRoleController {
                            override val packageName: String = context.packageName
                            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): Intent = Intent()

                            override fun createAppInfoSettingsIntent(): Intent = Intent()
                        },
                    coordinatorProvider = Provider { coordinatorRef },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            coordinatorRef =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = exactAlarmCapability,
                    userUnlockedChecker = userUnlockedChecker,
                    fallbackWorkScheduler = fallbackWorkScheduler,
                    reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                    ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { radioDispatcher },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            // Attach reminders + schedules + DirectBoot entries to 3 expired rows spread across chunks
            val trackedIndices = listOf(1L, 550L, 1_050L)
            val directBootEntries = mutableListOf<DirectBootTriggerEntry>()
            for (idx in trackedIndices) {
                val reminderId = UUID.randomUUID().toString()
                val scheduleId = UUID.randomUUID().toString()
                database.reminderScheduleDao().upsertReminder(
                    ReminderEntity(
                        reminderId = reminderId,
                        sourceMessageId = idx,
                        reminderType = ReminderType.BILL.name,
                        title = "Reminder #$idx",
                        eventEpochMillis = now + 3_600_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                database.reminderScheduleDao().upsertSchedule(
                    ReminderScheduleEntity(
                        scheduleId = scheduleId,
                        reminderId = reminderId,
                        triggerEpochMillis = now + 3_600_000L,
                        exactAlarmGranted = true,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                directBootEntries +=
                    DirectBootTriggerEntry(
                        scheduleUuid = scheduleId,
                        triggerEpochMillis = now + 3_600_000L,
                        itemType = DirectBootItemType.BILL_REMINDER,
                    )
            }
            directBootIndexStore.replaceEntries(directBootEntries, now)

            val workerFactory =
                TrashPurgeWorkerFactory(
                    database = database,
                    attachmentCrypto = crypto,
                    clockMillis = { now },
                    scheduleCoordinator = coordinatorRef,
                )
            val worker =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(workerFactory)
                    .build()

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertTrue(database.vaultTrashDao().getMessagesByState(MessageStorageState.TRASH_OWNED).isEmpty())
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(trackedIndices)
                    .isEmpty(),
            )
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertTrue(cancelledFallbackKeys.size >= 3)
        }

    class RecordingSmsMmsProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val isMms = uri.authority == "mms"
            if (isMms) {
                mmsQueryCalls.incrementAndGet()
                val cols = arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE)
                val cursor = MatrixCursor(cols)
                inboundMmsByThread.forEach { (tid, id) ->
                    if (selectionArgs == null || selectionArgs.contains(tid.toString())) {
                        cursor.addRow(arrayOf<Any>(id, tid, 1_765_500_000L))
                    }
                }
                return cursor
            } else {
                smsQueryCalls.incrementAndGet()
                val cols = arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.DATE)
                val cursor = MatrixCursor(cols)
                inboundSmsByThread.forEach { (tid, id) ->
                    if (selectionArgs == null || selectionArgs.contains(tid.toString())) {
                        cursor.addRow(arrayOf<Any>(id, tid, 1_765_500_000_000L))
                    }
                }
                return cursor
            }
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val isMms = uri.authority == "mms"
            if (isMms) {
                mmsUpdateCalls.incrementAndGet()
            } else {
                smsUpdateCalls.incrementAndGet()
            }
            if (throwOnInClause && selection?.contains(" IN (") == true) {
                throw SQLiteException("Simulated OEM IN clause failure")
            }
            return selectionArgs?.size?.coerceAtLeast(1) ?: 1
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

        companion object {
            val smsUpdateCalls = AtomicInteger(0)
            val mmsUpdateCalls = AtomicInteger(0)
            val smsQueryCalls = AtomicInteger(0)
            val mmsQueryCalls = AtomicInteger(0)
            val inboundSmsByThread = LinkedHashMap<Long, Long>()
            val inboundMmsByThread = LinkedHashMap<Long, Long>()

            @Volatile
            var throwOnInClause: Boolean = false

            fun reset() {
                smsUpdateCalls.set(0)
                mmsUpdateCalls.set(0)
                smsQueryCalls.set(0)
                mmsQueryCalls.set(0)
                inboundSmsByThread.clear()
                inboundMmsByThread.clear()
                throwOnInClause = false
            }
        }
    }

    private fun buildAuthorizedAccessGuard(): TelephonyAccessGuard {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    private class CountingBackgroundInboxSorter : BackgroundInboxSorter {
        val singleMarkReadCalls = AtomicInteger(0)
        val bulkMarkReadCalls = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)

        override val sortingState: StateFlow<InboxSortingState> =
            MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit

        override fun refreshInboxIfAuthorized() {
            refreshCalls.incrementAndGet()
        }

        override fun markThreadReadInPlace(
            threadId: Long,
            fallbackAddress: String?,
        ) {
            singleMarkReadCalls.incrementAndGet()
        }

        override fun markThreadsReadInPlace(targets: List<ThreadReadTarget>) {
            bulkMarkReadCalls.incrementAndGet()
        }
    }
}
