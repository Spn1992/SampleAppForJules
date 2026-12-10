package com.mysmsapp.privatesms

import android.app.Application
import android.os.Looper
import androidx.work.Configuration
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.feature.backup.BackupStagingCleaner
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class PrivateSmsApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(backupWorkerFactory.get())
            .build()

    private var applicationScope: CoroutineScope? = null

    internal var startupSweepJob: Job? = null
        private set

    @Volatile
    internal var lastSweepRanOnMainThread: Boolean? = null
        private set

    internal var startupCleanupExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
        runCatching {
            TrashPurgeWorker.scheduleDailyPurge(this)
        }
        val ioDispatcher = if (::dispatcherProvider.isInitialized) {
            dispatcherProvider.io
        } else {
            Dispatchers.IO
        }
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        applicationScope = scope
        val directoriesToSweep = buildList {
            runCatching { noBackupFilesDir }.getOrNull()?.let(::add)
            runCatching { filesDir }.getOrNull()?.let(::add)
            runCatching { cacheDir }.getOrNull()?.let(::add)
        }.distinct()

        startupSweepJob = scope.launch {
            lastSweepRanOnMainThread = Looper.getMainLooper()?.thread === Thread.currentThread()
            BackupStagingCleaner.sweepDirectories(directoriesToSweep)
        }
        startupCleanupExecutor.execute {
            sweepLegacyBackupTempFiles(directoriesToSweep)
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
