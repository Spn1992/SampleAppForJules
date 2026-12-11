package com.mysmsapp.privatesms

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Looper
import android.os.UserManager
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorkerFactory
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.feature.backup.BackupStagingCleaner
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var scheduleCoordinator: DirectBootScheduleCoordinator

    @Inject
    lateinit var onboardingStateStoreProvider: Provider<OnboardingStateStore>

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    @Inject
    lateinit var trashPurgeWorkerFactory: Lazy<TrashPurgeWorkerFactory>

    override val workManagerConfiguration: Configuration
        get() {
            val compositeFactory = DelegatingWorkerFactory().apply {
                addFactory(backupWorkerFactory.get())
                addFactory(trashPurgeWorkerFactory.get())
            }
            return Configuration.Builder()
                .setWorkerFactory(compositeFactory)
                .build()
        }

    private var applicationScope: CoroutineScope? = null

    internal var startupSweepJob: Job? = null
        private set

    @Volatile
    internal var lastSweepRanOnMainThread: Boolean? = null
        private set

    internal var startupCleanupExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
    }

    private fun getOrCreateApplicationScope(): CoroutineScope {
        applicationScope?.let { return it }
        val ioDispatcher = if (::dispatcherProvider.isInitialized) {
            dispatcherProvider.io
        } else {
            Dispatchers.IO
        }
        return CoroutineScope(SupervisorJob() + ioDispatcher).also {
            applicationScope = it
        }
    }

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                if (::onboardingStateStoreProvider.isInitialized) {
                    runCatching { onboardingStateStoreProvider.get() }
                }
                runCatching {
                    TrashPurgeWorker.scheduleDailyPurge(this@PrivateSmsApplication)
                }
                if (::scheduleCoordinator.isInitialized) {
                    getOrCreateApplicationScope().launch {
                        runCatching {
                            scheduleCoordinator.reconcileAll(ReconcileReason.USER_UNLOCKED)
                        }
                    }
                }
                launchBackupStagingSweeps()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            runCatching { notificationDispatcher.ensureChannelsRegistered() }
        }
        val userUnlocked = runCatching {
            getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)
        if (userUnlocked) {
            if (::onboardingStateStoreProvider.isInitialized) {
                runCatching { onboardingStateStoreProvider.get() }
            }
            runCatching {
                TrashPurgeWorker.scheduleDailyPurge(this)
            }
            launchBackupStagingSweeps()
        }
        registerUserUnlockedHydrationReceiver()
        if (::scheduleCoordinator.isInitialized) {
            getOrCreateApplicationScope().launch {
                runCatching {
                    scheduleCoordinator.reconcileAll(ReconcileReason.APP_STARTUP)
                }
            }
        }
    }

    private fun launchBackupStagingSweeps() {
        val directoriesToSweep = buildList {
            runCatching { noBackupFilesDir }.getOrNull()?.let(::add)
            runCatching { filesDir }.getOrNull()?.let(::add)
            runCatching { cacheDir }.getOrNull()?.let(::add)
        }.distinct()

        val scope = getOrCreateApplicationScope()
        startupSweepJob = scope.launch {
            lastSweepRanOnMainThread = Looper.getMainLooper()?.thread === Thread.currentThread()
            BackupStagingCleaner.sweepDirectories(directoriesToSweep)
        }
        if (directoriesToSweep.isNotEmpty()) {
            startupCleanupExecutor.execute {
                sweepLegacyBackupTempFiles(directoriesToSweep)
            }
        }
    }

    private fun registerUserUnlockedHydrationReceiver() {
        runCatching {
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userUnlockedReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userUnlockedReceiver, filter)
            }
        }
    }

    companion object {
        private const val LEGACY_RESTORE_PREFIX = "verified-restore-"
        private const val CIPHERTEXT_CACHE_PREFIX = "ciphertext-cache-"
        private const val TMP_SUFFIX = ".tmp"

        /**
         * Recursively zero-wipes and deletes legacy `verified-restore-*.tmp` and
         * `ciphertext-cache-*.tmp` staging artifacts under the given app-private directories.
         */
        fun sweepLegacyBackupTempFiles(directories: List<File>): Int {
            var deletedCount = 0
            for (root in directories) {
                if (!root.exists() || !root.isDirectory) continue
                root.walkTopDown()
                    .filter { it.isFile && isLegacyBackupTempFile(it.name) }
                    .forEach { file ->
                        if (BackupStagingCleaner.secureZeroWipeAndDelete(file)) {
                            deletedCount++
                        }
                    }
            }
            return deletedCount
        }

        internal fun isLegacyBackupTempFile(fileName: String): Boolean =
            fileName.endsWith(TMP_SUFFIX) &&
                (fileName.startsWith(LEGACY_RESTORE_PREFIX) || fileName.startsWith(CIPHERTEXT_CACHE_PREFIX))
    }
}
