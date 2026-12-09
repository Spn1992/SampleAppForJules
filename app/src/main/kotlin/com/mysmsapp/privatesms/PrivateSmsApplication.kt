package com.mysmsapp.privatesms

import android.app.Application
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import dagger.hilt.android.HiltAndroidApp
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import javax.inject.Inject

@HiltAndroidApp
class PrivateSmsApplication : Application() {

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var notificationDispatcher: SmsNotificationDispatcher

    internal var startupCleanupExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "privatesms-legacy-temp-sweeper").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        if (::notificationDispatcher.isInitialized) {
            notificationDispatcher.ensureChannelsRegistered()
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
