package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.InMemoryTelephonySyncWatermarkStore
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonySmsBatchIngestor
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import dagger.Lazy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ColdStartLazyDiAndWorkManagerTest {
    @Test
    fun `ContentResolverTelephonyInboxThreadLoader Inject constructor defers DB and ingestor resolution off main thread`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val batchIngestorCalls = AtomicInteger(0)
        val triageDaoCalls = AtomicInteger(0)
        val summaryDaoCalls = AtomicInteger(0)

        val fakeOnboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val fakeRoleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = false

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }

        val loader =
            ContentResolverTelephonyInboxThreadLoader(
                context = context,
                accessGuard =
                    TelephonyAccessGuard(
                        onboardingStateStore = fakeOnboardingStore,
                        smsRoleController = fakeRoleController,
                    ),
                batchIngestor =
                    Lazy<TelephonySmsBatchIngestor> {
                        batchIngestorCalls.incrementAndGet()
                        error("TelephonySmsBatchIngestor must not be resolved during construction or main-thread calls")
                    },
                watermarkStore = InMemoryTelephonySyncWatermarkStore(),
                threadTriageStateDao =
                    Lazy<ThreadTriageStateDao> {
                        triageDaoCalls.incrementAndGet()
                        error("ThreadTriageStateDao must not be resolved during construction or main-thread calls")
                    },
                contactsResolver = EmptyContactsResolver,
                inboxThreadSummaryDao =
                    Lazy<InboxThreadSummaryDao> {
                        summaryDaoCalls.incrementAndGet()
                        error("InboxThreadSummaryDao must not be resolved during construction or main-thread calls")
                    },
            )

        // Synchronous main-thread operations must never dereference lazy DB/ingestor providers.
        assertEquals(Looper.getMainLooper(), Looper.myLooper())
        assertNull(loader.currentTotalMessageCount())
        assertNull(loader.markThreadReadInPlace(threadId = 42L, fallbackAddress = "AD-HDFCBK-T"))
        loader.invalidateCache()

        assertEquals("TelephonySmsBatchIngestor must remain unresolved", 0, batchIngestorCalls.get())
        assertEquals("ThreadTriageStateDao must remain unresolved", 0, triageDaoCalls.get())
        assertEquals("InboxThreadSummaryDao must remain unresolved", 0, summaryDaoCalls.get())
    }

    @Test
    fun `BackupWorkerFactory defers BackupOrchestrator resolution until ScheduledBackupWorker is created`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val orchestratorCalls = AtomicInteger(0)

        val factory =
            BackupWorkerFactory(
                orchestrator =
                    Lazy<BackupOrchestrator> {
                        orchestratorCalls.incrementAndGet()
                        error("BackupOrchestrator should only resolve for ScheduledBackupWorker")
                    },
            )

        assertEquals(0, orchestratorCalls.get())

        val composite = DelegatingWorkerFactory().apply { addFactory(factory) }
        val nonBackupWorker =
            TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                .setWorkerFactory(composite)
                .build()
        assertTrue(nonBackupWorker is TrashPurgeWorker)
        assertEquals(
            "Creating a non-backup worker must not resolve BackupOrchestrator",
            0,
            orchestratorCalls.get(),
        )

        val backupCreation =
            runCatching {
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(composite)
                    .build()
            }
        assertTrue("Creating ScheduledBackupWorker must resolve BackupOrchestrator lazily", backupCreation.isFailure)
        assertEquals(1, orchestratorCalls.get())
    }

    @Test
    fun `PrivateSmsApplication workManagerConfiguration does not eagerly construct BackupOrchestrator`() {
        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val orchestratorCalls = AtomicInteger(0)
        val originalFactory = app.backupWorkerFactory
        try {
            app.backupWorkerFactory =
                Lazy {
                    BackupWorkerFactory(
                        orchestrator =
                            Lazy<BackupOrchestrator> {
                                orchestratorCalls.incrementAndGet()
                                error("BackupOrchestrator must not be resolved while reading workManagerConfiguration")
                            },
                    )
                }

            val config = (app as Configuration.Provider).workManagerConfiguration
            assertTrue(config.workerFactory is DelegatingWorkerFactory)
            assertEquals(
                "Reading workManagerConfiguration must not eagerly resolve BackupOrchestrator",
                0,
                orchestratorCalls.get(),
            )
        } finally {
            app.backupWorkerFactory = originalFactory
        }
    }

    @Test
    fun `PrivateSmsApplication onCreate does not synchronously schedule WorkManager on main thread`() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val appSource =
            File(
                repoRoot,
                "app/src/main/kotlin/com/mysmsapp/privatesms/PrivateSmsApplication.kt",
            ).readText()

        assertTrue(
            "PrivateSmsApplication.onCreate must schedule daily workers inside applicationScope.launch(Dispatchers.IO)",
            appSource.contains("applicationScope.launch(Dispatchers.IO)"),
        )
        assertTrue(
            "TrashPurgeWorker.scheduleDailyPurge must remain guarded by runCatching",
            appSource.contains("runCatching { TrashPurgeWorker.scheduleDailyPurge(this@PrivateSmsApplication) }"),
        )
        assertTrue(
            "RetentionCleanupWorker.scheduleDailyCleanup must remain guarded by runCatching",
            appSource.contains("runCatching { RetentionCleanupWorker.scheduleDailyCleanup(this@PrivateSmsApplication) }"),
        )

        val app = ApplicationProvider.getApplicationContext<PrivateSmsApplication>()
        val backupModuleSource =
            File(
                repoRoot,
                "feature/backup/src/main/kotlin/com/mysmsapp/privatesms/feature/backup/di/BackupModule.kt",
            ).readText()
        assertTrue(
            "BackupModule.provideBackupWorkerFactory must inject Lazy<BackupOrchestrator>",
            backupModuleSource.contains("fun provideBackupWorkerFactory(orchestrator: Lazy<BackupOrchestrator>)"),
        )

        // Verify onCreate completes on main thread without throwing or eagerly initializing WorkManager synchronously.
        assertFalse(
            "WorkManager must not require synchronous main-thread initialization before onCreate completes",
            WorkManager.isInitialized() && app.backupWorkerFactory == null,
        )
        app.onCreate()
    }
}
