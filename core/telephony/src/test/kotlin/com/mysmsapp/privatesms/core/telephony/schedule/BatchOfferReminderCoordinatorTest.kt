package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BatchOfferReminderCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private val executedSql = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        clearDirectBootDir()

        executedSql.clear()
        dbFile = File(context.cacheDir, "batch_offer_reminder_coordinator_test.db").apply { delete() }
        database = buildTrackedDatabase(dbFile)

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        notificationHelper = ScheduleNotificationHelper(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun `scheduleRemindersBatch with 50 offers runs 1 Room tx, 1 index write, skips suppressed, no coupon leak`() =
        runTest {
            val now = 1_766_000_000_000L
            val suppressedSourceId = 88_001L
            seedSuppressedSms(suppressedSourceId, now)

            val unlockChecks = AtomicInteger(0)
            val exactChecks = AtomicInteger(0)
            val coordinator =
                createCoordinator(
                    testScheduler = testScheduler,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = exactChecks),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = unlockChecks),
                )
            exactChecks.set(0)
            unlockChecks.set(0)
            directBootIndexStore.resetIndexWriteCountForTesting()
            executedSql.clear()

            val activeRequests = buildOfferScheduleRequests(count = 50, now = now, sourceIdOffset = 10_000L)
            val suppressedRequest =
                ReminderScheduleRequest(
                    reminderId = deterministicUuid("suppressed-offer-rem"),
                    scheduleId = deterministicUuid("suppressed-offer-sched"),
                    reminderType = ReminderType.CUSTOM,
                    title = "Secret Vault Offer",
                    providerName = "VaultBrand",
                    eventEpochMillis = now + 48L * 3_600_000L,
                    triggerEpochMillis = now + 24L * 3_600_000L,
                    referenceCode = "SECRET_COUPON_999",
                    sourceMessageId = suppressedSourceId,
                )

            coordinator.scheduleRemindersBatch(
                requests = activeRequests + suppressedRequest,
                nowEpochMillis = now,
            )

            val batchSql = executedSql.toList()
            assertEquals("Expected 1 unlock check per batch", 1, unlockChecks.get())
            assertEquals("Expected 1 exact-alarm capability refresh per batch", 1, exactChecks.get())
            assertEquals("Expected 1 Room write transaction for batch schedule", 1, countWriteTransactions(batchSql))
            assertEquals("Expected 1 Direct Boot index write", 1L, directBootIndexStore.indexWriteCountForTesting())

            val storedBundles =
                database.reminderScheduleDao().getRemindersWithSchedulesByIds(
                    (activeRequests + suppressedRequest).map { it.reminderId },
                )
            assertEquals(50, storedBundles.size)
            assertFalse(
                "Suppressed sourceMessageId must be skipped",
                storedBundles.any { it.reminder.reminderId == suppressedRequest.reminderId },
            )

            val directBootEntries = directBootIndexStore.readEntries()
            assertEquals(50, directBootEntries.size)
            val rawIndexBytes = directBootIndexStore.indexFile().readBytes().toString(Charsets.UTF_8)
            assertFalse("Coupon code must never appear in Direct Boot index", rawIndexBytes.contains("OFFERCODE"))
            assertFalse("Suppressed coupon must never appear in Direct Boot index", rawIndexBytes.contains("SECRET_COUPON"))
            assertEquals(50, coordinator.armedDirectBootCount.value)
        }

    @Test
    fun `dismissRemindersBatch with 50 bookmarked offers and 100 pending schedules runs 1 reconcile and at most 2 index writes`() =
        runTest {
            val now = 1_766_100_000_000L
            val coordinator = createCoordinator(testScheduler = testScheduler)

            val bookmarkedRequests = buildOfferScheduleRequests(count = 50, now = now, sourceIdOffset = 20_000L)
            val otherRequests =
                buildOfferScheduleRequests(
                    count = 100,
                    now = now,
                    sourceIdOffset = 30_000L,
                    prefix = "other-pending",
                )
            coordinator.scheduleRemindersBatch(bookmarkedRequests + otherRequests, nowEpochMillis = now)

            coordinator.resetReconcileAllCountForTesting()
            directBootIndexStore.resetIndexWriteCountForTesting()
            executedSql.clear()

            val dismissedCount =
                coordinator.dismissRemindersBatch(
                    reminderIds = bookmarkedRequests.map { it.reminderId },
                    nowEpochMillis = now + 1_000L,
                )

            assertEquals(50, dismissedCount)
            assertEquals("Expected exactly 1 reconcileAll pass", 1L, coordinator.reconcileAllCountForTesting())
            assertTrue(
                "Expected at most 2 Direct Boot index writes, got ${directBootIndexStore.indexWriteCountForTesting()}",
                directBootIndexStore.indexWriteCountForTesting() <= 2L,
            )

            val dismissedBundles =
                database.reminderScheduleDao().getRemindersWithSchedulesByIds(bookmarkedRequests.map { it.reminderId })
            assertEquals(50, dismissedBundles.size)
            assertTrue(dismissedBundles.all { it.reminder.status == ReminderStatus.DISMISSED.name })

            val remainingEntries = directBootIndexStore.readEntries()
            assertEquals(100, remainingEntries.size)
            val dismissedScheduleIds = bookmarkedRequests.map { it.scheduleId }.toSet()
            assertTrue(remainingEntries.none { it.scheduleUuid in dismissedScheduleIds })
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(100, shadowOf(alarmManager).scheduledAlarms.size)
        }

    @Test
    fun `before and after benchmark verifies batch schedule and dismiss dramatically cut reconcile, index writes, and SQLite tx`() =
        runTest {
            val now = 1_766_200_000_000L
            val bookmarkedRequests = buildOfferScheduleRequests(count = 50, now = now, sourceIdOffset = 40_000L)
            val otherRequests =
                buildOfferScheduleRequests(
                    count = 100,
                    now = now,
                    sourceIdOffset = 50_000L,
                    prefix = "bench-other",
                )

            val legacyMetrics = runSequentialBenchmark(testScheduler, bookmarkedRequests, otherRequests, now)
            database.clearAllTables()
            clearDirectBootDir()
            val batchMetrics = runBatchBenchmark(testScheduler, bookmarkedRequests, otherRequests, now)

            assertEquals(50L, legacyMetrics.scheduleWrites)
            assertEquals(50, legacyMetrics.scheduleTx)
            assertEquals(1L, batchMetrics.scheduleWrites)
            assertEquals(1, batchMetrics.scheduleTx)

            assertEquals(50L, legacyMetrics.dismissReconciles)
            assertTrue(
                "Legacy dismiss should execute >= 50 index writes, got ${legacyMetrics.dismissWrites}",
                legacyMetrics.dismissWrites >= 50L,
            )
            assertEquals(1L, batchMetrics.dismissReconciles)
            assertTrue(
                "Batch dismiss must execute <= 2 index writes, got ${batchMetrics.dismissWrites}",
                batchMetrics.dismissWrites <= 2L,
            )
            assertTrue(
                "Batch dismiss SQL query count (${batchMetrics.dismissQueries}) must be far below legacy (${legacyMetrics.dismissQueries})",
                batchMetrics.dismissQueries * 10 < legacyMetrics.dismissQueries,
            )
        }

    private data class BenchmarkCounts(
        val scheduleWrites: Long,
        val scheduleTx: Int,
        val dismissReconciles: Long,
        val dismissWrites: Long,
        val dismissQueries: Int,
    )

    private suspend fun runSequentialBenchmark(
        testScheduler: TestCoroutineScheduler,
        bookmarkedRequests: List<ReminderScheduleRequest>,
        otherRequests: List<ReminderScheduleRequest>,
        now: Long,
    ): BenchmarkCounts {
        val coordinator = createCoordinator(testScheduler = testScheduler)
        coordinator.scheduleRemindersBatch(otherRequests, nowEpochMillis = now)

        directBootIndexStore.resetIndexWriteCountForTesting()
        executedSql.clear()
        for (req in bookmarkedRequests) {
            coordinator.scheduleReminder(
                reminderId = req.reminderId,
                scheduleId = req.scheduleId,
                reminderType = req.reminderType,
                title = req.title,
                providerName = req.providerName,
                eventEpochMillis = req.eventEpochMillis,
                triggerEpochMillis = req.triggerEpochMillis,
                referenceCode = req.referenceCode,
                sourceMessageId = req.sourceMessageId,
                nowEpochMillis = now,
            )
        }
        val scheduleWrites = directBootIndexStore.indexWriteCountForTesting()
        val scheduleTx = countWriteTransactions(executedSql.toList())

        coordinator.resetReconcileAllCountForTesting()
        directBootIndexStore.resetIndexWriteCountForTesting()
        executedSql.clear()
        for (req in bookmarkedRequests) {
            coordinator.dismissReminder(reminderId = req.reminderId, nowEpochMillis = now + 1_000L)
        }
        return BenchmarkCounts(
            scheduleWrites = scheduleWrites,
            scheduleTx = scheduleTx,
            dismissReconciles = coordinator.reconcileAllCountForTesting(),
            dismissWrites = directBootIndexStore.indexWriteCountForTesting(),
            dismissQueries = executedSql.size,
        )
    }

    private suspend fun runBatchBenchmark(
        testScheduler: TestCoroutineScheduler,
        bookmarkedRequests: List<ReminderScheduleRequest>,
        otherRequests: List<ReminderScheduleRequest>,
        now: Long,
    ): BenchmarkCounts {
        val coordinator = createCoordinator(testScheduler = testScheduler)
        coordinator.scheduleRemindersBatch(otherRequests, nowEpochMillis = now)

        directBootIndexStore.resetIndexWriteCountForTesting()
        executedSql.clear()
        coordinator.scheduleRemindersBatch(bookmarkedRequests, nowEpochMillis = now)
        val scheduleWrites = directBootIndexStore.indexWriteCountForTesting()
        val scheduleTx = countWriteTransactions(executedSql.toList())

        coordinator.resetReconcileAllCountForTesting()
        directBootIndexStore.resetIndexWriteCountForTesting()
        executedSql.clear()
        coordinator.dismissRemindersBatch(
            reminderIds = bookmarkedRequests.map { it.reminderId },
            nowEpochMillis = now + 1_000L,
        )
        return BenchmarkCounts(
            scheduleWrites = scheduleWrites,
            scheduleTx = scheduleTx,
            dismissReconciles = coordinator.reconcileAllCountForTesting(),
            dismissWrites = directBootIndexStore.indexWriteCountForTesting(),
            dismissQueries = executedSql.size,
        )
    }

    @Test
    fun `scheduleRemindersBatch and dismissRemindersBatch throw when locked without dereferencing reminderDaoProvider`() =
        runTest {
            val daoDereferences = AtomicInteger(0)
            val coordinator =
                DirectBootScheduleCoordinator(
                    context = context,
                    directBootIndexStore = directBootIndexStore,
                    notificationHelper = notificationHelper,
                    exactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = AtomicInteger(0)),
                    userUnlockedChecker = CountingUserUnlockedChecker(unlocked = false, count = AtomicInteger(0)),
                    fallbackWorkScheduler = NoOpFallbackWorkScheduler,
                    reminderDaoProvider =
                        Provider {
                            daoDereferences.incrementAndGet()
                            error("reminderDaoProvider must never be dereferenced while locked")
                        },
                    ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                    radioDispatcherProvider = Provider { error("Not used in reminder tests") },
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            val request = buildOfferScheduleRequests(count = 1, now = 1_766_300_000_000L, sourceIdOffset = 1L).single()
            try {
                coordinator.scheduleRemindersBatch(listOf(request))
                fail("Expected IllegalStateException when device is locked")
            } catch (_: IllegalStateException) {
                // Expected
            }

            try {
                coordinator.dismissRemindersBatch(listOf(request.reminderId))
                fail("Expected IllegalStateException when device is locked")
            } catch (_: IllegalStateException) {
                // Expected
            }

            assertEquals("reminderDaoProvider must never be dereferenced while locked", 0, daoDereferences.get())
        }

    @Test
    fun `chunked batch DAO methods handle over 500 IDs and preserve suppression filtering`() =
        runTest {
            val now = 1_766_400_000_000L
            val suppressedSourceId = 99_999L
            seedSuppressedSms(suppressedSourceId, now)

            val totalCount = 620
            val offerIds = seedChunkedOffers(totalCount, suppressedSourceId, now)
            val loadedOffers = database.extractedOfferDao().getByIds(offerIds)
            assertEquals("Suppressed offer must be filtered out across chunks", totalCount - 1, loadedOffers.size)
            assertFalse(loadedOffers.any { it.offerId == "offer-chunk-${totalCount - 1}" })

            val reminderIds = seedChunkedReminders(totalCount, suppressedSourceId, now)
            val reminderDao = database.reminderScheduleDao()
            val loadedBundles = reminderDao.getRemindersWithSchedulesByIds(reminderIds)
            assertEquals("Suppressed reminder must be filtered out across chunks", totalCount - 1, loadedBundles.size)

            val updatedCount =
                reminderDao.updateReminderStatusByIds(
                    reminderIds = reminderIds,
                    status = ReminderStatus.DISMISSED.name,
                    updatedAtEpochMillis = now + 5_000L,
                )
            assertEquals(totalCount, updatedCount)
            val reloadedBundles = reminderDao.getRemindersWithSchedulesByIds(reminderIds)
            assertTrue(reloadedBundles.all { it.reminder.status == ReminderStatus.DISMISSED.name })
        }

    private suspend fun seedChunkedOffers(
        totalCount: Int,
        suppressedSourceId: Long,
        now: Long,
    ): List<String> {
        val offers =
            (0 until totalCount).map { idx ->
                val isSuppressed = idx == totalCount - 1
                ExtractedOfferEntity(
                    offerId = "offer-chunk-$idx",
                    sourceSmsId = if (isSuppressed) "sms:$suppressedSourceId" else "sms:${70_000 + idx}",
                    senderAddress = "AX-BRAND",
                    merchantDisplayName = "Brand $idx",
                    merchantNormalized = "brand-$idx",
                    couponCode = "CODE$idx",
                    discountSummary = "20% off",
                    category = "SHOPPING",
                    expiryEpochMillis = now + 48L * 3_600_000L,
                    confidence = 0.95f,
                    sourceBodyPreview = "Use CODE$idx for 20% off",
                    status = ExtractedOfferStatus.ACTIVE,
                    receivedAtEpochMillis = now - 1_000L,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            }
        database.passbookDao().upsertSmsMessages(
            offers.map { offer ->
                SmsMessageMetaEntity(
                    smsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    previewBody = offer.sourceBodyPreview,
                    timestampEpochMillis = offer.receivedAtEpochMillis,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = offer.createdAtEpochMillis,
                    updatedAt = offer.updatedAtEpochMillis,
                )
            },
        )
        database.extractedOfferDao().upsertAll(offers)
        return offers.map { it.offerId }
    }

    private suspend fun seedChunkedReminders(
        totalCount: Int,
        suppressedSourceId: Long,
        now: Long,
    ): List<String> {
        val reminders =
            (0 until totalCount).map { idx ->
                val isSuppressed = idx == totalCount - 1
                ReminderEntity(
                    reminderId = deterministicUuid("rem-chunk-$idx"),
                    sourceMessageId = if (isSuppressed) suppressedSourceId else 80_000L + idx,
                    reminderType = ReminderType.CUSTOM.name,
                    title = "Offer Reminder $idx",
                    eventEpochMillis = now + 48L * 3_600_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            }
        val schedules =
            reminders.map { rem ->
                ReminderScheduleEntity(
                    scheduleId = deterministicUuid("sched-${rem.reminderId}"),
                    reminderId = rem.reminderId,
                    triggerEpochMillis = now + 24L * 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                )
            }
        database.reminderScheduleDao().upsertRemindersWithSchedulesBatch(reminders, schedules)
        return reminders.map { it.reminderId }
    }

    private suspend fun seedSuppressedSms(
        smsRowId: Long,
        now: Long,
    ) {
        val metaId =
            database.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 1L,
                    address = "AX-VAULT",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = smsRowId,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now - 10_000L,
                    isRead = true,
                    displayTitle = "Vaulted",
                    previewSummary = "",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = smsRowId,
                suppressedProviderUri = "content://sms/$smsRowId",
                envelopeFingerprint = "fp-$smsRowId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now,
            ),
        )
    }

    private fun buildOfferScheduleRequests(
        count: Int,
        now: Long,
        sourceIdOffset: Long,
        prefix: String = "bookmarked-offer",
    ): List<ReminderScheduleRequest> =
        (0 until count).map { idx ->
            ReminderScheduleRequest(
                reminderId = deterministicUuid("$prefix-rem-$idx"),
                scheduleId = deterministicUuid("$prefix-sched-$idx"),
                reminderType = ReminderType.CUSTOM,
                title = "Offer #$idx expiring soon",
                providerName = "Brand $idx",
                eventEpochMillis = now + (48L + idx) * 3_600_000L,
                triggerEpochMillis = now + (24L + idx) * 3_600_000L,
                referenceCode = "OFFERCODE$idx",
                sourceMessageId = sourceIdOffset + idx,
            )
        }

    private fun createCoordinator(
        testScheduler: TestCoroutineScheduler,
        exactAlarmCapability: ExactAlarmCapability = CountingExactAlarmCapability(allowed = true, count = AtomicInteger(0)),
        userUnlockedChecker: UserUnlockedChecker = CountingUserUnlockedChecker(unlocked = true, count = AtomicInteger(0)),
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = NoOpFallbackWorkScheduler,
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used in reminder tests") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    private fun buildTrackedDatabase(file: File): PrivateSmsDatabase =
        Room
            .databaseBuilder(context, PrivateSmsDatabase::class.java, file.absolutePath)
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .setQueryCallback({ sqlQuery, _ -> executedSql.add(sqlQuery) }, Runnable::run)
            .allowMainThreadQueries()
            .build()

    private fun clearDirectBootDir() {
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
    }

    private fun deterministicUuid(seed: String): String = UUID.nameUUIDFromBytes(seed.toByteArray()).toString().lowercase()

    private fun countWriteTransactions(sqlLog: List<String>): Int {
        var txDepth = 0
        var sawWriteInTopLevelTx = false
        var writeTxCount = 0
        for (rawSql in sqlLog) {
            val sql = rawSql.trim().uppercase()
            if (sql.startsWith("BEGIN")) {
                if (txDepth == 0) sawWriteInTopLevelTx = false
                txDepth++
            } else if ((sql.startsWith("END") || sql.startsWith("COMMIT")) && txDepth > 0) {
                txDepth--
                if (txDepth == 0 && sawWriteInTopLevelTx) {
                    writeTxCount++
                    sawWriteInTopLevelTx = false
                }
            } else if (isUserTableWriteSql(sql)) {
                if (txDepth > 0) sawWriteInTopLevelTx = true else writeTxCount++
            }
        }
        return writeTxCount
    }

    private fun isUserTableWriteSql(upperSql: String): Boolean {
        val isWrite = upperSql.startsWith("INSERT") || upperSql.startsWith("UPDATE") || upperSql.startsWith("DELETE")
        return isWrite && !upperSql.contains("ROOM_TABLE_MODIFICATION_LOG")
    }

    private class CountingExactAlarmCapability(
        private val allowed: Boolean,
        private val count: AtomicInteger,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean {
            count.incrementAndGet()
            return allowed
        }

        override fun createRequestExactAlarmIntent(): Intent = Intent()
    }

    private class CountingUserUnlockedChecker(
        private val unlocked: Boolean,
        private val count: AtomicInteger,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean {
            count.incrementAndGet()
            return unlocked
        }
    }

    private object NoOpFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }
}
