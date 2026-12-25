package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.core.security.BackupCredentialStore
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectBridge
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupFolderManager
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupDataErasureCleanup
import com.mysmsapp.privatesms.feature.backup.worker.BackupDataErasureInitProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.ScheduledBackupWorker
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV14BackupErasureCleanupTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    private val safTreeUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABackups")
    private val attachmentDocUri = Uri.parse("content://com.android.providers.media.documents/document/image%3A42")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val config =
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        workManager = WorkManager.getInstance(context)
        BackupDataErasureCleanup.unregisterErasureHookForTests()
    }

    @After
    fun tearDown() {
        BackupDataErasureCleanup.unregisterErasureHookForTests()
    }

    private fun createAesKey(): SecretKey =
        KeyGenerator
            .getInstance("AES")
            .apply { init(256) }
            .generateKey()

    @Test
    fun coldStartInitProvider_cancelsBackupWorkAndReleasesSafTreeGrantsEvenWhenBackupScreenNeverOpened() {
        // Enqueue periodic backup work and persist both a SAF tree grant and a non-tree attachment grant.
        BackupScheduler.applySchedule(
            workManager = workManager,
            config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 2, minute = 0),
        )
        context.contentResolver.takePersistableUriPermission(safTreeUri, SafBackupFolderManager.PERSISTABLE_RW_FLAGS)
        context.contentResolver.takePersistableUriPermission(attachmentDocUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

        // Simulate cold-start ContentProvider initialization without constructing SharedPrefsBackupConfigRepository.
        Robolectric.buildContentProvider(BackupDataErasureInitProvider::class.java).create()

        // Simulate SettingsDataMaintenanceController clearing backup prefs BEFORE notifying DatabaseDataErasureNotifier.
        context
            .getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        val workInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(
            "Periodic backup work must be cancelled on data erasure, states=${workInfos.map { it.state }}",
            workInfos.isNotEmpty() && workInfos.all { it.state == WorkInfo.State.CANCELLED },
        )

        val remainingUris = context.contentResolver.persistedUriPermissions.map { it.uri }
        assertFalse("SAF tree URI grant must be released on data erasure", remainingUris.contains(safTreeUri))
        assertTrue(
            "Non-tree attachment URI grant must remain untouched",
            remainingUris.contains(attachmentDocUri),
        )
    }

    @Test
    fun repositoryClearAll_releasesSafTreeGrantsAndCancelsScheduledWork() {
        val key = createAesKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_clear_all"),
                wrappingKeyProvider = { key },
            )
        val repository =
            SharedPrefsBackupConfigRepository(
                context = context,
                credentialStore = credentialStore,
                registerErasureHook = false,
            )

        context.contentResolver.takePersistableUriPermission(safTreeUri, SafBackupFolderManager.PERSISTABLE_RW_FLAGS)
        repository.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safTreeUri.toString(),
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        BackupScheduler.applySchedule(
            workManager = workManager,
            config = BackupScheduleConfig(frequency = ScheduleFrequency.WEEKLY, hourOfDay = 3, minute = 15),
        )

        repository.clearAll()

        val workInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(
            "Scheduled backup work must be cancelled by clearAll()",
            workInfos.isNotEmpty() && workInfos.all { it.state == WorkInfo.State.CANCELLED },
        )
        assertFalse(
            "Persisted SAF tree URI grant must be released by clearAll()",
            SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, safTreeUri),
        )
    }

    @Test
    fun reconcileColdStartState_cleansUpOrphanedWorkAndGrantsWhenErasedButPreservesActiveConfig() {
        // 1. Active config: must NOT cancel work or release SAF grant.
        val key = createAesKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_reconcile"),
                wrappingKeyProvider = { key },
            )
        val repository =
            SharedPrefsBackupConfigRepository(
                context = context,
                credentialStore = credentialStore,
                registerErasureHook = false,
            )
        context.contentResolver.takePersistableUriPermission(safTreeUri, SafBackupFolderManager.PERSISTABLE_RW_FLAGS)
        repository.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safTreeUri.toString(),
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        repository.updateScheduleConfig(BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 4, minute = 0))
        BackupScheduler.applySchedule(
            workManager = workManager,
            config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 4, minute = 0),
        )

        assertFalse(
            "Active backup config must not be cleaned up on cold start",
            BackupDataErasureCleanup.reconcileColdStartState(context),
        )
        assertTrue(SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, safTreeUri))
        val activeInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(activeInfos.any { it.state == WorkInfo.State.ENQUEUED })

        // 2. Erased prefs with orphaned SAF grant + WorkManager job: reconciliation must clean up both.
        context
            .getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        assertTrue(
            "Erased backup state must trigger cold-start reconciliation",
            BackupDataErasureCleanup.reconcileColdStartState(context),
        )
        assertFalse(SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, safTreeUri))
        val cancelledInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(cancelledInfos.isNotEmpty() && cancelledInfos.all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun scheduledBackupWorker_selfCancelsAndFailsWhenStateIsErasedOrManual() =
        runBlocking {
            // Ensure prefs are erased/manual while an orphaned periodic job + SAF grant exist.
            context
                .getSharedPreferences(SharedPrefsBackupConfigRepository.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            context.contentResolver.takePersistableUriPermission(safTreeUri, SafBackupFolderManager.PERSISTABLE_RW_FLAGS)
            BackupScheduler.applySchedule(
                workManager = workManager,
                config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 1, minute = 0),
            )

            val key = createAesKey()
            val credentialStore =
                KeystoreBackupCredentialStore(
                    noBackupDir = tempFolder.newFolder("creds_worker"),
                    wrappingKeyProvider = { key },
                )
            val repository =
                SharedPrefsBackupConfigRepository(
                    context = context,
                    credentialStore = credentialStore,
                    registerErasureHook = false,
                )
            val safStorage =
                SafBackupStorage(
                    DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf_worker")),
                    PrivacySafeLogger(),
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = repository,
                    safStorage = safStorage,
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                )
            val worker =
                TestListenableWorkerBuilder<ScheduledBackupWorker>(context)
                    .setWorkerFactory(BackupWorkerFactory(orchestrator))
                    .build()

            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.failure(), result)
            assertFalse(SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, safTreeUri))
            val workInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
            assertTrue(workInfos.isNotEmpty() && workInfos.all { it.state == WorkInfo.State.CANCELLED })
        }

    @Test
    fun repositoryClearAll_erasesAllStateWithoutBlockingConcurrentSecretLockReaders() {
        val key = createAesKey()
        val delegateStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder("creds_clear_all_concurrent"),
                wrappingKeyProvider = { key },
            )
        val clearAllEntered = CountDownLatch(1)
        val allowClearAllFinish = CountDownLatch(1)
        val blockingStore = BlockingClearCredentialStore(delegateStore, clearAllEntered, allowClearAllFinish)
        val repository =
            SharedPrefsBackupConfigRepository(
                context = context,
                credentialStore = blockingStore,
                registerErasureHook = false,
            )

        context.contentResolver.takePersistableUriPermission(safTreeUri, SafBackupFolderManager.PERSISTABLE_RW_FLAGS)
        repository.updateSafFolderConfig(
            SafFolderConfig(
                treeUri = safTreeUri.toString(),
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            ),
        )
        repository.updateDriveAccessToken("ya29.secret_before_clear")
        DriveOAuthRedirectBridge.deliverRedirect("com.mysmsapp.privatesms:/oauth2redirect?code=c&state=s", context)
        BackupScheduler.applySchedule(
            workManager = workManager,
            config = BackupScheduleConfig(frequency = ScheduleFrequency.DAILY, hourOfDay = 2, minute = 0),
        )

        val clearThread = Thread { repository.clearAll() }.apply { start() }
        assertTrue("clearAll() should reach credentialStore.clearAll()", clearAllEntered.await(5, TimeUnit.SECONDS))

        val readerCompleted = AtomicBoolean(false)
        val readerThread =
            Thread {
                repository.consumeCredentialRecoveryNotice()
                readerCompleted.set(true)
            }.apply { start() }
        readerThread.join(2_000L)
        assertTrue("Concurrent secretLock reader must not block during clearAll() cleanup", readerCompleted.get())
        assertNull("Preferences must be cleared before credentialStore.clearAll() completes", repository.getSafFolderConfig())

        allowClearAllFinish.countDown()
        clearThread.join(5_000L)
        assertFalse("clearAll() thread should finish promptly", clearThread.isAlive)

        assertNull(repository.getSafFolderConfig())
        assertNull(repository.getDriveAccessToken())
        assertNull(delegateStore.getPassphraseChars())
        assertNull(DriveOAuthRedirectBridge.consumePendingRedirect(context))
        assertFalse(SafBackupFolderManager.hasPersistedReadWritePermission(context.contentResolver, safTreeUri))
        val workInfos = workManager.getWorkInfosForUniqueWork(ScheduledBackupWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(workInfos.isNotEmpty() && workInfos.all { it.state == WorkInfo.State.CANCELLED })
    }
}

private class BlockingClearCredentialStore(
    private val delegate: BackupCredentialStore,
    private val clearAllEntered: CountDownLatch,
    private val allowClearAllFinish: CountDownLatch,
) : BackupCredentialStore by delegate {
    override fun clearAll() {
        clearAllEntered.countDown()
        check(allowClearAllFinish.await(5, TimeUnit.SECONDS)) { "Timed out waiting to resume clearAll()" }
        delegate.clearAll()
    }
}
