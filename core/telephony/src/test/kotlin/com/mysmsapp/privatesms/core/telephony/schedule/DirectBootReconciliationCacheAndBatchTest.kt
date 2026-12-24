package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DirectBootReconciliationCacheAndBatchTest {
    private lateinit var context: Context
    private lateinit var wrappingKeyProvider: DirectBootWrappingKeyProvider
    private lateinit var notificationHelper: ScheduleNotificationHelper
    private lateinit var exactAlarmCapability: MutableExactAlarmCapability
    private lateinit var userUnlockedChecker: MutableUserUnlockedChecker
    private lateinit var fallbackWorkScheduler: RecordingFallbackWorkScheduler

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context = app
        val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        wrappingKeyProvider =
            object : DirectBootWrappingKeyProvider {
                override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
            }
        notificationHelper = ScheduleNotificationHelper(context)
        exactAlarmCapability = MutableExactAlarmCapability(allowed = true)
        userUnlockedChecker = MutableUserUnlockedChecker(unlocked = false)
        fallbackWorkScheduler = RecordingFallbackWorkScheduler()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @Test
    fun `reconcileLockedDirectBoot with 50 armed and 10 due entries executes at most 1 write and 1 decryption`() =
        runBlocking {
            val now = 1_766_500_000_000L
            val entries = buildDirectBootEntries(totalCount = 50, dueCount = 10, nowEpochMillis = now)
            seedIndexOnDisk(entries, now - 60_000L)

            val coldStore = DirectBootTriggerIndexStore(context, wrappingKeyProvider)
            val coordinator = createLockedCoordinator(coldStore)

            coordinator.reconcileAll(
                reason = ReconcileReason.LOCKED_BOOT_COMPLETED,
                nowEpochMillis = now,
            )

            assertTrue(
                "Expected at most 1 encrypted index write, got ${coldStore.indexWriteCountForTesting()}",
                coldStore.indexWriteCountForTesting() <= 1L,
            )
            assertEquals(1L, coldStore.indexWriteCountForTesting())
            assertTrue(
                "Expected at most 1 encrypted index decryption, got ${coldStore.indexDecryptionCountForTesting()}",
                coldStore.indexDecryptionCountForTesting() <= 1L,
            )
            assertEquals(1L, coldStore.indexDecryptionCountForTesting())

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            assertEquals(10, shadowOf(notificationManager).allNotifications.size)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(40, shadowOf(alarmManager).scheduledAlarms.size)

            val reloaded = DirectBootTriggerIndexStore(context, wrappingKeyProvider).readEntries()
            assertEquals(50, reloaded.size)
            assertEquals(10, reloaded.count { it.firedWhileLocked })
            assertEquals(40, reloaded.count { !it.firedWhileLocked })
        }

    @Test
    fun `concurrent handleLockedAlarmTrigger and reconcileLockedDirectBoot never post duplicate pre-unlock alerts`() =
        runBlocking {
            val now = 1_766_600_000_000L
            val entries = buildDirectBootEntries(totalCount = 24, dueCount = 16, nowEpochMillis = now)
            seedIndexOnDisk(entries, now - 60_000L)

            val store = DirectBootTriggerIndexStore(context, wrappingKeyProvider)
            val executor = Executors.newFixedThreadPool(4)
            val dispatcher = executor.asCoroutineDispatcher()
            try {
                val coordinator = createLockedCoordinator(store, ioDispatcher = dispatcher)
                val reconcileJob =
                    async(dispatcher) {
                        coordinator.reconcileAll(
                            reason = ReconcileReason.LOCKED_BOOT_COMPLETED,
                            nowEpochMillis = now,
                        )
                    }
                val alarmJobs =
                    entries.take(16).map { entry ->
                        async(dispatcher) {
                            coordinator.onAlarmTriggered(
                                itemType = entry.itemType,
                                scheduleUuid = entry.scheduleUuid,
                                nowEpochMillis = now,
                            )
                        }
                    }
                awaitAll(reconcileJob, *alarmJobs.toTypedArray())

                val notificationManager = context.getSystemService(NotificationManager::class.java)
                assertEquals(
                    "Each due entry must post at most one pre-unlock alert across concurrent locked races",
                    16,
                    shadowOf(notificationManager).allNotifications.size,
                )
                val persisted = DirectBootTriggerIndexStore(context, wrappingKeyProvider).readEntries()
                assertEquals(16, persisted.count { it.firedWhileLocked })
                assertEquals(8, persisted.count { !it.firedWhileLocked })
            } finally {
                dispatcher.close()
                executor.shutdownNow()
            }
        }

    @Test
    fun `before and after benchmark for 200 armed and 50 due entries drops writes 50 to 1 and decryptions 251 to 1`() =
        runBlocking {
            val now = 1_766_700_000_000L
            val entries = buildDirectBootEntries(totalCount = 200, dueCount = 50, nowEpochMillis = now)

            // 1. Baseline ("before"): uncached readEntries() per loop entry + uncached markFiredWhileLocked() per due item
            val legacyMetrics = runLegacyUncachedReconciliationBenchmark(entries, now)

            // 2. Optimized ("after"): cached snapshot + O(1) findEntry() + single markFiredWhileLockedBatch()
            context.getSystemService(NotificationManager::class.java).cancelAll()
            val dpDir = context.createDeviceProtectedStorageContext().noBackupFilesDir
            dpDir.listFiles()?.forEach { it.deleteRecursively() }
            seedIndexOnDisk(entries, now - 60_000L)
            val optimizedStore = DirectBootTriggerIndexStore(context, wrappingKeyProvider)
            val coordinator = createLockedCoordinator(optimizedStore)

            val optimizedStartNanos = System.nanoTime()
            coordinator.reconcileAll(
                reason = ReconcileReason.LOCKED_BOOT_COMPLETED,
                nowEpochMillis = now,
            )
            val optimizedElapsedNanos = System.nanoTime() - optimizedStartNanos

            val optimizedWrites = optimizedStore.indexWriteCountForTesting()
            val optimizedDecryptions = optimizedStore.indexDecryptionCountForTesting()

            assertEquals(50L, legacyMetrics.writes)
            assertEquals(251L, legacyMetrics.decryptions)
            assertEquals(1L, optimizedWrites)
            assertEquals(1L, optimizedDecryptions)
            assertTrue(
                "Expected optimized reconciliation (${optimizedElapsedNanos / 1_000_000}ms) to be substantially faster " +
                    "than legacy (${legacyMetrics.elapsedNanos / 1_000_000}ms)",
                optimizedElapsedNanos * 2L < legacyMetrics.elapsedNanos,
            )

            val persisted = DirectBootTriggerIndexStore(context, wrappingKeyProvider).readEntries()
            assertEquals(200, persisted.size)
            assertEquals(50, persisted.count { it.firedWhileLocked })
            assertFalse(persisted.last().firedWhileLocked)
        }

    private fun runLegacyUncachedReconciliationBenchmark(
        entries: List<DirectBootTriggerEntry>,
        nowEpochMillis: Long,
    ): BenchmarkMetrics {
        seedIndexOnDisk(entries, nowEpochMillis - 60_000L)
        val store = DirectBootTriggerIndexStore(context, wrappingKeyProvider)
        // Warm Tink AEAD once (pre-existing behavior) then force snapshot cache misses to mirror legacy uncached reads
        var mtimeBump = nowEpochMillis + 10_000L

        fun invalidateSnapshotOnly() {
            mtimeBump += 1_000L
            store.indexFile().setLastModified(mtimeBump)
        }

        val startNanos = System.nanoTime()
        val initialEntries = store.readEntries()
        for (entry in initialEntries) {
            invalidateSnapshotOnly()
            val latest =
                store.readEntries().firstOrNull {
                    it.itemType == entry.itemType &&
                        it.scheduleUuid.equals(entry.scheduleUuid, ignoreCase = true)
                } ?: continue
            if (!latest.firedWhileLocked && latest.triggerEpochMillis <= nowEpochMillis) {
                notificationHelper.postPreUnlockRedactedAlert(latest)
                invalidateSnapshotOnly()
                store.markFiredWhileLocked(
                    itemType = latest.itemType,
                    scheduleUuid = latest.scheduleUuid,
                    nowEpochMillis = nowEpochMillis,
                )
            }
        }
        val elapsedNanos = System.nanoTime() - startNanos
        return BenchmarkMetrics(
            writes = store.indexWriteCountForTesting(),
            decryptions = store.indexDecryptionCountForTesting(),
            elapsedNanos = elapsedNanos,
        )
    }

    private fun seedIndexOnDisk(
        entries: List<DirectBootTriggerEntry>,
        nowEpochMillis: Long,
    ) {
        val seeder = DirectBootTriggerIndexStore(context, wrappingKeyProvider)
        seeder.replaceEntries(entries, nowEpochMillis = nowEpochMillis)
    }

    private fun createLockedCoordinator(
        store: DirectBootTriggerIndexStore,
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = store,
            notificationHelper = notificationHelper,
            exactAlarmCapability = exactAlarmCapability,
            userUnlockedChecker = userUnlockedChecker,
            fallbackWorkScheduler = fallbackWorkScheduler,
            reminderDaoProvider = Provider { error("CE ReminderScheduleDao must not be accessed while locked") },
            ledgerDaoProvider = Provider { error("CE ScheduledMessageLedgerDao must not be accessed while locked") },
            radioDispatcherProvider = Provider { error("CE ScheduledSmsRadioDispatcher must not be accessed while locked") },
            ioDispatcher = ioDispatcher,
        )

    private fun buildDirectBootEntries(
        totalCount: Int,
        dueCount: Int,
        nowEpochMillis: Long,
    ): List<DirectBootTriggerEntry> {
        val types = DirectBootItemType.entries
        return List(totalCount) { index ->
            val uuid = UUID(0x1000_0000L + index, 0x2000_0000L + index).toString().lowercase()
            val triggerAt =
                if (index < dueCount) {
                    nowEpochMillis - (dueCount - index) * 1_000L
                } else {
                    nowEpochMillis + (index - dueCount + 1) * 60_000L
                }
            DirectBootTriggerEntry(
                scheduleUuid = uuid,
                triggerEpochMillis = triggerAt,
                itemType = types[index % types.size],
            )
        }
    }

    private data class BenchmarkMetrics(
        val writes: Long,
        val decryptions: Long,
        val elapsedNanos: Long,
    )

    private class MutableExactAlarmCapability(
        var allowed: Boolean,
    ) : ExactAlarmCapability {
        override fun canScheduleExactAlarms(): Boolean = allowed

        override fun createRequestExactAlarmIntent(): Intent = Intent("test.exact.alarm")
    }

    private class MutableUserUnlockedChecker(
        var unlocked: Boolean,
    ) : UserUnlockedChecker {
        override fun isUserUnlocked(): Boolean = unlocked
    }

    private class RecordingFallbackWorkScheduler : FallbackWorkScheduler {
        override fun scheduleInexactFallbackWork(
            uniqueKey: String,
            delayMillis: Long,
        ) = Unit

        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
    }
}
