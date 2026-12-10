package com.mysmsapp.privatesms

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.work.Configuration
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.TrashPurgeWorker
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject

@HiltAndroidApp
class PrivateSmsApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    @Inject
    lateinit var backupWorkerFactory: Lazy<BackupWorkerFactory>

    @Inject
    lateinit var backupPassphraseSession: Lazy<BackupPassphraseSession>

    private val startedActivityCount = AtomicInteger(0)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(backupWorkerFactory.get())
            .build()

    internal var startupCleanupExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
        }
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivityCount.incrementAndGet()
                }

                override fun onActivityStopped(activity: Activity) {
                    val remaining = startedActivityCount.decrementAndGet().coerceAtLeast(0)
                    if (remaining == 0 && !activity.isChangingConfigurations && ::backupPassphraseSession.isInitialized) {
                        backupPassphraseSession.get().onAppBackgrounded()
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
        runCatching {
            TrashPurgeWorker.scheduleDailyPurge(this)
        }
        val dirsToSweep = listOfNotNull(cacheDir, filesDir)
        startupCleanupExecutor.execute {
            sweepLegacyBackupTempFiles(dirsToSweep)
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
