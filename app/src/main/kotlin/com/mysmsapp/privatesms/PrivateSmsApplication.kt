package com.mysmsapp.privatesms

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.StalePduCleanupWorker
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorkerFactory
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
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

    internal var startupCleanupExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
    }

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                if (::onboardingStateStoreProvider.isInitialized) {
                    runCatching { onboardingStateStoreProvider.get() }
                }
                applicationScope.launch {
                    runCatching {
                        scheduleCoordinator.reconcileAll(ReconcileReason.USER_UNLOCKED)
                    }
                }
                runCatching {
                    StalePduCleanupWorker.schedulePeriodicSweep(this@PrivateSmsApplication)
                }
                runCatching {
                    TrashPurgeWorker.scheduleDailyPurge(this@PrivateSmsApplication)
                }
                val dirsToSweep = runCatching { listOfNotNull(cacheDir, filesDir) }.getOrDefault(emptyList())
                if (dirsToSweep.isNotEmpty()) {
                    startupCleanupExecutor.execute {
                        sweepLegacyBackupTempFiles(dirsToSweep)
                    }
                }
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
                StalePduCleanupWorker.schedulePeriodicSweep(this)
            }
            runCatching {
                TrashPurgeWorker.scheduleDailyPurge(this)
            }
            val dirsToSweep = runCatching { listOfNotNull(cacheDir, filesDir) }.getOrDefault(emptyList())
            if (dirsToSweep.isNotEmpty()) {
                startupCleanupExecutor.execute {
                    sweepLegacyBackupTempFiles(dirsToSweep)
                }
            }
        }
        registerUserUnlockedHydrationReceiver()
        if (::scheduleCoordinator.isInitialized) {
            applicationScope.launch {
                runCatching {
                    scheduleCoordinator.reconcileAll(ReconcileReason.APP_STARTUP)
                }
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
         * Recursively deletes legacy `verified-restore-*.tmp` and `ciphertext-cache-*.tmp`
         * staging artifacts under the given app-private directories.
         */
        fun sweepLegacyBackupTempFiles(directories: List<File>): Int {
            var deletedCount = 0
            for (root in directories) {
                if (!root.exists() || !root.isDirectory) continue
                root.walkTopDown()
                    .filter { it.isFile && isLegacyBackupTempFile(it.name) }
                    .forEach { file ->
                        if (file.delete()) {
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
